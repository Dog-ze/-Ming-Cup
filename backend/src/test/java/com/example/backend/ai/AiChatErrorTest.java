package com.example.backend.ai;

import com.example.backend.common.BizException;
import com.example.backend.ai.dto.AiChatRequest;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.ai.vo.AiChatBrewCard;
import com.example.backend.ai.vo.AiChatResult;
import com.example.backend.ai.vo.AiChatTeaCard;
import com.example.backend.security.CurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AiChatErrorTest {
    @ParameterizedTest
    @CsvSource({"40902,INSUFFICIENT_POINTS", "42901,RATE_LIMITED", "40903,DUPLICATE_REQUEST",
            "50302,REFUND_FAILED", "50303,REFUND_PENDING", "40001,INVALID_LOCATION", "40071,RECOMMENDATION_EXPIRED", "40072,RECOMMENDATION_LIMIT", "500,SERVICE_UNAVAILABLE"})
    void businessErrors(int code, AiChatError expected) {
        assertThat(AiChatError.from(new BizException(code, "private"))).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"STREAM_INTERRUPTED,STREAM_INTERRUPTED", "STREAM_ERROR,STREAM_INTERRUPTED",
            "INCOMPLETE_ANSWER,STREAM_INTERRUPTED", "INVALID_CLASSIFICATION,INVALID_CLASSIFICATION",
            "MISSING_CONFIG,SERVICE_UNAVAILABLE", "LOCAL_BUSY,AI_BUSY"})
    void providerErrors(String reason, AiChatError expected) {
        assertThat(AiChatError.from(new DeepSeekException(reason, "private"))).isEqualTo(expected);
    }

    @Test
    void distinguishesTimeoutsAndHidesCredentials() {
        assertThat(AiChatError.from(DeepSeekException.from(new HttpConnectTimeoutException("private"))))
                .isEqualTo(AiChatError.CONNECT_TIMEOUT);
        assertThat(AiChatError.from(DeepSeekException.from(new HttpTimeoutException("private"))))
                .isEqualTo(AiChatError.READ_TIMEOUT);
        assertThat(AiChatError.from(DeepSeekException.http(429))).isEqualTo(AiChatError.AI_BUSY);
        assertThat(AiChatError.from(DeepSeekException.http(401))).isEqualTo(AiChatError.SERVICE_UNAVAILABLE);
        assertThat(AiChatError.from(new RuntimeException("private"))).isEqualTo(AiChatError.SERVICE_UNAVAILABLE);
    }

    @Test
    void successfulStreamSendsCardInDoneAfterText() throws Exception {
        var service = mock(AiChatService.class);
        var delivery = mock(AiChatDelivery.class);
        when(delivery.result()).thenReturn(new AiChatResult(new AiChatBrewCard("龙井", 85, 90), List.of()));
        when(service.startStream(any(), any(), any(), anyLong())).thenAnswer(invocation -> {
            AiChatRequest request = invocation.getArgument(1);
            assertThat(request.supportsBrewCard()).isTrue();
            Consumer<String> onDelta = invocation.getArgument(2);
            onDelta.accept("用玻璃杯冲泡。");
            return delivery;
        });

        assertThat(streamResponse(service, Runnable::run,
                """
                {"message":"龙井怎么泡？","city":"泉州","requestId":"chat-card","supportsBrewCard":true}
                """))
                .containsSubsequence("event:delta", "用玻璃杯冲泡", "event:done", "\"brewCard\"")
                .contains("\"teaName\":\"龙井\"", "\"brewTemp\":85", "\"brewTime\":90")
                .doesNotContain("event:error");
        org.mockito.Mockito.verify(delivery).finishDelivery();
    }

    @Test
    void successfulStreamSendsRecommendCardsInDoneEvent() throws Exception {
        var service = mock(AiChatService.class);
        var delivery = mock(AiChatDelivery.class);
        when(delivery.result()).thenReturn(new AiChatResult(null, List.of(new AiChatTeaCard(
                12L, "龙井", "绿茶", "/uploads/tea/longjing.png",
                List.of("栗香"), "中", 85, 90))));
        when(service.startStream(any(), any(), any(), anyLong())).thenAnswer(invocation -> {
            AiChatRequest request = invocation.getArgument(1);
            assertThat(request.supportsRecommendCards()).isTrue();
            Consumer<String> onDelta = invocation.getArgument(2);
            onDelta.accept("推荐龙井。");
            return delivery;
        });

        assertThat(streamResponse(service, Runnable::run,
                """
                {"message":"推荐一款茶","city":"泉州","requestId":"chat-recommend","supportsRecommendCards":true}
                """))
                .containsSubsequence("event:done", "\"recommendCards\"")
                .contains("\"teaId\":12", "\"name\":\"龙井\"", "\"flavors\":[\"栗香\"]", "\"caffeine\":\"中\"")
                .doesNotContain("\"brewCard\"", "event:error");
    }

    @Test
    void sendsSingleSafeErrorEventWithoutDone() throws Exception {
        var service = mock(AiChatService.class);
        doThrow(new BizException(40902, "private-database")).when(service).startStream(any(), any(), any(), anyLong());
        assertThat(streamResponse(service, Runnable::run))
                .containsOnlyOnce("event:error").contains("INSUFFICIENT_POINTS", "积分不足")
                .doesNotContain("private", "event:done");
    }

    @Test
    void fullSsePoolReturnsBusyWithoutStartingChat() throws Exception {
        var service = mock(AiChatService.class);
        assertThat(streamResponse(service, task -> { throw new RejectedExecutionException("private"); }))
                .containsOnlyOnce("event:error").contains("AI_BUSY").doesNotContain("private", "event:done");
        verifyNoInteractions(service);
    }

    @Test
    void deliveryAcknowledgmentUsesTheAuthenticatedUserAndReturnsTheSettlementResult() throws Exception {
        var service = mock(AiChatService.class);
        var settlements = mock(AiChatSettlementService.class);
        when(settlements.acknowledgeDelivery(8L, "chat-ack")).thenReturn(true);
        var mvc = MockMvcBuilders.standaloneSetup(new AiController(service, settlements, Runnable::run)).build();
        CurrentUser.set(8L);
        try {
            mvc.perform(post("/api/ai/chat/chat-ack/ack"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data").value(true));
        } finally {
            CurrentUser.clear();
        }
        org.mockito.Mockito.verify(settlements).acknowledgeDelivery(8L, "chat-ack");
        verifyNoInteractions(service);
    }

    private String streamResponse(AiChatService service, TaskExecutor executor) throws Exception {
        return streamResponse(service, executor, """
                {"message":"怎么泡茶","city":"泉州","requestId":"chat-test"}
                """);
    }

    private String streamResponse(AiChatService service, TaskExecutor executor, String body) throws Exception {
        var controller = new AiController(service, mock(AiChatSettlementService.class), executor);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        CurrentUser.set(8L);
        try {
            var request = mvc.perform(post("/api/ai/chat/stream").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON).content(body)).andReturn();
            return mvc.perform(asyncDispatch(request)).andReturn().getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
        } finally {
            CurrentUser.clear();
        }
    }
}
