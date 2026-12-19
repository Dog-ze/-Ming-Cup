package com.example.backend.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("app.login-rate-limit")
public record LoginRateLimitProperties(
        @DefaultValue("true") boolean enabled,
        Policy user,
        Policy admin
) {
    public record Policy(int maxFailures, Duration window, Duration cooldown,
                         int maxSourceFailures, int maxConcurrent) {
        public Policy {
            if (maxFailures <= 0 || maxSourceFailures <= 0 || maxConcurrent <= 0) {
                throw new IllegalArgumentException("登录限流次数和并发额度必须大于零");
            }
            validateDuration(window);
            validateDuration(cooldown);
        }

        private static void validateDuration(Duration duration) {
            if (duration == null || duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException("登录限流窗口和冷却时间必须大于零");
            }
            duration.toNanos();
        }
    }

    public LoginRateLimitProperties {
        if (user == null) {
            user = new Policy(5, Duration.ofMinutes(10), Duration.ofMinutes(10), 30, 2);
        }
        if (admin == null) {
            admin = new Policy(5, Duration.ofMinutes(15), Duration.ofMinutes(15), 15, 1);
        }
    }
}
