package io.dispatch.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum JobState {
    SCHEDULED, QUEUED, RUNNING, RETRY_WAIT, SUCCEEDED, FAILED, CANCELLED, DEAD_LETTERED;

    private static final Map<JobState, Set<JobState>> ALLOWED = Map.of(
            SCHEDULED, EnumSet.of(QUEUED, CANCELLED, FAILED),
            QUEUED, EnumSet.of(RUNNING, CANCELLED, FAILED),
            RUNNING, EnumSet.of(RETRY_WAIT, SUCCEEDED, FAILED, CANCELLED, DEAD_LETTERED),
            RETRY_WAIT, EnumSet.of(QUEUED, CANCELLED, FAILED),
            FAILED, EnumSet.of(SCHEDULED),
            DEAD_LETTERED, EnumSet.of(SCHEDULED));

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == DEAD_LETTERED;
    }

    public void requireTransition(JobState target) {
        if (!ALLOWED.getOrDefault(this, Set.of()).contains(target)) {
            throw new DomainError(409, "Cannot transition from " + this + " to " + target);
        }
    }
}
