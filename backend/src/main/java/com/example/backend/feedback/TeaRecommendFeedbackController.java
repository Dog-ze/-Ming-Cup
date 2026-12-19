package com.example.backend.feedback;

import com.example.backend.common.Result;
import com.example.backend.mapper.TeaRecommendFeedbackMapper;
import com.example.backend.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/recommend-feedback")
@RequiredArgsConstructor
public class TeaRecommendFeedbackController {
    private final TeaRecommendFeedbackService service;

    public record FeedbackRequest(@NotNull(message = "反馈类型不能为空") Integer feedback) {}

    public record FeedbackStatusRequest(
            @NotNull(message = "茶叶列表不能为空") @Size(max = 50, message = "一次最多查询50款茶叶")
            List<@NotNull @Positive Long> teaIds) {}

    @PutMapping("/{teaId}")
    public Result<Integer> saveFeedback(@PathVariable Long teaId, @Valid @RequestBody FeedbackRequest request) {
        return Result.ok(service.saveFeedback(CurrentUser.id(), teaId, request.feedback()));
    }

    @DeleteMapping("/{teaId}")
    public Result<Integer> removeFeedback(@PathVariable Long teaId) {
        return Result.ok(service.removeFeedback(CurrentUser.id(), teaId));
    }

    @PostMapping("/status")
    public Result<List<TeaRecommendFeedbackMapper.FeedbackRow>> getStatus(
            @Valid @RequestBody FeedbackStatusRequest request) {
        return Result.ok(service.getFeedbackStatus(CurrentUser.id(), request.teaIds()));
    }
}
