package io.dispatch.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;

import static io.dispatch.domain.JobState.*;
import static org.assertj.core.api.Assertions.*;

class DomainTest {
    @ParameterizedTest
    @EnumSource(value = JobState.class, names = {"SCHEDULED", "QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED", "RETRY_WAIT", "DEAD_LETTERED"})
    void selfTransitionsAreRejected(JobState state) {
        assertThatThrownBy(() -> state.requireTransition(state)).isInstanceOf(DomainError.class);
    }

    @Test void validAndInvalidLifecycleEdges() {
        SCHEDULED.requireTransition(QUEUED);
        QUEUED.requireTransition(RUNNING);
        RUNNING.requireTransition(SUCCEEDED);
        RUNNING.requireTransition(RETRY_WAIT);
        RETRY_WAIT.requireTransition(QUEUED);
        FAILED.requireTransition(SCHEDULED);
        DEAD_LETTERED.requireTransition(SCHEDULED);
        assertThatThrownBy(() -> QUEUED.requireTransition(SUCCEEDED)).isInstanceOf(DomainError.class);
        assertThatThrownBy(() -> SUCCEEDED.requireTransition(SCHEDULED)).isInstanceOf(DomainError.class);
    }

    @Test void backoffUsesBoundedEqualJitterEvenAtLargeAttemptCounts() {
        var policy = new RetryPolicy(Duration.ofMillis(200), Duration.ofMillis(1000));
        var random = new Random(1729);
        for (int i = 0; i < 100; i++) {
            assertThat(policy.delay(1, random).toMillis()).isBetween(100L, 200L);
            assertThat(policy.delay(2, random).toMillis()).isBetween(200L, 400L);
            assertThat(policy.delay(Integer.MAX_VALUE, random).toMillis()).isBetween(500L, 1000L);
        }
        assertThatThrownBy(() -> policy.delay(0, random)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void topologicalSortHandlesFanOutAndFanIn() {
        assertThat(Dag.topologicalOrder(List.of(node("join", "left", "right"), node("left", "root"),
                node("right", "root"), node("root")))).containsExactly("root", "left", "right", "join");
    }

    @Test void rejectsMalformedDependencyStructures() {
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of())).hasMessageContaining("1–100 nodes");
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of(node("a", "b"), node("b", "a")))).hasMessageContaining("cycle");
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of(node("a", "a")))).hasMessageContaining("itself");
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of(node("a"), node("a")))).hasMessageContaining("Duplicate node");
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of(node("a", "b")))).hasMessageContaining("unknown");
        assertThatThrownBy(() -> Dag.topologicalOrder(List.of(node("a", "b", "b"), node("b")))).hasMessageContaining("Duplicate dependency");
    }

    @Test void policyDistinguishesSuccessfulFromTerminalParent() {
        assertThat(Dag.Policy.REQUIRE_SUCCESS.permits(List.of(SUCCEEDED, FAILED))).isFalse();
        assertThat(Dag.Policy.ALL_TERMINAL.permits(List.of(SUCCEEDED, CANCELLED))).isTrue();
        assertThat(Dag.Policy.ALL_TERMINAL.permits(List.of(RUNNING))).isFalse();
    }

    @Test void calculatesCronFromUtcAndRejectsBadExpressions() {
        assertThat(CronSchedule.next("0 */10 * * * *", Instant.parse("2026-03-08T06:55:00Z")))
                .isEqualTo(Instant.parse("2026-03-08T07:00:00Z"));
        assertThatThrownBy(() -> CronSchedule.next("99 * * * * *", Instant.EPOCH)).isInstanceOf(DomainError.class);
    }

    @Test void validatesJobLimitsAndNormalizesDefaults() {
        var json = new ObjectMapper().createObjectNode();
        assertThat(new JobSpec(" Sample ", "demo", json, null, null, null, null, null).normalized().priority()).isEqualTo(2);
        assertThatThrownBy(() -> new JobSpec("sample", "demo", json, 8, null, null, null, null).normalized()).hasMessageContaining("priority");
        assertThatThrownBy(() -> new JobSpec("sample", "demo", json, 2, Instant.now().plusSeconds(30), Instant.now().plusSeconds(10),
                null, null).normalized()).hasMessageContaining("Expiration");
    }

    private static Dag.Node node(String name, String... dependencies) {
        return new Dag.Node(name, null, List.of(dependencies));
    }
}
