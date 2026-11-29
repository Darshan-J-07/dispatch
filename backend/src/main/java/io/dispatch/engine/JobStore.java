package io.dispatch.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.DispatchSettings;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import io.dispatch.domain.JobState;
import io.dispatch.domain.RetryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static io.dispatch.domain.JobState.*;

@Repository
public class JobStore {
    private static final Logger LOG = LoggerFactory.getLogger(JobStore.class);
    private static final int BATCH = 64;
    private static final RowMapper<Job> JOB = (row, index) -> new Job(
            row.getObject("id", UUID.class), row.getString("owner"), row.getString("handler"),
            row.getString("payload"), JobState.valueOf(row.getString("state")),
            row.getLong("revision"), row.getLong("fence"), row.getObject("worker_id", UUID.class),
            row.getInt("attempt_count"), row.getInt("tries"), row.getInt("max_attempts"),
            row.getInt("timeout_ms"), date(row, "queued_at"), date(row, "started_at"),
            date(row, "lease_until"), date(row, "deadline"), date(row, "expires_at"),
            row.getObject("workflow_id", UUID.class));

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final DispatchSettings settings;
    private final RetryPolicy retries;

    public JobStore(JdbcTemplate db, ObjectMapper json, DispatchSettings settings,
                    @Value("${RETRY_BASE_MS:500}") long retryBase,
                    @Value("${RETRY_LIMIT_MS:60000}") long retryLimit) {
        this.db = db;
        this.json = json;
        this.settings = settings;
        this.retries = new RetryPolicy(Duration.ofMillis(retryBase), Duration.ofMillis(retryLimit));
    }

    record Job(UUID id, String owner, String handler, String payload, JobState state, long revision, long fence,
               UUID worker, int attempt, int tries, int maxAttempts, int timeoutMs, Instant queuedAt, Instant startedAt,
               Instant leaseUntil, Instant deadline, Instant expiresAt, UUID workflow) {}
    public record Lease(UUID id, UUID worker, long fence, int attempt, String handler, String payload,
                        Instant startedAt, Instant queuedAt, int timeoutMs, UUID workflow) {}
    public record Outcome(JsonNode result, String reason, boolean retryable) {
        public static Outcome success(JsonNode result) { return new Outcome(Objects.requireNonNull(result), null, false); }
        public static Outcome failure(String reason, boolean retryable) { return new Outcome(null, reason, retryable); }
    }
    public record Submission(UUID id, boolean replay) {}

    @Transactional
    public Submission submit(String owner, JobSpec spec, String key, String fingerprint) {
        UUID id = UUID.randomUUID();
        if (key != null) {
            int inserted = db.update("""
                    insert into idempotency_keys(owner, key, request_hash, job_id) values (?,?,?,?)
                    on conflict (owner, key) do nothing
                    """, owner, key, fingerprint, id);
            if (inserted == 0) {
                return db.queryForObject("""
                        select request_hash, job_id from idempotency_keys where owner=? and key=?
                        """, (row, index) -> {
                    if (!row.getString(1).equals(fingerprint)) throw new DomainError(409, "Idempotency key already used with a different request");
                    return new Submission(row.getObject(2, UUID.class), true);
                }, owner, key);
            }
        }
        insert(id, owner, spec, spec.runAt() == null ? now() : spec.runAt(), null, null, null);
        audit(owner, "JOB_SUBMITTED", id);
        return new Submission(id, false);
    }

    void insert(UUID id, String owner, JobSpec spec, Instant available, UUID workflow, UUID schedule, Instant occurrence) {
        if (spec.expiresAt() != null && !spec.expiresAt().isAfter(now())) throw new DomainError(400, "Expiration must be in the future");
        db.update("""
                insert into jobs(id, owner, name, handler, payload, priority, state, available_at,
                                 expires_at, timeout_ms, max_attempts, workflow_id, schedule_id, occurrence_at)
                values (?,?,?,?,?::jsonb,?,'SCHEDULED',?,?,?,?,?,?,?)
                """, id, owner, spec.name(), spec.handler(), spec.payload().toString(), spec.priority(),
                ts(available), ts(spec.expiresAt()), spec.timeoutMs(), spec.maxAttempts(), workflow, schedule, ts(occurrence));
        event(id, workflow, null, SCHEDULED, available == null ? "Waiting for prerequisites" : "Submitted");
    }

