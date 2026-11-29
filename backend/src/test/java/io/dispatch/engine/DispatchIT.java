package io.dispatch.engine;

import tools.jackson.databind.ObjectMapper;
import io.dispatch.domain.Dag;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"management.server.port=-1", "dispatch.admin-password=fixture-admin-only",
        "dispatch.viewer-password=fixture-viewer-only", "dispatch.developer-password=fixture-developer-only",
        "RETRY_BASE_MS=25", "RETRY_LIMIT_MS=100", "dispatch.redelivery-seconds=2", "dispatch.origin=http://127.0.0.1:4711"})
@ActiveProfiles("api")
@AutoConfigureMockMvc
class DispatchIT {
    private static PostgreSQLContainer postgres;
    private static GenericContainer<?> redisContainer;
    private static String nativeSchema;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) throws Exception {
        String external = System.getenv("DISPATCH_IT_JDBC");
        if (external == null || external.isBlank()) {
            postgres = new PostgreSQLContainer("postgres:17.12-alpine");
            redisContainer = new GenericContainer<>(DockerImageName.parse("redis:8.2.10-alpine")).withExposedPorts(6379);
            org.testcontainers.lifecycle.Startables.deepStart(postgres, redisContainer).join();
            properties.add("spring.datasource.url", postgres::getJdbcUrl);
            properties.add("spring.datasource.username", postgres::getUsername);
            properties.add("spring.datasource.password", postgres::getPassword);
            properties.add("spring.data.redis.host", redisContainer::getHost);
            properties.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
        } else {
            nativeSchema = "it_" + UUID.randomUUID().toString().replace("-", "");
            try (var connection = DriverManager.getConnection(external, nativeUser(), nativePassword());
                 var statement = connection.createStatement()) {
                statement.execute("create schema " + nativeSchema);
            }
            String url = external + (external.contains("?") ? "&" : "?") + "currentSchema=" + nativeSchema;
            properties.add("spring.datasource.url", () -> url);
            properties.add("spring.datasource.username", DispatchIT::nativeUser);
            properties.add("spring.datasource.password", DispatchIT::nativePassword);
            properties.add("spring.data.redis.host", () -> System.getenv().getOrDefault("DISPATCH_IT_REDIS_HOST", "127.0.0.1"));
            properties.add("spring.data.redis.port", () -> Integer.parseInt(System.getenv().getOrDefault("DISPATCH_IT_REDIS_PORT", "16379")));
            properties.add("spring.data.redis.database", () -> 11);
            properties.add("spring.data.redis.password", () -> System.getenv().getOrDefault("DISPATCH_IT_REDIS_PASSWORD", ""));
        }
    }

    private static String nativeUser() { return System.getenv().getOrDefault("DISPATCH_IT_DB_USER", "dispatch"); }
    private static String nativePassword() { return System.getenv().getOrDefault("DISPATCH_IT_DB_PASSWORD", ""); }

    @AfterAll static void shutdown() throws Exception {
        if (redisContainer != null) redisContainer.stop();
        if (postgres != null) postgres.stop();
        if (nativeSchema != null) {
            try (var connection = DriverManager.getConnection(System.getenv("DISPATCH_IT_JDBC"), nativeUser(), nativePassword());
                 var statement = connection.createStatement()) {
                statement.execute("drop schema " + nativeSchema + " cascade");
            }
        }
    }

    @Autowired JobStore jobs;
    @Autowired WorkerStore workers;
    @Autowired RedisDelivery delivery;
    @Autowired OutboxPublisher outbox;
    @Autowired WorkflowStore workflows;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transaction;
    @Autowired ObjectMapper json;
    @Autowired StringRedisTemplate redis;
    @Autowired MockMvc mvc;
    private UUID worker;

    @BeforeEach void reset() {
        db.execute("truncate table jobs, workers, workflows, recurring_schedules, audit_events restart identity cascade");
        redis.delete(List.of("dispatch:jobs:v1", "dispatch:rate:login:127.0.0.1", "dispatch:rate:write:127.0.0.1", "dispatch:rate:write:admin", "dispatch:rate:write:viewer", "dispatch:rate:write:developer"));
        worker = UUID.randomUUID();
        workers.heartbeat(worker, "fixture", 16, 16, "ACTIVE");
        delivery.ensureGroup();
    }

    @Test void replaysAnIdempotencyHashWrittenBeforeTheSpringUpgrade() throws Exception {
        var legacy = new JobSpec("Release compatibility fixture", "demo",
                json.readTree("{\"delayMs\":500,\"labels\":[\"example\",null]}"), 2,
                Instant.parse("2030-01-01T12:30:00.123Z"), null, 30000, 2);
        String key = "release-compatibility-fixture-v1";
        String legacyHash = "20410f5b4e5b055247feb1d75def12d8a68784125e076ad06135535431e6e2f6";
        UUID original = jobs.submit("admin", legacy, key, legacyHash).id();
        var admin = authenticate("admin", "fixture-admin-only");

        mvc.perform(post("/api/v1/jobs").session(admin).with(csrf())
                        .header("Idempotency-Key", key).contentType("application/json").content("""
                            {"name":"Release compatibility fixture","handler":"demo","priority":2,
                             "runAt":"2030-01-01T12:30:00.123Z","maxAttempts":2,
                             "payload":{"labels":["example",null],"delayMs":500}}
                            """))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.job.id").value(original.toString()))
                .andExpect(jsonPath("$.job.runAt").value("2030-01-01T12:30:00.123Z"));
    }

    @Test void authenticatedOpenApiListsJobOperations() throws Exception {
        var admin = authenticate("admin", "fixture-admin-only");
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs").session(admin).accept("application/json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/jobs'].get").exists())
                .andExpect(jsonPath("$.paths['/api/v1/jobs'].post").exists());
    }

    @Test void concurrentIdempotentSubmissionsUseOneDurableId() throws Exception {
        var outcomes = parallel(8, () -> jobs.submit("admin", spec("same", 2, 2), "submission", "a".repeat(64)));
        assertThat(outcomes.stream().map(JobStore.Submission::id).distinct()).hasSize(1);
        assertThat(outcomes.stream().filter(submission -> !submission.replay())).hasSize(1);
        assertThatThrownBy(() -> jobs.submit("admin", spec("changed", 2, 2), "submission", "b".repeat(64)))
                .isInstanceOf(DomainError.class);
    }

    @Test void concurrentSchedulersRespectSharedCapacityAndAging() throws Exception {
        workers.heartbeat(worker, "fixture", 16, 2, "ACTIVE");
        UUID old = submit("old low", 0);
        db.update("update jobs set available_at=now()-interval '4 minutes' where id=?", old);
        UUID high = submit("new high", 4);
        UUID low = submit("new low", 0);
        assertThat(parallel(6, jobs::schedule).stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
        assertThat(state(old)).isEqualTo("QUEUED");
        assertThat(state(high)).isEqualTo("QUEUED");
        assertThat(state(low)).isEqualTo("SCHEDULED");
        assertThat(db.queryForObject("select count(*) from outbox", Integer.class)).isEqualTo(2);
    }

    @Test void outboxSurvivesCommitAndPublicationBeforeRollback() {
        UUID job = submit("durable", 2);
        assertThat(jobs.schedule()).isEqualTo(1);
        assertThat(delivery.read(worker, 2)).isEmpty();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            assertThat(outbox.publish()).isEqualTo(1);
            throw new IllegalStateException("simulated interruption after XADD");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(outbox.publish()).isEqualTo(1);
        var duplicates = delivery.read(worker, 2);
        assertThat(duplicates).hasSize(2).allMatch(item -> item.job().equals(job));
        var lease = jobs.claim(job, duplicates.getFirst().revision(), worker);
        assertThat(lease).isNotNull();
        assertThat(jobs.finish(lease, success())).isTrue();
        // Simulate result commit followed by no XACK and another transport delivery.
        assertThat(jobs.claim(job, duplicates.getLast().revision(), worker)).isNull();
        assertThat(jobs.claim(job, duplicates.getFirst().revision(), worker)).isNull();
        for (var message : duplicates) delivery.ack(message.streamId());
        assertThat(state(job)).isEqualTo("SUCCEEDED");
        assertThat(db.queryForObject("select count(*) from job_attempts", Integer.class)).isEqualTo(1);
    }

    @Test void oneOfTwoWorkersClaimsAndLeaseRecoveryFencesOldResult() throws Exception {
        UUID job = submit("fence", 2);
        jobs.schedule();
        var contenders = new ArrayList<UUID>();
        contenders.add(worker);
        UUID worker2 = UUID.randomUUID();
        contenders.add(worker2);
        workers.heartbeat(worker2, "fixture-2", 2, 2, "ACTIVE");
        var start = new CountDownLatch(1);
        JobStore.Lease stale;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = contenders.stream().map(w -> executor.submit(() -> {
                start.await();
                return jobs.claim(job, 1, w);
            })).toList();
            start.countDown();
            var first = results.getFirst().get();
            var second = results.getLast().get();
            assertThat((first == null) ^ (second == null)).isTrue();
            stale = first == null ? second : first;
        }
        db.update("update jobs set lease_until=now()-interval '1 second' where id=?", job);
        assertThat(jobs.recover()).isEqualTo(1);
        assertThat(state(job)).isEqualTo("RETRY_WAIT");
        makeDue(job);
        jobs.schedule();
        var fresh = jobs.claim(job, 2, worker2);
        assertThat(fresh.fence()).isGreaterThan(stale.fence());
        assertThat(jobs.finish(stale, success())).isFalse();
        assertThat(jobs.finish(fresh, success())).isTrue();
        assertThat(state(job)).isEqualTo("SUCCEEDED");
    }

    @Test void redisLossRedrivesQueuedJobAndCancellationFencesItsWorker() {
        UUID job = submit("lost delivery", 2);
        jobs.schedule();
        outbox.publish();
        redis.delete("dispatch:jobs:v1");
        db.update("update outbox set published_at=now()-interval '5 seconds' where job_id=?", job);
        assertThat(jobs.redeliver()).isEqualTo(1);
        assertThat(outbox.publish()).isEqualTo(1);
        delivery.ensureGroup();
        var message = delivery.read(worker, 1).getFirst();
        var lease = jobs.claim(message.job(), message.revision(), worker);
        jobs.cancel(job, "admin", true);
        assertThat(jobs.finish(lease, success())).isFalse();
        assertThat(jobs.renew(lease)).isFalse();
        assertThat(state(job)).isEqualTo("CANCELLED");
    }

    @Test void timeoutDeadLettersAndManualRequeueKeepsMonotonicAttemptHistory() {
        UUID job = jobs.submit("admin", spec("timeout", 2, 1), null, null).id();
        jobs.schedule();
        var lease = jobs.claim(job, 1, worker);
        db.update("update jobs set deadline=now()-interval '1 second' where id=?", job);
        assertThat(jobs.recover()).isEqualTo(1);
        assertThat(state(job)).isEqualTo("DEAD_LETTERED");
        assertThat(db.queryForObject("select state from job_attempts where job_id=?", String.class, job)).isEqualTo("TIMED_OUT");
        assertThat(jobs.finish(lease, success())).isFalse();
        jobs.retry(job, "admin", true, true);
        jobs.schedule();
        var next = jobs.claim(job, 2, worker);
        assertThat(next.attempt()).isEqualTo(2);
        assertThat(jobs.finish(next, success())).isTrue();
    }

    @Test void concurrentDependencyCompletionReleasesOneJoinAndRecordsWorkflowOutcome() throws Exception {
        UUID flow = workflows.create("admin", new Dag.Spec("fan in", Dag.Policy.REQUIRE_SUCCESS, List.of(
                new Dag.Node("left", spec("left", 2, 1), List.of()),
                new Dag.Node("right", spec("right", 2, 1), List.of()),
                new Dag.Node("join", spec("join", 2, 1), List.of("left", "right")))));
        assertThat(jobs.schedule()).isEqualTo(2);
        var left = jobs.claim(node(flow, "left"), 1, worker);
        var right = jobs.claim(node(flow, "right"), 1, worker);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return jobs.finish(left, success()); });
            var b = pool.submit(() -> { start.await(); return jobs.finish(right, success()); });
            start.countDown();
            assertThat(a.get()).isTrue();
            assertThat(b.get()).isTrue();
        }
        parallel(4, () -> { workflows.advance(); return true; });
        assertThat(jobs.schedule()).isEqualTo(1);
        UUID join = node(flow, "join");
        assertThat(jobs.finish(jobs.claim(join, 1, worker), success())).isTrue();
        workflows.advance();
        assertThat(db.queryForObject("select state from workflows where id=?", String.class, flow)).isEqualTo("SUCCEEDED");
        assertThat(db.queryForObject("select count(*) from outbox where job_id=?", Integer.class, join)).isEqualTo(1);
    }

    @Test void failingParentSkipsOrReleasesDependentsAccordingToPolicy() {
        for (Dag.Policy policy : Dag.Policy.values()) {
            UUID flow = workflows.create("admin", new Dag.Spec("failure " + policy, policy, List.of(
                    new Dag.Node("parent", spec("parent", 2, 1), List.of()),
                    new Dag.Node("child", spec("child", 2, 1), List.of("parent")))));
            jobs.schedule();
            jobs.finish(jobs.claim(node(flow, "parent"), 1, worker), JobStore.Outcome.failure("permanent", false));
            workflows.advance();
            UUID child = node(flow, "child");
            if (policy == Dag.Policy.REQUIRE_SUCCESS) {
                assertThat(state(child)).isEqualTo("CANCELLED");
            } else {
                jobs.schedule();
                assertThat(state(child)).isEqualTo("QUEUED");
                jobs.finish(jobs.claim(child, 1, worker), success());
                workflows.advance();
            }
            assertThat(db.queryForObject("select state from workflows where id=?", String.class, flow)).isEqualTo("FAILED");
        }
    }

    @Test void concurrentCronClaimsCreateOneOccurrenceAndPausedSchedulesDoNotRun() throws Exception {
        UUID schedule = workflows.createSchedule("admin", new WorkflowStore.ScheduleSpec("minutes", "0 * * * * *", spec("recurring", 2, 1)));
        db.update("update recurring_schedules set next_at=now()-interval '1 minute' where id=?", schedule);
        parallel(5, () -> { workflows.occurrences(); return true; });
        assertThat(db.queryForObject("select count(*) from jobs where schedule_id=?", Integer.class, schedule)).isEqualTo(1);
        workflows.patchSchedule(schedule, "admin", true, new WorkflowStore.SchedulePatch(false, null));
        workflows.occurrences();
        assertThat(db.queryForObject("select count(*) from jobs where schedule_id=?", Integer.class, schedule)).isEqualTo(1);
    }

    @Test void authenticationCsrfRolesAndOwnershipAreEnforced() throws Exception {
        UUID privateJob = submit("private", 2);
        mvc.perform(get("/api/v1/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").param("username", "admin").param("password", "fixture-admin-only"))
                .andExpect(status().isForbidden());
        MockHttpSession viewer = authenticate("viewer", "fixture-viewer-only");
        mvc.perform(get("/api/v1/jobs").session(viewer)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/v1/jobs/" + privateJob).session(viewer)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/metrics/summary").session(viewer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.history.length()").value(30));
        mvc.perform(post("/api/v1/jobs/" + privateJob + "/cancel").with(csrf()).session(viewer)).andExpect(status().isForbidden());
        MockHttpSession developer = authenticate("developer", "fixture-developer-only");
        UUID privateFlow = workflows.create("admin", new Dag.Spec("private flow", Dag.Policy.REQUIRE_SUCCESS,
                List.of(new Dag.Node("root", spec("private node", 2, 1), List.of()))));
        for (String suffix : List.of("/events", "/attempts")) {
            mvc.perform(get("/api/v1/jobs/" + privateJob + suffix).session(developer)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/v1/workflows/" + privateFlow).session(developer)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/workflows/" + privateFlow + "/cancel").with(csrf()).session(developer)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/jobs/" + privateJob + "/cancel").with(csrf()).session(developer)).andExpect(status().isNotFound());
        MockHttpSession admin = authenticate("admin", "fixture-admin-only");
        mvc.perform(get("/api/v1/jobs/" + privateJob).session(admin)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/jobs/" + privateJob + "/cancel").with(csrf()).session(admin)).andExpect(status().isNoContent());
    }


    @Test void wireCsrfDoesNotCreateAnonymousSessionsAndLoginRotatesSessionId() throws Exception {
        var bootstrap = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        assertThat(bootstrap.getRequest().getSession(false)).isNull();
        var cookie = bootstrap.getResponse().getCookie("__Host-dispatch-csrf");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        var anonymousToken = json.readTree(bootstrap.getResponse().getContentAsString());
        var previous = new MockHttpSession();
        String previousId = previous.getId();
        var login = mvc.perform(post("/api/v1/auth/login").session(previous).cookie(cookie)
                .with(request -> {
                    request.setRequestedSessionId(previousId);
                    request.setRequestedSessionIdFromCookie(true);
                    return request;
                })
                .header("X-CSRF-TOKEN", anonymousToken.get("token").asText())
                .param("username", "admin").param("password", "fixture-admin-only"))
                .andExpect(status().isNoContent()).andReturn();
        var authenticated = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(authenticated.getId()).isNotEqualTo(previousId);
        var authenticatedCsrf = mvc.perform(get("/api/v1/auth/csrf").session(authenticated))
                .andExpect(status().isOk()).andReturn();
        assertThat(authenticatedCsrf.getResponse().getCookie("__Host-dispatch-csrf")).isNull();
        String token = json.readTree(authenticatedCsrf.getResponse().getContentAsString()).get("token").asText();
        mvc.perform(post("/api/v1/auth/logout").session(authenticated).cookie(cookie)
                .header("X-CSRF-TOKEN", anonymousToken.get("token").asText())).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/logout").session(authenticated).header("X-CSRF-TOKEN", token))
                .andExpect(status().isNoContent());
        assertThat(authenticated.isInvalid()).isTrue();
    }

    @Test void requestGuardRejectsOversizedWritesAndUntrustedCorsOrigins() throws Exception {
        var admin = authenticate("admin", "fixture-admin-only");
        mvc.perform(post("/api/v1/jobs").servletPath("/api/v1/jobs").session(admin).with(csrf())
                .contentType("application/json").header("Content-Length", "262145")
                .content(" ".repeat(262145))).andExpect(status().isPayloadTooLarge());
        redis.opsForValue().set("dispatch:rate:write:admin", "1200", Duration.ofMinutes(1));
        mvc.perform(post("/api/v1/jobs").servletPath("/api/v1/jobs").session(admin).with(csrf())
                .contentType("application/json").content("{}")).andExpect(status().isTooManyRequests());
        mvc.perform(options("/api/v1/jobs").header("Origin", "http://127.0.0.1:4711")
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "X-CSRF-TOKEN"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:4711"));
        mvc.perform(options("/api/v1/jobs").header("Origin", "http://127.0.0.1:4712")
                .header("Access-Control-Request-Method", "POST")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/events").accept("text/event-stream")).andExpect(status().isUnauthorized());
    }

    @Test void anAuthenticatedSessionCannotTakeOverAllLiveStreamSlots() throws Exception {
        var viewer = authenticate("viewer", "fixture-viewer-only");
        try {
            for (int i = 0; i < 4; i++) {
                mvc.perform(get("/api/v1/events").accept("text/event-stream").session(viewer))
                        .andExpect(status().isOk()).andExpect(request().asyncStarted());
            }
            mvc.perform(get("/api/v1/events").accept("text/event-stream").session(viewer)).andExpect(status().isTooManyRequests());
        } finally {
            viewer.invalidate();
        }
    }

    @Test void malformedAndStaleStreamRecordsDoNotAdvanceAValidRevision() {
        UUID job = submit("transport", 2);
        jobs.schedule();
        redis.opsForStream().add("dispatch:jobs:v1", Map.of("job", job.toString(), "revision", "0"));
        redis.opsForStream().add("dispatch:jobs:v1", Map.of("job", "invalid"));
        delivery.publish(job, 2);
        assertThat(outbox.publish()).isEqualTo(1);
        var records = delivery.read(worker, 8);
        assertThat(records.stream().filter(record -> record.job() == null)).hasSize(2);
        assertThat(jobs.claim(job, 2, worker)).isNull();
        assertThat(state(job)).isEqualTo("QUEUED");
        var current = records.stream().filter(record -> record.revision() == 1).findFirst().orElseThrow();
        assertThat(jobs.finish(jobs.claim(job, current.revision(), worker), success())).isTrue();
        delivery.ack(current.streamId());
        assertThat(db.queryForObject("select count(*) from job_attempts where job_id=?", Integer.class, job)).isEqualTo(1);
    }

    @Test void pruningIdleRedisConsumersPreservesPendingDeliveries() {
        UUID empty = UUID.randomUUID();
        UUID pending = UUID.randomUUID();
        var createConsumer = new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                "return redis.call('XGROUP','CREATECONSUMER',KEYS[1],ARGV[1],ARGV[2])", Long.class);
        assertThat(redis.execute(createConsumer, List.of("dispatch:jobs:v1"), "dispatch-workers", empty.toString())).isEqualTo(1L);
        UUID job = submit("pending", 2);
        jobs.schedule();
        outbox.publish();
        var message = delivery.read(pending, 1).getFirst();
        assertThat(delivery.pruneConsumers(Duration.ZERO)).isEqualTo(1);
        assertThat(redis.opsForStream().pending("dispatch:jobs:v1", "dispatch-workers").getTotalPendingMessages()).isEqualTo(1);
        delivery.ack(message.streamId());
        assertThat(delivery.pruneConsumers(Duration.ZERO)).isEqualTo(1);
    }

    @Test void renewalPreservesDeadlineAndLateHeartbeatsCannotReviveStoppedWorker() {
        UUID job = submit("renew", 2);
        jobs.schedule();
        var lease = jobs.claim(job, 1, worker);
        db.update("update jobs set lease_until=now()+interval '2 seconds' where id=?", job);
        assertThat(jobs.renew(lease)).isTrue();
        assertThat(db.queryForObject("select lease_until > now()+interval '10 seconds' from jobs where id=?", Boolean.class, job)).isTrue();
        db.update("update jobs set deadline=now()-interval '1 second' where id=?", job);
        assertThat(jobs.renew(lease)).isFalse();
        workers.heartbeat(worker, "fixture", 16, 0, "DRAINING");
        workers.heartbeat(worker, "fixture", 16, 16, "ACTIVE");
        assertThat(db.queryForObject("select status from workers where id=?", String.class, worker)).isEqualTo("DRAINING");
        workers.heartbeat(worker, "fixture", 16, 0, "OFFLINE");
        workers.heartbeat(worker, "fixture", 16, 0, "DRAINING");
        assertThat(db.queryForObject("select status from workers where id=?", String.class, worker)).isEqualTo("OFFLINE");
    }

    @Test void missedOccurrencesCoalesceAndManualRetryCannotOverlapActiveOccurrence() {
        UUID schedule = workflows.createSchedule("admin", new WorkflowStore.ScheduleSpec("minutes", "0 * * * * *", spec("recurring", 2, 1)));
        db.update("update recurring_schedules set next_at=now()-interval '5 minutes' where id=?", schedule);
        workflows.occurrences();
        assertThat(db.queryForObject("select next_at > now() from recurring_schedules where id=?", Boolean.class, schedule)).isTrue();
        UUID first = db.queryForObject("select id from jobs where schedule_id=?", UUID.class, schedule);
        jobs.schedule();
        assertThat(jobs.finish(jobs.claim(first, 1, worker), JobStore.Outcome.failure("fixture", true))).isTrue();
        assertThat(state(first)).isEqualTo("DEAD_LETTERED");
        db.update("update recurring_schedules set next_at=now()-interval '1 minute' where id=?", schedule);
        workflows.occurrences();
        UUID second = db.queryForObject("select id from jobs where schedule_id=? and state='SCHEDULED'", UUID.class, schedule);
        db.update("update recurring_schedules set next_at=now()-interval '30 seconds' where id=?", schedule);
        workflows.occurrences();
        assertThat(db.queryForObject("select count(*) from jobs where schedule_id=?", Integer.class, schedule)).isEqualTo(2);
        assertThatThrownBy(() -> jobs.retry(first, "admin", true, true)).hasMessageContaining("Another occurrence");
        assertThat(state(first)).isEqualTo("DEAD_LETTERED");
        jobs.cancel(second, "admin", true);
        jobs.retry(first, "admin", true, true);
        assertThat(state(first)).isEqualTo("SCHEDULED");
    }

    @Test void cancellingWorkflowFencesRunningParentAndKeepsChildrenTerminal() throws Exception {
        UUID workflow = workflows.create("admin", new Dag.Spec("cancel", Dag.Policy.ALL_TERMINAL, List.of(
                new Dag.Node("parent", spec("parent", 2, 2), List.of()),
                new Dag.Node("child", spec("child", 2, 1), List.of("parent")))));
        UUID parent = node(workflow, "parent");
        UUID child = node(workflow, "child");
        assertThat(jobs.schedule()).isEqualTo(1);
        var lease = jobs.claim(parent, 1, worker);
        workflows.cancel(workflow, "admin", true);
        assertThat(jobs.finish(lease, success())).isFalse();
        workflows.advance();
        assertThat(jobs.schedule()).isZero();
        assertThat(state(parent)).isEqualTo("CANCELLED");
        assertThat(state(child)).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> jobs.retry(child, "admin", true, false)).hasMessageContaining("Workflow jobs");
        assertThat(db.queryForObject("select state from workflows where id=?", String.class, workflow)).isEqualTo("CANCELLED");
    }

    private MockHttpSession authenticate(String user, String password) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf()).param("username", user)
                .param("password", password)).andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }

    private JobSpec spec(String name, int priority, int attempts) {
        return new JobSpec(name, "demo", json.createObjectNode(), priority, null, null, 30000, attempts);
    }
    private UUID submit(String name, int priority) { return jobs.submit("admin", spec(name, priority, 2), null, null).id(); }
    private String state(UUID job) { return db.queryForObject("select state from jobs where id=?", String.class, job); }
    private UUID node(UUID flow, String key) {
        return db.queryForObject("select job_id from workflow_nodes where workflow_id=? and node_key=?", UUID.class, flow, key);
    }
    private void makeDue(UUID job) { db.update("update jobs set available_at=now()-interval '1 second' where id=?", job); }
    private JobStore.Outcome success() { return JobStore.Outcome.success(json.createObjectNode().put("ok", true)); }

    private static <T> List<T> parallel(int count, Callable<T> task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(count)) {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<java.util.concurrent.Future<T>>();
            for (int i = 0; i < count; i++) futures.add(pool.submit(() -> { start.await(); return task.call(); }));
            start.countDown();
            var values = new ArrayList<T>();
            for (var future : futures) values.add(future.get());
            return values;
        }
    }
}
