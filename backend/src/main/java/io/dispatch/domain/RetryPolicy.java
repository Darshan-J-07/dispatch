package io.dispatch.domain;

import java.time.Duration;
import java.util.random.RandomGenerator;

public record RetryPolicy(Duration base, Duration limit) {
    public RetryPolicy {
        if (base.toMillis() < 1 || limit.compareTo(base) < 0 || limit.toMillis() > 86_400_000) {
            throw new IllegalArgumentException("Invalid retry bounds");
        }
    }

    public Duration delay(int attempt, RandomGenerator random) {
        if (attempt < 1) throw new IllegalArgumentException("Attempt must be positive");
        long ceiling = Math.min(limit.toMillis(), base.toMillis() << Math.min(attempt - 1, 30));
        return Duration.ofMillis(random.nextLong((ceiling + 1) / 2, ceiling + 1));
    }
}
