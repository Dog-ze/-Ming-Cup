package com.example.backend.ai.settlement;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 结算补偿参数。YAML 中把单次批量限制在 1 到 50 条。 */
@Data
@Component
@ConfigurationProperties(prefix = "app.ai-settlement")
public class AiChatSettlementProperties {
    /** 只做人工核对，绝不把超时请求直接改成退款。 */
    private int staleProcessingSeconds = 120;
    /** 一次补偿最多处理的记录总数。 */
    private int batchSize = 50;
    /** 包含首次尝试在内的最大自动退款尝试次数。 */
    private int maxRefundRetries = 5;
    /** 首次退款失败后的重试间隔，之后每次翻倍。 */
    private int refundRetryBaseSeconds = 30;
    /** 失败重试间隔上限。 */
    private int refundRetryMaxSeconds = 300;
    /** REFUNDING 执行租约；进程中途退出后由补偿任务接管。 */
    private int refundLeaseSeconds = 120;
    /** 定时任务固定延迟，单位毫秒。 */
    private long jobIntervalMs = 30_000L;
    /** 定时任务初始延迟，单位毫秒。 */
    private long jobInitialDelayMs = 30_000L;
}
