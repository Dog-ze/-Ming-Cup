package com.example.backend.ai;

import com.example.backend.ai.dto.AiChatRequest;
import com.example.backend.ai.vo.AiChatStreamEvent;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.common.Result;
import com.example.backend.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {
    private final AiChatService aiChatService;
    private final AiChatSettlementService settlementService;
    @Qualifier("aiTaskExecutor")
    private final TaskExecutor aiTaskExecutor;

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@Valid @RequestBody AiChatRequest request) {
        long startedNanos = System.nanoTime();
        Long userId = CurrentUser.id();
        SseEmitter emitter = new SseEmitter(60_000L);
        try {
            aiTaskExecutor.execute(() -> {
                AiChatDelivery delivery = null;
                try {
                    delivery = aiChatService.startStream(userId, request,
                            content -> send(emitter, "delta", new AiChatStreamEvent(content)), startedNanos);
                    var result = delivery.result();
                    var done = new HashMap<String, Object>();
                    if (result != null) {
                        if (result.recommendationState() != null) done.put("recommendationState", result.recommendationState());
                        if (result.brewCard() != null) done.put("brewCard", result.brewCard());
                        if (!result.recommendCards().isEmpty()) done.put("recommendCards", result.recommendCards());
                        if (!result.followUps().isEmpty()) done.put("followUps", result.followUps());
                        if (!result.sources().isEmpty()) done.put("sources", result.sources());
                    }
                    send(emitter, "done", done);
                    // 写出 done 只是服务端交付完成；客户端回执到达前结算保持 PROCESSING。
                    delivery.finishDelivery();
                } catch (Exception exception) {
                    if (delivery != null) {
                        RuntimeException failure = exception instanceof RuntimeException runtime
                                ? runtime : new IllegalStateException("AI 流式交付未完成", exception);
                        // 已经进入交付阶段的异常只标记“结果不明”，由人工核对处理，不自动退款。
                        delivery.markDeliveryUncertain(failure);
                    }
                    sendError(emitter, AiChatError.from(exception));
                } finally {
                    emitter.complete();
                }
            });
        } catch (RejectedExecutionException busy) {
            sendError(emitter, AiChatError.AI_BUSY);
            emitter.complete();
        }
        return emitter;
    }

    /** 客户端只有在成功解析并展示 done 后才调用；未回执或回执失败的记录会进入人工核对。 */
    @PostMapping("/chat/{requestId}/ack")
    public Result<Boolean> acknowledgeChat(@PathVariable String requestId) {
        return Result.ok(settlementService.acknowledgeDelivery(CurrentUser.id(), requestId));
    }

    private void sendError(SseEmitter emitter, AiChatError error) {
        try {
            send(emitter, "error", Map.of("code", error.name(), "message", error.message));
        } catch (IllegalStateException ignored) {
            // 客户端已经断开，无需再次发送。
        }
    }

    private void send(SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(data));
        } catch (IOException exception) {
            throw new IllegalStateException("流式响应已断开", exception);
        }
    }
}