    @Transactional
    public int schedule() {
        // Serialize the global capacity calculation across replicas, then lock only selected job rows.
        if (!Boolean.TRUE.equals(db.queryForObject("select pg_try_advisory_xact_lock(14201827)", Boolean.class))) return 0;
        int capacity = db.queryForObject("""
                select least(?, coalesce(sum(available),0))::int from workers
                where status='ACTIVE' and heartbeat_at > now() - (? * interval '1 second')
                """, Integer.class, settings.queueLimit(), settings.leaseSeconds());
        int queued = db.queryForObject("select count(*)::int from jobs where state='QUEUED'", Integer.class);
        int slots = Math.min(BATCH, capacity - queued);
        if (slots <= 0) return 0;
        List<Job> jobs = db.query("""
                with heads as (
                    select candidate.id, candidate.available_at + ((4-level.priority) * interval '30 seconds') as rank
                    from generate_series(0,4) level(priority)
                    cross join lateral (
                        select id, available_at from jobs
                        where priority=level.priority and state in ('SCHEDULED','RETRY_WAIT')
                          and available_at <= now() and (expires_at is null or expires_at > now())
                        order by available_at,id limit ?
                    ) candidate
                )
                select j.* from heads h join jobs j on j.id=h.id
                where j.state in ('SCHEDULED','RETRY_WAIT') and j.available_at <= now()
                    and (j.expires_at is null or j.expires_at > now())
                order by h.rank,j.priority desc,j.id limit ? for update of j skip locked
                """, JOB, BATCH, slots);
        for (Job job : jobs) {
            job.state.requireTransition(QUEUED);
            db.update("update jobs set state='QUEUED', queued_at=now(), revision=revision+1 where id=?", job.id);
            db.update("insert into outbox(job_id, revision) values (?,?)", job.id, job.revision + 1);
            event(job.id, job.workflow, job.state, QUEUED, "Selected for delivery");
        }
        return jobs.size();
    }

    @Transactional
    public Lease claim(UUID id, long revision, UUID worker) {
        Job job = locked(id);
        if (job == null || job.state != QUEUED || job.revision != revision) return null;
        Instant timestamp = now();
        if (expired(job, timestamp)) {
            terminalize(job, FAILED, "Job expired");
            return null;
        }
        Instant deadline = timestamp.plusMillis(job.timeoutMs);
        Instant leaseUntil = timestamp.plusSeconds(settings.leaseSeconds());
        if (job.expiresAt != null && job.expiresAt.isBefore(deadline)) deadline = job.expiresAt;
        job.state.requireTransition(RUNNING);
        db.update("""
                update jobs set state='RUNNING', worker_id=?, lease_until=?, deadline=?,
                    started_at=?, fence=fence+1, attempt_count=attempt_count+1, tries=tries+1, failure=null
                where id=?
                """, worker, ts(leaseUntil), ts(deadline), ts(timestamp), id);
        db.update("""
                insert into job_attempts(job_id,number,fence,worker_id,state,started_at)
                values (?,?,?,?,'RUNNING',?)
                """, id, job.attempt + 1, job.fence + 1, worker, ts(timestamp));
        event(id, job.workflow, QUEUED, RUNNING, "Worker claimed attempt");
        return new Lease(id, worker, job.fence + 1, job.attempt + 1, job.handler, job.payload, timestamp, job.queuedAt,
                (int) Math.max(1, Duration.between(timestamp, deadline).toMillis()), job.workflow);
    }

    @Transactional
    public boolean renew(Lease lease) {
        // The lock must be acquired before consulting the current database clock.
        Job job = locked(lease.id);
        if (!current(job, lease, now())) return false;
        db.update("update jobs set lease_until=clock_timestamp()+(? * interval '1 second') where id=?",
                settings.leaseSeconds(), lease.id);
        return true;
    }

