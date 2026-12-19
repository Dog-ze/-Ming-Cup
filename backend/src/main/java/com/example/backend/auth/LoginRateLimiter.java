package com.example.backend.auth;

import com.example.backend.common.BizException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
@EnableConfigurationProperties(LoginRateLimitProperties.class)
public class LoginRateLimiter {
    public enum Realm { USER, ADMIN }

    private enum Outcome { SUCCESS, INVALID_CREDENTIALS, NEUTRAL }

    private static final int RATE_LIMIT_CODE = 42902;
    private static final int MAX_KEYS_PER_DIMENSION = 100_000;
    private static final long NANOS_PER_SECOND = TimeUnit.SECONDS.toNanos(1);

    private final boolean enabled;
    private final Limits users;
    private final Limits admins;

    @Autowired
    public LoginRateLimiter(LoginRateLimitProperties properties) {
        this(properties, Ticker.systemTicker());
    }

    LoginRateLimiter(LoginRateLimitProperties properties, Ticker ticker) {
        enabled = properties.enabled();
        users = new Limits(properties.user(), ticker);
        admins = new Limits(properties.admin(), ticker);
    }

    public Attempt acquire(Realm realm, String remoteAddress) {
        Limits limits = realm == Realm.ADMIN ? admins : users;
        return new Attempt(limits, enabled ? limits.acquireSource(remoteAddress) : null);
    }

    public static String accountKey(Long id, String loginType, String normalizedAccount) {
        return id != null ? "id:" + id
                : "input:" + loginType + ":" + normalizedAccount.toLowerCase(Locale.ROOT);
    }

    public static final class Attempt implements AutoCloseable {
        private final Limits limits;
        private final Reservation source;
        private Reservation account;
        private Outcome outcome = Outcome.NEUTRAL;
        private boolean closed;

        private Attempt(Limits limits, Reservation source) {
            this.limits = limits;
            this.source = source;
        }

        public <T> T authenticate(String accountKey, Supplier<T> authentication) {
            if (closed || account != null) {
                throw new IllegalStateException("登录额度只能用于一次认证");
            }
            if (source == null) {
                return authentication.get();
            }
            account = limits.acquireAccount(accountKey);
            try {
                T result = authentication.get();
                outcome = Outcome.SUCCESS;
                return result;
            } catch (BizException exception) {
                if (exception.getCode() == 40102) {
                    outcome = Outcome.INVALID_CREDENTIALS;
                }
                throw exception;
            }
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                if (source != null) {
                    limits.finish(source, account, outcome);
                }
            }
        }
    }

    private static final class Limits {
        private final Ticker ticker;
        private final long windowNanos;
        private final long cooldownNanos;
        private final CounterStore accounts;
        private final CounterStore sources;

        private Limits(LoginRateLimitProperties.Policy policy, Ticker ticker) {
            this.ticker = ticker;
            windowNanos = policy.window().toNanos();
            cooldownNanos = policy.cooldown().toNanos();
            accounts = new CounterStore(ticker, policy.maxFailures(), policy.maxConcurrent());
            sources = new CounterStore(ticker, policy.maxSourceFailures(), policy.maxSourceFailures());
        }

        // 每个角色使用自己的短临界区，查询数据库和校验密码均在临界区外执行。
        synchronized Reservation acquireSource(String key) {
            return reserve(sources, key);
        }

        synchronized Reservation acquireAccount(String key) {
            return reserve(accounts, key);
        }

        private Reservation reserve(CounterStore store, String key) {
            long now = ticker.read();
            Counter counter = store.cache.getIfPresent(key);
            if (counter == null) {
                if (store.cache.estimatedSize() >= MAX_KEYS_PER_DIMENSION) {
                    store.cache.cleanUp();
                    if (store.cache.estimatedSize() >= MAX_KEYS_PER_DIMENSION) {
                        throw busy();
                    }
                }
                counter = new Counter();
            }

            Window window = counter.window;
            if (window == null || window.deadline - now <= 0) {
                window = new Window(now + windowNanos);
                counter.window = window;
            }

            if (window.cooling) {
                long remaining = window.deadline - now;
                long retryAfterSeconds = 1 + (remaining - 1) / NANOS_PER_SECOND;
                throw new BizException(RATE_LIMIT_CODE, "登录失败次数过多，请 "
                        + (retryAfterSeconds >= 60 ? (1 + (retryAfterSeconds - 1) / 60) + " 分钟"
                                                   : retryAfterSeconds + " 秒")
                        + "后重试");
            }
            if (counter.inFlight >= store.maxConcurrent
                    || (long) window.failures + counter.inFlight >= store.maxFailures) {
                throw busy();
            }

            counter.inFlight++;
            store.cache.put(key, counter);
            return new Reservation(store, key, counter, window);
        }

        synchronized void finish(Reservation source, Reservation account, Outcome outcome) {
            long now = ticker.read();
            if (account != null) {
                settle(account, outcome, now);
            }
            settle(source, outcome == Outcome.SUCCESS ? Outcome.NEUTRAL : outcome, now);
        }

        private void settle(Reservation reservation, Outcome outcome, long now) {
            Counter counter = reservation.counter();
            Window window = counter.window;
            CounterStore store = reservation.store();

            // 窗口结束后，旧请求只归还并发额度。
            if (window == reservation.window() && window.deadline - now > 0 && !window.cooling) {
                if (outcome == Outcome.SUCCESS) {
                    window.failures = 0;
                } else if (outcome == Outcome.INVALID_CREDENTIALS && ++window.failures >= store.maxFailures) {
                    window.cooling = true;
                    window.deadline = now + cooldownNanos;
                }
            }

            counter.inFlight--;
            if (counter.inFlight == 0 && (window.failures == 0 || window.deadline - now <= 0)) {
                store.cache.invalidate(reservation.key());
            } else {
                store.cache.put(reservation.key(), counter);
            }
        }
    }

    private static BizException busy() {
        return new BizException(RATE_LIMIT_CODE, "登录请求过于频繁，请稍后再试");
    }

    private static final class CounterStore {
        private final int maxFailures;
        private final int maxConcurrent;
        private final Cache<String, Counter> cache;

        private CounterStore(Ticker ticker, int maxFailures, int maxConcurrent) {
            this.maxFailures = maxFailures;
            this.maxConcurrent = maxConcurrent;
            // 满容量时拒绝新键，避免逐出已有的冷却记录。结束最后一个请求后恢复有效期。
            cache = Caffeine.newBuilder().ticker(ticker).expireAfter(new Expiry<String, Counter>() {
                @Override
                public long expireAfterCreate(String key, Counter counter, long now) {
                    return counter.inFlight > 0 ? Long.MAX_VALUE : Math.max(0, counter.window.deadline - now);
                }

                @Override
                public long expireAfterUpdate(String key, Counter counter, long now, long currentDuration) {
                    return expireAfterCreate(key, counter, now);
                }

                @Override
                public long expireAfterRead(String key, Counter counter, long now, long currentDuration) {
                    return currentDuration;
                }
            }).build();
        }
    }

    private static final class Counter {
        private int inFlight;
        private Window window;
    }

    private static final class Window {
        private long deadline;
        private int failures;
        private boolean cooling;

        private Window(long deadline) {
            this.deadline = deadline;
        }
    }

    private record Reservation(CounterStore store, String key, Counter counter, Window window) {
    }
}
