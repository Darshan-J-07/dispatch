package io.dispatch.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record JobSpec(String name, String handler, JsonNode payload, Integer priority, Instant runAt,
                      Instant expiresAt, Integer timeoutMs, Integer maxAttempts) {

    public JobSpec normalized() {
        if (name == null || name.isBlank() || name.length() > 120) invalid("Name must contain 1–120 characters");
        if (handler == null || !handler.matches("[a-z][a-z0-9-]{0,31}")) invalid("Invalid handler");
        if (payload == null || !payload.isObject() || payload.toString().length() > 160_000) invalid("Payload must be a bounded JSON object");
        int actualPriority = within(priority, 2, 0, 4, "priority");
        int actualTimeout = within(timeoutMs, 30_000, 100, 300_000, "timeoutMs");
        int actualAttempts = within(maxAttempts, 3, 1, 10, "maxAttempts");
        if (expiresAt != null && runAt != null && !expiresAt.isAfter(runAt)) {
            invalid("Expiration must follow the scheduled time");
        }
        return new JobSpec(name.strip(), handler, payload, actualPriority, runAt, expiresAt, actualTimeout, actualAttempts);
    }

    private static int within(Integer input, int fallback, int min, int max, String field) {
        int value = input == null ? fallback : input;
        if (value < min || value > max) invalid(field + " must be between " + min + " and " + max);
        return value;
    }

    private static void invalid(String message) { throw new DomainError(400, message); }
}