    @Transactional
    public boolean finish(Lease lease, Outcome outcome) {
        Job job = locked(lease.id);
        Instant timestamp = now();
        if (!current(job, lease, timestamp)) return false;
        if (outcome.result != null) {
            complete(job, SUCCEEDED, "SUCCEEDED", null, json.valueToTree(outcome.result).toString(), timestamp);
        } else {
            fail(job, outcome.reason, outcome.retryable, "FAILED", timestamp);
        }
        return true;
    }

    @Transactional
    public int recover() {
        List<Job> jobs = db.query("""
                select * from jobs where state='RUNNING'
                  and (lease_until <= now() or deadline <= now())
                order by least(lease_until,deadline),id limit ? for update skip locked
                """, JOB, BATCH);
        Instant timestamp = now();
        for (Job job : jobs) {
            if (!job.deadline.isAfter(timestamp)) {
                fail(job, "Execution timed out", true, "TIMED_OUT", timestamp);
            } else {
                fail(job, "Worker lease expired", true, "LEASE_LOST", timestamp);
            }
        }
        List<Job> expired = db.query("""
                select * from jobs where state in ('SCHEDULED','QUEUED','RETRY_WAIT') and expires_at <= now()
                order by expires_at,id limit ? for update skip locked
                """, JOB, BATCH);
        for (Job job : expired) terminalize(job, FAILED, "Job expired");
        return jobs.size() + expired.size();
    }

    @Transactional
    public int redeliver() {
        // An acknowledged outbox write may outlive Redis data. Postgres redrives the same revision.
        return db.update("""
                with stale as (
                    select o.id from jobs j join outbox o on o.job_id=j.id and o.revision=j.revision
                    where j.state='QUEUED' and o.published_at <= now() - (? * interval '1 second')
                    order by o.published_at,o.id limit ? for update of o skip locked
                )
                update outbox o set published_at=null from stale where o.id=stale.id
                """, settings.redeliverySeconds(), BATCH);
    }

    @Transactional
    public void cancel(UUID id, String actor, boolean admin) {
        Job job = accessible(id, actor, admin);
        terminalize(job, CANCELLED, "Cancelled");
        audit(actor, "JOB_CANCELLED", id);
    }

    @Transactional
    public void retry(UUID id, String actor, boolean admin, boolean deadLetterOnly) {
        UUID schedule = db.query("select schedule_id from jobs where id=? and (? or owner=?)",
                (row, index) -> row.getObject(1, UUID.class), id, admin, actor).stream()
                .filter(Objects::nonNull).findFirst().orElse(null);
        if (schedule != null) {
            // Keep the same schedule-before-job lock order as occurrence creation.
            db.queryForObject("select id from recurring_schedules where id=? for update", UUID.class, schedule);
        }
        Job job = accessible(id, actor, admin);
        if (job.workflow != null) throw new DomainError(409, "Workflow jobs cannot be retried independently");
        if (deadLetterOnly && job.state != DEAD_LETTERED) throw new DomainError(409, "Job is not dead-lettered");
        if (expired(job, now())) throw new DomainError(409, "Expired jobs cannot be retried");
        job.state.requireTransition(SCHEDULED);
        if (schedule != null && activeOccurrence(schedule)) {
            throw new DomainError(409, "Another occurrence of this schedule is active");
        }
        db.update("""
                update jobs set state='SCHEDULED', available_at=now(), tries=0,
                    queued_at=null,started_at=null,finished_at=null,failure=null,result=null where id=?
                """, id);
        event(id, null, job.state, SCHEDULED, "Manual retry");
        audit(actor, "JOB_RETRIED", id);
    }

