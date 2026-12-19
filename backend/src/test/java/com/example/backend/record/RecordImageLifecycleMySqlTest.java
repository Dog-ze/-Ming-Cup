package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadFileReferenceMapper;
import com.example.backend.point.PointService;
import com.example.backend.record.dto.TeaRecordSaveRequest;
import com.example.backend.record.vo.RecordImageUploadVO;
import com.example.backend.record.vo.TeaRecordVO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

/**
 * S04 的真实 MySQL + 真实临时文件系统验收。
 *
 * <p>显式设置 -Ds04.mysql=true 后才运行；连接独立空库（默认 ming_s04_test），
 * 从零执行全部 Flyway 迁移。只在本测试创建的临时目录写删文件，不接触项目 uploads。</p>
 *
 * <p>运行环境变量：S04_DB_PASSWORD（必填）、S04_DB_USERNAME、S04_DB_PORT、S04_DB_NAME。
 * 可选的 S04_LOCK_WAIT_TIMEOUT_SECONDS 仅用于调整“绑定持锁、清理等待”断言的最大等待秒数。</p>
 */
@EnabledIfSystemProperty(named = "s04.mysql", matches = "true")
@SpringBootTest(properties = {
        "spring.flyway.enabled=true", "spring.flyway.baseline-on-migrate=false",
        "spring.flyway.clean-disabled=true", "spring.sql.init.mode=never",
        "spring.datasource.hikari.maximum-pool-size=24",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_READ_COMMITTED",
        "app.jwt.secret=s04-test-only-jwt-key-longer-than-thirty-two-bytes",
        "ADMIN_JWT_SECRET=s04-test-only-admin-key-longer-than-thirty-two-bytes",
        "AMAP_WEB_SERVICE_KEY=test",
        "DEEPSEEK_BASE_URL=http://127.0.0.1:1",
        "DEEPSEEK_API_KEY=test",
        "DEEPSEEK_CHAT_MODEL=deepseek-chat",
        "app.record-image.cleanup-enabled=true",
        "app.record-image.cleanup-dry-run=false",
        "app.record-image.cleanup-initial-delay-ms=3600000",
        "app.record-image.cleanup-interval-ms=3600000",
        "app.record-image.orphan-retention=PT1H",
        "app.record-image.reservation-timeout=PT10M",
        "app.record-image.cleanup-retry-delay=PT1H",
        "app.record-image.cleanup-batch-size=100"
})
@Timeout(180)
class RecordImageLifecycleMySqlTest {
    private static final byte[] PNG_BYTES = makePng();
    private static final Path TEMP_ROOT = createTempRoot();
    private static final Path RECORDS_DIRECTORY = TEMP_ROOT.resolve("records");
    private static final Path STAGING_DIRECTORY = TEMP_ROOT.resolve("staging");

    @DynamicPropertySource
    static void localTestDatabaseAndStorage(DynamicPropertyRegistry properties) {
        String port = envOrDefault("S04_DB_PORT", "3306");
        String username = envOrDefault("S04_DB_USERNAME", "root");
        String password = System.getenv("S04_DB_PASSWORD");
        String database = envOrDefault("S04_DB_NAME", "ming_s04_test");
        if (!port.matches("[1-9][0-9]{3,4}") || Integer.parseInt(port) > 65535
                || !database.matches("[A-Za-z0-9_]+")
                || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("请配置 S04_DB_PASSWORD，并检查 S04_DB_PORT、S04_DB_USERNAME、S04_DB_NAME");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port + "/" + database
                + "?serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> username);
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> username);
        properties.add("spring.flyway.password", () -> password);
        properties.add("app.record-image.record-directory", RECORDS_DIRECTORY::toString);
        properties.add("app.record-image.staging-directory", STAGING_DIRECTORY::toString);
        properties.add("app.record-image.max-quota-bytes", () -> Long.toString(PNG_BYTES.length * 20L));
    }

    @Autowired
    private RecordImageService imageService;

    @Autowired
    private UploadFileTxService fileTransactions;

    @Autowired
    private UploadCleanupService cleanupService;

