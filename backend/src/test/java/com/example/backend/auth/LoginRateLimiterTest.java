package com.example.backend.auth;

import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static com.example.backend.auth.LoginRateLimiter.Realm.ADMIN;
import static com.example.backend.auth.LoginRateLimiter.Realm.USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class LoginRateLimiterTest {
    private final AtomicLong now = new AtomicLong();
    private final LoginRateLimiter limiter = createLimiter(true);

    @Test
    void blocksAtThresholdAndRestoresWithoutExtendingCooldown() {
        bad(USER, "ip-a", "alice");
        bad(USER, "ip-b", "alice");
        assertThat(error(() -> login(USER, "ip-c", "alice", () -> true)).getMessage()).contains("2 分钟");

        advance(Duration.ofSeconds(70));
        assertThat(error(() -> login(USER, "ip-c", "alice", () -> true)).getMessage()).contains("50 秒");

        advance(Duration.ofSeconds(50));
        assertThat(login(USER, "ip-c", "alice", () -> true)).isTrue();
    }

    @Test
    void successClearsOnlyItsAccountAndSourceCountsAcrossAccounts() {
        bad(USER, "shared", "alice");
        bad(USER, "shared", "bob");
        assertThat(login(USER, "shared", "alice", () -> true)).isTrue();
        bad(USER, "other", "bob");
        assertLimited(() -> login(USER, "other", "bob", () -> true));

        // Alice 的成功没有清掉 shared 的两个失败，也没有清掉 Bob 的失败。
        bad(USER, "shared", "charlie");
        assertLimited(() -> login(USER, "shared", "dana", () -> true));
        bad(USER, "other", "alice");
        assertThat(login(USER, "another", "alice", () -> true)).isTrue();
    }

    @Test
    void userAndAdminCountersAndPoliciesAreIndependent() {
        bad(USER, "shared", "alice");
        bad(USER, "shared", "alice");
        assertThat(login(ADMIN, "shared", "alice", () -> true)).isTrue();
        bad(ADMIN, "shared", "alice");
        assertLimited(() -> login(ADMIN, "shared", "bob", () -> true));
        assertThat(login(USER, "shared", "bob", () -> true)).isTrue();
    }

    @Test
    void competingRequestsReserveAccountAndRemainingFailureBudgetBeforeCheckingPassword() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch inside = new CountDownLatch(2);
        CountDownLatch finish = new CountDownLatch(1);
        Supplier<Boolean> blocked = () -> {
            inside.countDown();
            await(finish);
            return true;
        };
        try {
            Future<Boolean> first = executor.submit(() -> login(USER, "ip-a", "alice", blocked));
            Future<Boolean> second = executor.submit(() -> login(USER, "ip-b", "alice", blocked));
            await(inside);
            assertThat(error(() -> login(USER, "ip-c", "alice", () -> true)).getMessage()).contains("请求过于频繁");
            finish.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(5, TimeUnit.SECONDS)).isTrue();

            bad(USER, "ip-a", "alice");
            try (LoginRateLimiter.Attempt attempt = limiter.acquire(USER, "ip-b")) {
                assertThat(attempt.authenticate("alice", () -> {
                    assertLimited(() -> login(USER, "ip-c", "alice", () -> true));
                    return true;
                })).isTrue();
            }
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void rejectedAccountAndUnexpectedErrorsReturnSourceReservations() {
        try (LoginRateLimiter.Attempt first = limiter.acquire(ADMIN, "ip-a")) {
            assertThat(first.authenticate("alice", () -> {
                assertLimited(() -> login(ADMIN, "ip-b", "alice", () -> true));
                assertThat(login(ADMIN, "ip-b", "bob", () -> true)).isTrue();
                return true;
            })).isTrue();
        }

        for (int index = 0; index < 3; index++) {
            assertThat(error(() -> login(ADMIN, "ip-a", "alice", () -> {
                throw new BizException(40103, "账号已停用");
            })).getCode()).isEqualTo(40103);
        }
        assertThat(login(ADMIN, "ip-a", "alice", () -> true)).isTrue();
    }

    @Test
    void oldFailureCannotModifyNewWindowAndStillOccupiesConcurrencySlotUntilReleased() {
        try (LoginRateLimiter.Attempt old = limiter.acquire(USER, "ip-a")) {
            assertThat(error(() -> old.authenticate("alice", () -> {
                advance(Duration.ofMinutes(1));
                bad(USER, "ip-a", "alice");
                assertLimited(() -> login(USER, "ip-b", "alice", () -> true));
                throw new BizException(40102, "账号或密码错误");
            })).getCode()).isEqualTo(40102);
        }
        // 只保留新窗口中的一次失败。
        bad(USER, "ip-b", "alice");
        assertLimited(() -> login(USER, "ip-c", "alice", () -> true));
    }

    @Test
    void countsStartFreshAfterObservationWindowAndOldSuccessCannotClearNewFailures() {
        try (LoginRateLimiter.Attempt old = limiter.acquire(USER, "ip-a")) {
            assertThat(old.authenticate("alice", () -> {
                advance(Duration.ofMinutes(1));
                bad(USER, "ip-a", "alice");
                return true;
            })).isTrue();
        }
        bad(USER, "ip-a", "alice");
        assertLimited(() -> login(USER, "ip-a", "alice", () -> true));

        bad(USER, "ip-b", "bob");
        advance(Duration.ofMinutes(1));
        bad(USER, "ip-b", "bob");
        assertThat(login(USER, "ip-b", "bob", () -> true)).isTrue();
    }

    @Test
    void disabledLimiterDoesNotBlockAuthentication() {
        LoginRateLimiter disabled = createLimiter(false);
        for (int index = 0; index < 3; index++) {
            try (LoginRateLimiter.Attempt attempt = disabled.acquire(ADMIN, "same-ip")) {
                assertThat(error(() -> attempt.authenticate("alice", () -> {
                    throw new BizException(40102, "账号或密码错误");
                })).getCode()).isEqualTo(40102);
            }
        }
        try (LoginRateLimiter.Attempt attempt = disabled.acquire(ADMIN, "same-ip")) {
            assertThat(attempt.authenticate("alice", () -> true)).isTrue();
        }
    }

    private LoginRateLimiter createLimiter(boolean enabled) {
        Duration window = Duration.ofMinutes(1);
        Duration cooldown = Duration.ofMinutes(2);
        return new LoginRateLimiter(new LoginRateLimitProperties(enabled,
                new LoginRateLimitProperties.Policy(2, window, cooldown, 3, 2),
                new LoginRateLimitProperties.Policy(1, window, cooldown, 1, 1)), now::get);
    }

    private void advance(Duration duration) {
        now.addAndGet(duration.toNanos());
    }

    private boolean login(LoginRateLimiter.Realm realm, String source, String account, Supplier<Boolean> handler) {
        try (LoginRateLimiter.Attempt attempt = limiter.acquire(realm, source)) {
            return attempt.authenticate(account, handler);
        }
    }

    private void bad(LoginRateLimiter.Realm realm, String source, String account) {
        assertThat(error(() -> login(realm, source, account, () -> {
            throw new BizException(40102, "账号或密码错误");
        })).getCode()).isEqualTo(40102);
    }

    private static void assertLimited(Runnable action) {
        assertThat(error(action).getCode()).isEqualTo(42902);
    }

    private static BizException error(Runnable action) {
        BizException failure = catchThrowableOfType(BizException.class, action::run);
        assertThat(failure).isNotNull();
        return failure;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