    boolean activeOccurrence(UUID schedule) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from jobs where schedule_id=?
                    and state in ('SCHEDULED','QUEUED','RUNNING','RETRY_WAIT'))
                """, Boolean.class, schedule));
    }

    void cancelWorkflowJobs(UUID workflow, String reason) {
        List<Job> jobs = db.query("""
                select j.* from workflow_nodes n join jobs j on j.id=n.job_id
                where n.workflow_id=? and j.state in ('SCHEDULED','QUEUED','RUNNING','RETRY_WAIT')
                order by j.id for update of j
                """, JOB, workflow);
        for (Job job : jobs) terminalize(job, CANCELLED, reason);
    }

    void skipBlocked(UUID id) {
        Job job = locked(id);
        if (job != null && job.state == SCHEDULED) terminalize(job, CANCELLED, "Prerequisite did not succeed");
    }

    private Job accessible(UUID id, String actor, boolean admin) {
        Job job = locked(id);
        if (job == null || (!admin && !job.owner.equals(actor))) throw new DomainError(404, "Job not found");
        return job;
    }

    private Job locked(UUID id) {
        return db.query("select * from jobs where id=? for update", JOB, id).stream().findFirst().orElse(null);
    }

    private boolean current(Job job, Lease lease, Instant timestamp) {
        return job != null && job.state == RUNNING && job.fence == lease.fence && job.worker.equals(lease.worker)
                && job.leaseUntil.isAfter(timestamp) && job.deadline.isAfter(timestamp);
    }

    private boolean expired(Job job, Instant timestamp) {
        return job.expiresAt != null && !job.expiresAt.isAfter(timestamp);
    }

    private void terminalize(Job job, JobState target, String reason) {
        complete(job, target, target.name(), reason, null, now());
    }

    private void fail(Job job, String reason, boolean retryable, String attemptState, Instant timestamp) {
        JobState target = FAILED;
        if (retryable && !expired(job, timestamp)) {
            target = job.tries >= job.maxAttempts ? DEAD_LETTERED : RETRY_WAIT;
        }
        complete(job, target, attemptState, reason, null, timestamp);
    }

    private void complete(Job job, JobState target, String attemptState, String reason, String result, Instant timestamp) {
        job.state.requireTransition(target);
        Instant next = target == RETRY_WAIT ? timestamp.plus(retries.delay(job.tries, ThreadLocalRandom.current())) : null;
        db.update("""
                update jobs set state=?, available_at=coalesce(?,available_at),worker_id=null,lease_until=null,
                    deadline=null,finished_at=?,failure=?,result=?::jsonb where id=?
                """, target.name(), ts(next), target.terminal() ? ts(timestamp) : null, reason, result, job.id);
        if (job.state == RUNNING) {
            db.update("""
                    update job_attempts set state=?,finished_at=?,failure=? where job_id=? and number=?
                    """, attemptState, ts(timestamp), reason, job.id, job.attempt);
            LOG.atInfo().addKeyValue("jobId", job.id).addKeyValue("attempt", job.attempt)
                    .addKeyValue("workerId", job.worker).addKeyValue("workflowId", job.workflow)
                    .addKeyValue("state", attemptState).log("Attempt finalized");
        }
        event(job.id, job.workflow, job.state, target, reason);
    }

    void audit(String actor, String action, UUID id) {
        db.update("insert into audit_events(actor,action,resource_id,correlation_id) values (?,?,?,?)",
                actor, action, id, org.slf4j.MDC.get("correlationId"));
    }

    private void event(UUID id, UUID workflow, JobState previous, JobState state, String detail) {
        db.update("insert into job_events(job_id,previous_state,state,detail) values (?,?,?,?)",
                id, previous == null ? null : previous.name(), state.name(), detail);
        LOG.atInfo().addKeyValue("jobId", id).addKeyValue("workflowId", workflow)
                .addKeyValue("state", state).log("Job state transitioned");
    }

    Instant now() {
        return db.queryForObject("select clock_timestamp()", (row, index) -> date(row, 1));
    }

    static Timestamp ts(Instant value) { return value == null ? null : Timestamp.from(value); }
    static Instant date(ResultSet row, String name) throws SQLException {
        OffsetDateTime value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
    private static Instant date(ResultSet row, int index) throws SQLException {
        return row.getObject(index, OffsetDateTime.class).toInstant();
    }
}
