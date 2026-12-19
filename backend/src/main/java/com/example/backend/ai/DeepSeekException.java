package com.example.backend.ai;

import com.example.backend.common.BizException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;

/** 保留客户端既有业务码和提示，仅将安全的错误类别、类型和状态码交给日志。 */
final class DeepSeekException extends BizException {
    private static final String UNAVAILABLE = "AI 服务暂时不可用，请稍后重试";
    final String reason;
    final String httpStatus;
    final String errorType;
    final String finishReason;

    DeepSeekException(String reason, String message) {
        this(reason, message, "-", "DeepSeekException");
    }

    private DeepSeekException(String reason, String message, String httpStatus, String errorType) {
        this(reason, message, httpStatus, errorType, null);
    }

    private DeepSeekException(String reason, String message, String httpStatus, String errorType, String finishReason) {
        super(50301, message);
        this.finishReason = finishReason;
        this.reason = reason;
        this.httpStatus = httpStatus;
        this.errorType = errorType;
    }

    static DeepSeekException incomplete(Object finishReason) {
        String safe = switch (String.valueOf(finishReason)) {
            case "length", "content_filter", "tool_calls", "insufficient_system_resource",
                    "function_call" -> finishReason.toString();
            default -> "unknown";
        };
        return new DeepSeekException("INCOMPLETE_ANSWER", "AI 未能完整回答，请稍后重试", "-", "finish_reason=" + safe, safe);
    }

    static DeepSeekException http(int status) {
        return new DeepSeekException("UPSTREAM_HTTP", UNAVAILABLE, Integer.toString(status), "HttpResponse");
    }

    static DeepSeekException from(Exception error) {
        // Spring 可能将 JDK 的网络异常包在 ResourceAccessException 中。
        Throwable cause = error;
        for (int depth = 0; depth < 12; depth++) {
            if (cause instanceof RestClientResponseException response) {
                return http(response.getStatusCode().value());
            }
            if (cause instanceof HttpConnectTimeoutException) return failure("CONNECT_TIMEOUT", cause);
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return failure("READ_TIMEOUT", cause);
            }
            if (cause instanceof UnknownHostException) return failure("DNS_ERROR", cause);
            if (cause instanceof SSLException) return failure("TLS_ERROR", cause);
            if (cause instanceof ConnectException) return failure("CONNECT_ERROR", cause);
            if (cause instanceof JacksonException) return failure("INVALID_RESPONSE", cause);
            if (cause.getCause() == null || cause.getCause() == cause) break;
            cause = cause.getCause();
        }
        return failure(cause instanceof IOException ? "IO_ERROR" : "CLIENT_ERROR", cause);
    }

    private static DeepSeekException failure(String reason, Throwable cause) {
        return new DeepSeekException(reason, UNAVAILABLE, "-", cause.getClass().getSimpleName());
    }
}