    @Autowired
    private TeaRecordService teaRecordService;

    @Autowired
    private RecordImageStorage storage;

    @Autowired
    private RecordImageProperties properties;

    @Autowired
    private UploadFileMapper fileMapper;

    @Autowired
    private UploadFileReferenceMapper referenceMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private PointService pointService;

    private final List<Long> createdUserIds = new ArrayList<>();
    private long defaultMaxQuotaBytes;
    private String defaultStagingDirectory;

    @BeforeEach
    void rememberMutableProperties() {
        defaultMaxQuotaBytes = properties.getMaxQuotaBytes();
        defaultStagingDirectory = properties.getStagingDirectory();
    }

    @AfterEach
    void cleanOwnedRowsAndTemporaryFiles() {
        properties.setMaxQuotaBytes(defaultMaxQuotaBytes);
        properties.setStagingDirectory(defaultStagingDirectory);
        for (Long userId : createdUserIds) {
            List<String> names = jdbcTemplate.queryForList(
                    "SELECT storage_name FROM upload_file WHERE owner_user_id = ?", String.class, userId);
            jdbcTemplate.update("""
                    DELETE r FROM upload_file_reference r
                    INNER JOIN upload_file f ON f.id = r.file_id
                    WHERE f.owner_user_id = ?
                    """, userId);
            jdbcTemplate.update("DELETE FROM tea_record WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM upload_file WHERE owner_user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM upload_quota WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM user WHERE id = ?", userId);
            for (String name : names) {
                deleteRecursively(RECORDS_DIRECTORY.resolve(name));
            }
        }
        createdUserIds.clear();
        clearDirectory(RECORDS_DIRECTORY);
        clearDirectory(STAGING_DIRECTORY);
    }

    @AfterAll
    static void removeTemporaryRoot() {
        deleteRecursively(TEMP_ROOT);
    }

