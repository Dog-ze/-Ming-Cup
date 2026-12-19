package com.example.backend.record;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** 品茶记录照片的存储、配额、延迟回收和访问策略。 */
@Data
@ConfigurationProperties(prefix = "app.record-image")
public class RecordImageProperties {
    private String recordDirectory = "uploads/records";
    /** 必须与 records 位于同一文件系统，才能用原子重命名发布文件。 */
    private String stagingDirectory = "uploads/record-staging";
    private long maxFileSizeBytes = 5L * 1024 * 1024;
    private long maxQuotaBytes = 100L * 1024 * 1024;
    private Duration orphanRetention = Duration.ofHours(24);
    private Duration reservationTimeout = Duration.ofMinutes(10);
    private Duration cleanupRetryDelay = Duration.ofHours(1);
    private int cleanupBatchSize = 100;
    private boolean cleanupDryRun = true;
    private boolean cleanupEnabled = false;
    /** 默认保持现有静态访问方式；确认照片需要私有化后再开启。 */
    private boolean privateAccess = false;
}
