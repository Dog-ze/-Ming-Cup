package com.example.backend.record;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 记录图片延迟回收任务。默认 cleanup-enabled=false，不自动执行；
 * 开启后仍默认 cleanup-dry-run=true，只输出候选，确认规则并盘点后再显式关闭预演。
 * 头像、茶叶、店铺和未进入 upload_file 台账的历史文件不在本任务范围内。
 */
@Slf4j
@Component
public class UploadCleanupJob {
    private final RecordImageProperties properties;
    private final UploadCleanupService cleanupService;

    public UploadCleanupJob(RecordImageProperties properties, UploadCleanupService cleanupService) {
        this.properties = properties;
        this.cleanupService = cleanupService;
    }

    @Scheduled(
            fixedDelayString = "${app.record-image.cleanup-interval-ms:300000}",
            initialDelayString = "${app.record-image.cleanup-initial-delay-ms:60000}"
    )
    public void run() {
        if (!properties.isCleanupEnabled()) {
            log.debug("记录图片清理未启用，跳过本轮");
            return;
        }
        try {
            UploadCleanupService.UploadCleanupReport report = cleanupService.cleanupOnce();
            if (report.dryRun()) {
                log.info("记录图片清理预演：候选 {} 个，过期临时分片 {} 个，明细 {}",
                        report.candidates().size(), report.staleStaging().size(), report.candidates());
                if (!report.staleStaging().isEmpty()) log.info("记录图片清理预演临时分片：{}", report.staleStaging());
            } else {
                log.info("记录图片清理完成：已删 {}，恢复 {}，失败/待重试 {}，明细 {}",
                        report.deleted(), report.restored().size(), report.failed(), report.candidates());
            }
        } catch (RuntimeException exception) {
            // 定时任务不能把异常抛给调度线程后静默停下；错误日志保留跟踪，下轮仍可继续。
            log.error("记录图片延迟回收执行失败", exception);
        }
    }
}