    @Test
    void previewIsReadOnlyAndExecuteReclaimsOnlyConfirmedExpiredManagedFiles() throws Exception {
        long userId = newUser("lifecycle");

        // 上传后从未保存：有效 ACTIVE、无引用，但超过保留期后可以被回收。
        UploadFile abandoned = fileByUrl(upload(userId));
        backdate(abandoned.getId(), Duration.ofHours(2));

        // 已发布但激活前崩溃留下的 RESERVED：文件存在，预占超时后回收并结算。
        String reservedName = UUID.randomUUID() + ".png";
        UploadFile reserved = fileTransactions.reserve(
                userId, PNG_BYTES.length, reservedName, "png", "image/png");
        Files.write(storage.recordPath(reservedName), PNG_BYTES);
        backdate(reserved.getId(), Duration.ofMinutes(20));

        // 已绑定图片即使被外部改成很早的时间，只要有引用就必须保留。
        UploadFile referenced = fileByUrl(upload(userId));
        TeaRecordVO record = teaRecordService.create(userId, request("有引用的老照片",
                List.of("/uploads/records/" + referenced.getStorageName())));
        backdate(referenced.getId(), Duration.ofHours(2));

        UploadFile fresh = fileByUrl(upload(userId));
        String unknownName = UUID.randomUUID() + ".png";
        Path unknownHistory = RECORDS_DIRECTORY.resolve(unknownName);
        Files.createDirectories(unknownHistory.getParent());
        Files.write(unknownHistory, PNG_BYTES);

        Files.createDirectories(STAGING_DIRECTORY);
        Path stalePart = STAGING_DIRECTORY.resolve("upload-s04-stale.part");
        Path freshPart = STAGING_DIRECTORY.resolve("upload-s04-fresh.part");
        Files.write(stalePart, PNG_BYTES);
        Files.write(freshPart, PNG_BYTES);
        Files.setLastModifiedTime(stalePart, FileTime.fromMillis(System.currentTimeMillis() - 60 * 60 * 1000L));

        assertThat(usedBytes(userId)).isEqualTo(4L * PNG_BYTES.length);
        assertThat(fileMapper.selectByStorageName(unknownName)).as("未认领历史文件不能凭空有台账").isNull();

        UploadCleanupService.UploadCleanupReport preview = cleanupService.preview();

        assertThat(preview.dryRun()).isTrue();
        assertThat(preview.candidates()).extracting(UploadCleanupService.UploadCleanupCandidate::fileId,
                        UploadCleanupService.UploadCleanupCandidate::action)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(abandoned.getId(), "DELETE"),
                        org.assertj.core.groups.Tuple.tuple(reserved.getId(), "DELETE"));
        // 有引用的 ACTIVE/RESERVED 在候选查询中就被排除；未过期文件和未认领历史文件也不出现。
        assertThat(preview.candidates()).extracting(UploadCleanupService.UploadCleanupCandidate::fileId)
                .doesNotContain(referenced.getId(), fresh.getId());
        assertThat(preview.staleStaging()).containsExactly("upload-s04-stale.part");
        assertThat(preview.deleted()).isZero();
        assertThat(preview.failed()).isZero();
        assertThat(status(abandoned.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(status(reserved.getId())).isEqualTo(UploadFile.RESERVED);
        assertThat(status(referenced.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(usedBytes(userId)).isEqualTo(4L * PNG_BYTES.length);
        assertThat(recordPath(abandoned)).isRegularFile();
        assertThat(recordPath(reserved)).isRegularFile();
        assertThat(stalePart).isRegularFile();
        assertThat(freshPart).isRegularFile();
        assertThat(unknownHistory).isRegularFile();

        UploadCleanupService.UploadCleanupReport executed = cleanupService.cleanupOnce();

        // deleted 同时计数成功删除的临时分片：abandoned + reserved + stalePart。
        assertThat(executed.dryRun()).isFalse();
        assertThat(executed.deleted()).isEqualTo(3);
        assertThat(executed.failed()).isZero();
        assertThat(executed.candidates()).extracting(UploadCleanupService.UploadCleanupCandidate::fileId)
                .containsExactlyInAnyOrder(abandoned.getId(), reserved.getId());
        assertThat(status(abandoned.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(status(reserved.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(status(referenced.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(status(fresh.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(recordPath(abandoned)).doesNotExist();
        assertThat(recordPath(reserved)).doesNotExist();
        assertThat(recordPath(referenced)).isRegularFile();
        assertThat(recordPath(fresh)).isRegularFile();
        assertThat(unknownHistory).isRegularFile();
        assertThat(stalePart).doesNotExist();
        assertThat(freshPart).isRegularFile();
        assertThat(usedBytes(userId)).isEqualTo(2L * PNG_BYTES.length);
        assertThat(referenceMapper.countByFileId(referenced.getId())).isEqualTo(1);
        assertThat(teaRecordService.getDetail(userId, record.id()).images())
                .containsExactly("/uploads/records/" + referenced.getStorageName());

        // 重复执行是幂等的：不重复释放配额、不改变已结算记录。
        UploadCleanupService.UploadCleanupReport second = cleanupService.cleanupOnce();
        assertThat(second.deleted()).isZero();
        assertThat(second.failed()).isZero();
        assertThat(usedBytes(userId)).isEqualTo(2L * PNG_BYTES.length);
        assertThat(cleanupAttempts(abandoned.getId())).isEqualTo(1);
        assertThat(cleanupAttempts(reserved.getId())).isEqualTo(1);
        assertThat(freshPart).isRegularFile();
        assertThat(unknownHistory).isRegularFile();
    }

    @Test
    void sharedImageSurvivesReplaceRemoveAndOnlyLastReferenceReleaseStartsRetention() {
        long userId = newUser("shared");
        UploadFile first = fileByUrl(upload(userId));
        UploadFile second = fileByUrl(upload(userId));
        UploadFile third = fileByUrl(upload(userId));
        String firstUrl = publicUrl(first);
        String secondUrl = publicUrl(second);
        String thirdUrl = publicUrl(third);

        TeaRecordVO firstRecord = teaRecordService.create(userId, request("两条记录共享图", List.of(firstUrl, secondUrl)));
        TeaRecordVO secondRecord = teaRecordService.create(userId, request("第二条记录仍用共享图", List.of(firstUrl)));
        assertThat(referenceMapper.countByFileId(first.getId())).isEqualTo(2);
        assertThat(usedBytes(userId)).isEqualTo(3L * PNG_BYTES.length);

        // 只替换第一条记录中的第二张，同一条另行移除第一张：第一张仍被第二条记录使用。
        TeaRecordVO replaced = teaRecordService.update(userId, firstRecord.id(), request("替换其中一张", List.of(thirdUrl)));
        assertThat(replaced.images()).containsExactly(thirdUrl);
        assertThat(firstMapperCount(first.getId())).isEqualTo(1);
        assertThat(firstMapperCount(second.getId())).isZero();
        assertThat(firstMapperCount(third.getId())).isEqualTo(1);
        assertThat(usedBytes(userId)).isEqualTo(3L * PNG_BYTES.length);
        assertThat(recordPath(second)).as("移除引用后进入宽限期，不立即删除").isRegularFile();

        // 删除第二条记录会使第一张成为真正无引用；保留期从解除引用时重新计算。
        teaRecordService.delete(userId, secondRecord.id());
        assertThat(referenceMapper.countByFileId(first.getId())).isZero();
        assertThat(mapperSelect(first.getId()).getStatus()).isEqualTo(UploadFile.ACTIVE);
        backdate(first.getId(), Duration.ofHours(2));
        backdate(second.getId(), Duration.ofHours(2));

        UploadCleanupService.UploadCleanupReport report = cleanupService.cleanupOnce();

        assertThat(report.failed()).isZero();
        assertThat(report.deleted()).isEqualTo(2);
        assertThat(status(first.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(status(second.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(status(third.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(recordPath(first)).doesNotExist();
        assertThat(recordPath(second)).doesNotExist();
        assertThat(recordPath(third)).isRegularFile();
        assertThat(usedBytes(userId)).isEqualTo(PNG_BYTES.length);
        assertThat(teaRecordService.getDetail(userId, firstRecord.id()).images()).containsExactly(thirdUrl);
        assertThat(firstMapperCount(third.getId())).isEqualTo(1);
    }

    @Test
    void deletionFailureKeepsPendingAndQuotaThenOneRetryFinalizesExactlyOnce() throws Exception {
        long userId = newUser("retry");
        UploadFile file = fileByUrl(upload(userId));
        backdate(file.getId(), Duration.ofHours(2));
        Path published = recordPath(file);

        // 在精确的受管目标位置放一个非空目录，让 Files.deleteIfExists 在 Windows/Linux 上都真实失败。
        Files.delete(published);
        Files.createDirectory(published);
        Path blocker = published.resolve("retry-later.txt");
        Files.writeString(blocker, "still here");

        UploadCleanupService.UploadCleanupReport failed = cleanupService.cleanupOnce();
        assertThat(failed.deleted()).isZero();
        assertThat(failed.failed()).isEqualTo(1);
        assertThat(status(file.getId())).isEqualTo(UploadFile.DELETE_PENDING);
        assertThat(cleanupAttempts(file.getId())).isEqualTo(1);
        assertThat(usedBytes(userId)).as("文件未删除前不得结算配额").isEqualTo(PNG_BYTES.length);
        assertThat(blocker).isRegularFile();

        // 未到重试间隔，重复执行不重复认领，也不会错误释放配额。
        UploadCleanupService.UploadCleanupReport tooEarly = cleanupService.cleanupOnce();
        assertThat(tooEarly.deleted()).isZero();
        assertThat(tooEarly.failed()).isZero();
        assertThat(status(file.getId())).isEqualTo(UploadFile.DELETE_PENDING);
        assertThat(cleanupAttempts(file.getId())).isEqualTo(1);
        assertThat(usedBytes(userId)).isEqualTo(PNG_BYTES.length);

        Files.delete(blocker);
        backdate(file.getId(), Duration.ofHours(2));
        UploadCleanupService.UploadCleanupReport retried = cleanupService.cleanupOnce();
        assertThat(retried.deleted()).isEqualTo(1);
        assertThat(retried.failed()).isZero();
        assertThat(status(file.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(cleanupAttempts(file.getId())).isEqualTo(2);
        assertThat(usedBytes(userId)).isZero();
        assertThat(published).doesNotExist();

        UploadCleanupService.UploadCleanupReport afterwards = cleanupService.cleanupOnce();
        assertThat(afterwards.deleted()).isZero();
        assertThat(afterwards.failed()).isZero();
        assertThat(cleanupAttempts(file.getId())).isEqualTo(2);
        assertThat(usedBytes(userId)).isZero();
    }

    @Test
    void concurrentUploadsOverQuotaAcceptOnlyTheExactFitAndLeaveNoReservationsOrStagingFiles() throws Exception {
        long userId = newUser("quota");
        properties.setMaxQuotaBytes(PNG_BYTES.length * 3L);
        int workers = 16;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        List<Future<RecordImageUploadVO>> futures = new ArrayList<>();
        Set<String> acceptedUrls = new HashSet<>();
        List<Integer> failedCodes = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("等待并发起点超时");
                    return imageService.store(image(), userId);
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<RecordImageUploadVO> future : futures) {
                try {
                    acceptedUrls.add(future.get(45, TimeUnit.SECONDS).url());
                } catch (ExecutionException exception) {
                    assertThat(exception.getCause()).isInstanceOf(BizException.class);
                    failedCodes.add(((BizException) exception.getCause()).getCode());
                }
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(acceptedUrls).hasSize(3);
        assertThat(failedCodes).hasSize(workers - 3).containsOnly(400);
        assertThat(usedBytes(userId)).isEqualTo(3L * PNG_BYTES.length);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM upload_file WHERE owner_user_id = ? AND status = 'ACTIVE'",
                Long.class, userId)).isEqualTo(3L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM upload_file WHERE owner_user_id = ? AND status <> 'ACTIVE'",
                Long.class, userId)).isZero();
        for (String url : acceptedUrls) {
            UploadFile file = fileByUrl(url);
            assertThat(file.getOwnerUserId()).isEqualTo(userId);
            assertThat(file.getStatus()).isEqualTo(UploadFile.ACTIVE);
            assertThat(file.getSizeBytes()).isEqualTo((long) PNG_BYTES.length);
            assertThat(recordPath(file)).isRegularFile().hasSize(PNG_BYTES.length);
        }
        assertThat(stagingFileNames()).isEmpty();
    }

    @Test
    void stagingWriteFailureLeavesNoLedgerReservationOrQuotaAccount() throws Exception {
        long userId = newUser("diskfail");
        Path hostileStaging = TEMP_ROOT.resolve("staging-path-is-a-regular-file");
        Files.write(hostileStaging, new byte[]{1, 2, 3});
        properties.setStagingDirectory(hostileStaging.toString());

        assertThatThrownBy(() -> imageService.store(image(), userId))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(500);
                    assertThat(exception.getMessage()).contains("图片保存失败");
                });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM upload_file WHERE owner_user_id = ?", Long.class, userId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM upload_quota WHERE user_id = ?", Long.class, userId)).isZero();
        assertThat(stagingFileNames()).isEmpty();
        assertThat(hostileStaging).isRegularFile();
    }

    @Test
    void cleanupWaitsForAnUncommittedBindingAndThenSeesItsReference() throws Exception {
        long userId = newUser("inflight");
        UploadFile file = fileByUrl(upload(userId));
        String url = publicUrl(file);
        backdate(file.getId(), Duration.ofHours(2));
        assertThat(usedBytes(userId)).isEqualTo(PNG_BYTES.length);

        CountDownLatch transactionIsHoldingFileLock = new CountDownLatch(1);
        CountDownLatch allowCommit = new CountDownLatch(1);
        doAnswer(invocation -> {
            transactionIsHoldingFileLock.countDown();
            if (!allowCommit.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("测试等待提交信号超时");
            }
            return invocation.callRealMethod();
        }).when(pointService).rewardDailyTeaRecord(anyLong(), anyLong());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        Future<TeaRecordVO> binding = null;
        Future<UploadCleanupService.UploadCleanupReport> cleaning = null;
        try {
            binding = executor.submit(() -> teaRecordService.create(userId, request("绑定进行中", List.of(url))));
            assertThat(transactionIsHoldingFileLock.await(15, TimeUnit.SECONDS))
                    .as("绑定事务应已插入未提交记录并持有文件行锁").isTrue();
            assertThat(binding.isDone()).isFalse();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM upload_file_reference WHERE file_id = ?", Long.class, file.getId())).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM tea_record WHERE user_id = ?", Long.class, userId))
                    .as("其它连接读不到尚未提交的记录和引用").isZero();

            cleaning = executor.submit(cleanupService::cleanupOnce);
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            boolean cleanupIsWaitingForBinding = false;
            while (System.nanoTime() < deadlineNanos) {
                Long waits = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM performance_schema.data_lock_waits", Long.class);
                if (waits != null && waits > 0) {
                    cleanupIsWaitingForBinding = true;
                    break;
                }
                if (cleaning.isDone()) break;
                Thread.sleep(25);
            }
            assertThat(cleanupIsWaitingForBinding).as("清理应阻塞在正在绑定的文件行锁上，不能越过绑定先删除").isTrue();
            assertThat(cleaning.isDone()).as("绑定事务尚未提交，清理不应完成").isFalse();
            assertThat(status(file.getId())).isEqualTo(UploadFile.ACTIVE);
            assertThat(recordPath(file)).isRegularFile();

            allowCommit.countDown();
            TeaRecordVO created = binding.get(30, TimeUnit.SECONDS);
            UploadCleanupService.UploadCleanupReport report = cleaning.get(30, TimeUnit.SECONDS);

            assertThat(created.images()).containsExactly(url);
            assertThat(report.deleted()).isZero();
            assertThat(report.failed()).isZero();
            assertThat(status(file.getId())).isEqualTo(UploadFile.ACTIVE);
            assertThat(referenceMapper.countByFileId(file.getId())).isEqualTo(1);
            assertThat(recordPath(file)).isRegularFile();
            assertThat(usedBytes(userId)).isEqualTo(PNG_BYTES.length);
            assertThat(cleanupAttempts(file.getId())).isZero();
        } finally {
            allowCommit.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            if (binding != null && binding.isDone() && !binding.isCancelled()) {
                try {
                    binding.get(5, TimeUnit.SECONDS);
                } catch (ExecutionException ignored) {
                    // 原始失败已由上面的断言或测试失败日志呈现，finally 仅负责回收线程和锁。
                }
            }
            reset(pointService);
        }
    }

    @Test
    void pendingRowThatHasAReferenceIsRestoredAndOnlyDeletedAfterReferenceIsRemoved() {
        long userId = newUser("restore");
        UploadFile file = fileByUrl(upload(userId));
        String url = publicUrl(file);
        TeaRecordVO record = teaRecordService.create(userId, request("恢复误入待回收状态的图片", List.of(url)));

        // 模拟外部/历史异常把仍有引用的行置为 PENDING：清理器不能删，必须恢复 ACTIVE。
        backdate(file.getId(), Duration.ofHours(2));
        jdbcTemplate.update("UPDATE upload_file SET status = 'DELETE_PENDING' WHERE id = ?", file.getId());
        backdate(file.getId(), Duration.ofHours(2));

        UploadCleanupService.UploadCleanupReport restored = cleanupService.cleanupOnce();
        assertThat(restored.deleted()).isZero();
        assertThat(restored.failed()).isZero();
        assertThat(restored.restored()).containsExactly("FILE:" + file.getId());
        assertThat(status(file.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(recordPath(file)).isRegularFile();
        assertThat(usedBytes(userId)).isEqualTo(PNG_BYTES.length);
        assertThat(referenceMapper.countByFileId(file.getId())).isEqualTo(1);

        // 正常移除最后引用后，只有再过保留期才允许回收。
        TeaRecordVO updated = teaRecordService.update(userId, record.id(), request("移除照片但保留记录", List.of()));
        assertThat(updated.images()).isEmpty();
        assertThat(referenceMapper.countByFileId(file.getId())).isZero();
        UploadCleanupService.UploadCleanupReport stillFresh = cleanupService.cleanupOnce();
        assertThat(stillFresh.deleted()).isZero();
        assertThat(status(file.getId())).isEqualTo(UploadFile.ACTIVE);
        assertThat(recordPath(file)).isRegularFile();

        backdate(file.getId(), Duration.ofHours(2));
        UploadCleanupService.UploadCleanupReport expired = cleanupService.cleanupOnce();
        assertThat(expired.deleted()).isEqualTo(1);
        assertThat(expired.failed()).isZero();
        assertThat(status(file.getId())).isEqualTo(UploadFile.DELETED);
        assertThat(recordPath(file)).doesNotExist();
        assertThat(usedBytes(userId)).isZero();
    }

    private long newUser(String label) {
        String username = "s04_" + label + "_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO user (username, password_hash) VALUES (?, ?)",
                username, "integration-test-only-not-a-password-hash");
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM user WHERE username = ?", Long.class, username);
        assertThat(userId).isNotNull();
        createdUserIds.add(userId);
        return userId;
    }

    private String upload(long userId) {
        RecordImageUploadVO uploaded = imageService.store(image(), userId);
        assertThat(uploaded.url()).startsWith("/uploads/records/");
        return uploaded.url();
    }

    private UploadFile fileByUrl(String url) {
        String name = RecordImageUrls.storageName(url);
        assertThat(name).as("上传返回的应为受管公开URL").isNotNull();
        UploadFile file = fileMapper.selectByStorageName(name);
        assertThat(file).isNotNull();
        return file;
    }

    private UploadFile mapperSelect(long fileId) {
        return fileMapper.selectById(fileId);
    }

    private String status(long fileId) {
        return mapperSelect(fileId).getStatus();
    }

    private int firstMapperCount(long fileId) {
        return Math.toIntExact(referenceMapper.countByFileId(fileId));
    }

    private int cleanupAttempts(long fileId) {
        Integer attempts = jdbcTemplate.queryForObject(
                "SELECT cleanup_attempts FROM upload_file WHERE id = ?", Integer.class, fileId);
        return attempts == null ? 0 : attempts;
    }

    private long usedBytes(long userId) {
        Long used = jdbcTemplate.queryForObject(
                "SELECT used_bytes FROM upload_quota WHERE user_id = ?", Long.class, userId);
        return used == null ? 0 : used;
    }

    private void backdate(long fileId, Duration age) {
        int changed = jdbcTemplate.update("UPDATE upload_file SET updated_at = ? WHERE id = ?",
                LocalDateTime.now().minus(age), fileId);
        assertThat(changed).isEqualTo(1);
    }

    private Path recordPath(UploadFile file) {
        return storage.recordPath(file.getStorageName());
    }

    private static String publicUrl(UploadFile file) {
        return "/uploads/records/" + file.getStorageName();
    }

    private List<String> stagingFileNames() throws IOException {
        if (!Files.isDirectory(STAGING_DIRECTORY)) return List.of();
        try (Stream<Path> children = Files.list(STAGING_DIRECTORY)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static TeaRecordSaveRequest request(String teaName, List<String> images) {
        return new TeaRecordSaveRequest(
                teaName, "绿茶", null, "线上购买", new BigDecimal("12.50"),
                85, 5, "S04 生命周期集成测试", images, null);
    }

    private static MockMultipartFile image() {
        return new MockMultipartFile("file", "s04-lifecycle.png", "image/png", PNG_BYTES);
    }

    private static byte[] makePng() {
        try {
            BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, 0xFF8C5A3C);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static Path createTempRoot() {
        try {
            return Files.createTempDirectory("ming-cup-s04-lifecycle-");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void clearDirectory(Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> children = Files.list(directory)) {
            for (Path child : children.toList()) {
                deleteRecursively(child);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void deleteRecursively(Path path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> paths = Files.walk(path)) {
            paths.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            });
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
