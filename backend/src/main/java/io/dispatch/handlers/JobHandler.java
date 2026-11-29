package io.dispatch.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

public interface JobHandler {
    String name();
    default void validate(JsonNode payload) {}
    JsonNode execute(JsonNode payload, Context context) throws Exception;

    record Context(UUID jobId, int tryNumber) {}

    final class Rejected extends RuntimeException {
        public Rejected(String message) { super(message); }
    }

    final class Retryable extends RuntimeException {
        public Retryable(String message) { super(message); }
    }
}
