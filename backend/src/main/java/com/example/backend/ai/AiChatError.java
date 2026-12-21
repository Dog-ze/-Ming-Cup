package com.example.backend.ai;

import com.example.backend.common.BizException;
import com.example.backend.point.PointService;

/** SSE 只发送预定义的错误码和提示，底层异常留在后端。 */
enum AiChatError {
    INSUFFICIENT_POINTS("积分不足，请前往积分中心领取积分。"),
    RATE_LIMITED("提问过于频繁，请稍后再试。"),
    DUPLICATE_REQUEST("当前问题已受理，请勿重复提交。"),
    CONNECT_TIMEOUT("AI 服务连接超时，请稍后重试。"),
    READ_TIMEOUT("AI 回答等待超时，请重新提问。"),
    STREAM_INTERRUPTED("回答意外中断，请重新提问。"),
    INVALID_CLASSIFICATION("AI 暂时没能完成问题分类，请稍后重试。"),
    REFUND_FAILED("积分退还异常，请联系管理员。"),
    REFUND_PENDING("本次回答未能完成，积分退款正在自动处理中，请稍后核对。"),
    RECOMMENDATION_EXPIRED("推荐会话已失效，请重新说明推荐条件。"),
    RECOMMENDATION_LIMIT("推荐条件过多，请重新说明推荐条件。"),
    INVALID_LOCATION("位置信息不完整，请重新选择所在城市。"),
    AI_BUSY("当前 AI 服务繁忙，请稍后再试。"),
    SERVICE_UNAVAILABLE("AI 服务暂时不可用，请稍后重试。");

    final String message;

    AiChatError(String message) {
        this.message = message;
    }

    static AiChatError from(Exception exception) {
        if (exception instanceof DeepSeekException provider) {
            return switch (provider.reason) {
                case "CONNECT_TIMEOUT" -> CONNECT_TIMEOUT;
                case "READ_TIMEOUT" -> READ_TIMEOUT;
                case "STREAM_INTERRUPTED", "STREAM_ERROR", "INCOMPLETE_ANSWER" -> STREAM_INTERRUPTED;
                case "INVALID_CLASSIFICATION" -> INVALID_CLASSIFICATION;
                case "LOCAL_BUSY" -> AI_BUSY;
                case "UPSTREAM_HTTP" -> "429".equals(provider.httpStatus) ? AI_BUSY : SERVICE_UNAVAILABLE;
                default -> SERVICE_UNAVAILABLE;
            };
        }
        if (exception instanceof BizException biz) {
            return switch (biz.getCode()) {
                case 40902 -> INSUFFICIENT_POINTS;
                case 42901 -> RATE_LIMITED;
                case PointService.CHAT_REQUEST_ALREADY_ACCEPTED -> DUPLICATE_REQUEST;
                case AiChatService.CHAT_REFUND_FAILED -> REFUND_FAILED;
                case AiChatService.CHAT_REFUND_PENDING -> REFUND_PENDING;
                case RecommendationSession.INVALID_STATE -> RECOMMENDATION_EXPIRED;
                case RecommendationSession.STATE_LIMIT -> RECOMMENDATION_LIMIT;
                case 40001 -> INVALID_LOCATION;
                default -> SERVICE_UNAVAILABLE;
            };
        }
        return SERVICE_UNAVAILABLE;
    }
}
