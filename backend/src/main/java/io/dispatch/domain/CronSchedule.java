package io.dispatch.domain;

import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.scheduling.support.CronExpression;

public final class CronSchedule {
    private CronSchedule() {}

    public static Instant next(String expression, Instant after) {
        if (expression == null || expression.isBlank() || expression.length() > 120) {
            throw new DomainError(400, "A cron expression is required");
        }
        try {
            var next = CronExpression.parse(expression).next(after.atOffset(ZoneOffset.UTC));
            if (next != null) return next.toInstant();
        } catch (IllegalArgumentException e) {
            throw new DomainError(400, "Invalid six-field cron expression");
        }
        throw new DomainError(400, "Cron expression has no future occurrence");
    }
}
