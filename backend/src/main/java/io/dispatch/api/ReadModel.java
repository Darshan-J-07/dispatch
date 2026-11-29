package io.dispatch.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.DispatchSettings;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobState;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Repository
@Profile("api")
class ReadModel {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final int heartbeatWindow;

    ReadModel(JdbcTemplate db, ObjectMapper json, DispatchSettings settings) {
        this.db = db;
        this.json = json;
        this.heartbeatWindow = settings.leaseSeconds();
    }

    record Actor(String name, boolean admin) {}
    record Page<T>(List<T> items, int page, int size, boolean hasMore) {}
    record JobRow(UUID id, String name, String handler, String owner, JobState state, int priority, int attempts,
                  int maxAttempts, Instant createdAt, Instant runAt, Instant queuedAt, Instant startedAt,
                  Instant finishedAt, Instant expiresAt, UUID workflowId, UUID scheduleId) {}
    record JobDetail(JobRow job, JsonNode payload, JsonNode result, String failure, int timeoutMs) {}
    record Attempt(int number, long fence, UUID workerId, String state, Instant startedAt, Instant finishedAt, String failure) {}
    record Event(long id, JobState previousState, JobState state, Instant happenedAt, String detail) {}
    record Worker(UUID id, String host, int concurrency, int available, String status, Instant startedAt, Instant heartbeatAt) {}
    record Heartbeat(Instant minute, int available) {}
    record WorkerDetail(Worker worker, List<Heartbeat> heartbeats) {}
    record Workflow(UUID id, String name, String owner, String state, String policy, Instant createdAt, Instant finishedAt,
                    int completed, int total) {}
    record Node(String key, UUID jobId, String name, JobState state) {}
    record Edge(String node, String dependsOn) {}
    record WorkflowDetail(Workflow workflow, List<Node> nodes, List<Edge> edges) {}
    record Schedule(UUID id, String name, String cron, boolean enabled, Instant nextAt, Instant createdAt, JsonNode job) {}
    record Metrics(long total, Map<JobState, Long> states, long retries, long throughputLastMinute, long activeWorkers,
                   long capacity, long available, Double executionP95Ms, Double queueWaitAverageMs, List<Bucket> history) {}
    record Bucket(Instant minute, long succeeded, long failed, long retries) {}
    private record WorkerTotals(long active, long capacity, long available) {}
    private record Latencies(Double executionP95, Double queueWait) {}

    Page<JobRow> jobs(Actor actor, JobState state, String search, String sort, int page, int size) {
        var args = new ArrayList<Object>();
        String where = scope(actor, "owner", args);
        if (state != null) {
            where += " and state=?";
            args.add(state.name());
        }
        if (search != null && !search.isBlank()) {
            if (search.length() > 120) throw new DomainError(400, "Search term is too long");
            where += " and lower(name) like ? escape '!'";
            args.add(search.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        String order = switch (sort) {
            case "newest" -> "created_at desc,id desc";
            case "oldest" -> "created_at,id";
            case "priority" -> "priority desc,created_at,id";
            default -> throw new DomainError(400, "Sort must be newest, oldest, or priority");
        };
        return page("select * from jobs where " + where + " order by " + order,
                (row, i) -> job(row), args, page, size);
    }

    JobDetail job(Actor actor, UUID id) {
        var args = new ArrayList<Object>(List.of(id));
        return db.query("select * from jobs where id=? and " + scope(actor, "owner", args),
                (row, i) -> new JobDetail(job(row), parse(row.getString("payload")), parse(row.getString("result")),
                        row.getString("failure"), row.getInt("timeout_ms")), args.toArray())
                .stream().findFirst().orElseThrow(() -> missing("Job"));
    }

    Page<Attempt> attempts(Actor actor, UUID id, int page, int size) {
        ensureJob(actor, id);
        return page("select * from job_attempts where job_id=? order by number desc",
                (row, i) -> new Attempt(row.getInt("number"), row.getLong("fence"), uuid(row, "worker_id"),
                        row.getString("state"), date(row, "started_at"), date(row, "finished_at"),
                        row.getString("failure")), List.of(id), page, size);
    }

    Page<Event> events(Actor actor, UUID id, int page, int size) {
        ensureJob(actor, id);
        return page("select * from job_events where job_id=? order by id desc",
                (row, i) -> new Event(row.getLong("id"), state(row.getString("previous_state")),
                        state(row.getString("state")), date(row, "happened_at"), row.getString("detail")), List.of(id), page, size);
    }

    Page<Worker> workers(int page, int size) {
        return page("select * from workers order by heartbeat_at desc,id",
                (row, i) -> worker(row), List.of(), page, size);
    }

    WorkerDetail worker(UUID id) {
        Worker worker = db.query("select * from workers where id=?", (row, i) -> worker(row), id)
                .stream().findFirst().orElseThrow(() -> missing("Worker"));
        var history = db.query("select * from worker_heartbeats where worker_id=? order by minute desc limit 60",
                (row, i) -> new Heartbeat(date(row, "minute"), row.getInt("available")), id);
        return new WorkerDetail(worker, history);
    }

    Page<Workflow> workflows(Actor actor, int page, int size) {
        var args = new ArrayList<Object>();
        var workflows = page("select * from workflows where " + scope(actor, "owner", args) + " order by created_at desc,id desc",
                (row, i) -> workflow(row), args, page, size);
        if (workflows.items.isEmpty()) return workflows;
        // Load page-level counts with one grouped query.
        var ids = workflows.items.stream().map(Workflow::id).toList();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var counts = db.query("""
                select n.workflow_id,count(*) as size,
                    count(*) filter(where j.state in ('SUCCEEDED','FAILED','CANCELLED','DEAD_LETTERED')) as complete
                from workflow_nodes n join jobs j on j.id=n.job_id where n.workflow_id in (%s) group by n.workflow_id
                """.formatted(placeholders), (org.springframework.jdbc.core.ResultSetExtractor<Map<UUID, int[]>>) rows -> {
            Map<UUID, int[]> result = new java.util.HashMap<>();
            while (rows.next()) result.put(uuid(rows, "workflow_id"), new int[]{rows.getInt("complete"), rows.getInt("size")});
            return result;
        }, ids.toArray());
        return new Page<>(workflows.items.stream().map(w -> counts(w, counts.getOrDefault(w.id, new int[2]))).toList(),
                page, size, workflows.hasMore);
    }

    WorkflowDetail workflow(Actor actor, UUID id) {
        var args = new ArrayList<Object>(List.of(id));
        Workflow workflow = db.query("select * from workflows where id=? and " + scope(actor, "owner", args),
                (row, i) -> workflow(row), args.toArray()).stream().findFirst().orElseThrow(() -> missing("Workflow"));
        var nodes = db.query("""
                select n.node_key,n.job_id,j.name,j.state from workflow_nodes n join jobs j on j.id=n.job_id
                where n.workflow_id=? order by n.node_key
                """, (row, i) -> new Node(row.getString(1), uuid(row, "job_id"), row.getString(3), state(row.getString(4))), id);
        var edges = db.query("select node_key,depends_on from workflow_dependencies where workflow_id=? order by node_key,depends_on",
                (row, i) -> new Edge(row.getString(1), row.getString(2)), id);
        return new WorkflowDetail(counts(workflow, new int[]{(int) nodes.stream().filter(n -> n.state.terminal()).count(), nodes.size()}), nodes, edges);
    }

    Page<Schedule> schedules(Actor actor, int page, int size) {
        var args = new ArrayList<Object>();
        return page("select * from recurring_schedules where " + scope(actor, "owner", args) + " order by created_at desc,id desc",
                (row, i) -> new Schedule(uuid(row, "id"), row.getString("name"), row.getString("cron"), row.getBoolean("enabled"),
                        date(row, "next_at"), date(row, "created_at"), parse(row.getString("job_spec"))), args, page, size);
    }

    Metrics metrics(Actor actor) {
        var counts = new EnumMap<JobState, Long>(JobState.class);
        for (var state : JobState.values()) counts.put(state, 0L);
        var args = new ArrayList<Object>();
        String own = scope(actor, "owner", args);
        db.query("select state,count(*) from jobs where " + own + " group by state",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> counts.put(state(row.getString(1)), row.getLong(2)), args.toArray());
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long throughput = db.queryForObject("""
                select count(*) from jobs where finished_at >= now()-interval '1 minute'
                and state in ('SUCCEEDED','FAILED','DEAD_LETTERED') and %s
                """.formatted(own), Long.class, args.toArray());
        long retries = db.queryForObject("""
                select count(*) from job_events e join jobs j on j.id=e.job_id where e.state='RETRY_WAIT' and %s
                """.formatted(own), Long.class, args.toArray());
        var workers = db.queryForObject("""
                select count(*),coalesce(sum(concurrency),0),coalesce(sum(available),0) from workers
                where status='ACTIVE' and heartbeat_at>now()-(? * interval '1 second')
                """, (row, i) -> new WorkerTotals(row.getLong(1), row.getLong(2), row.getLong(3)), heartbeatWindow);
        var latencies = db.queryForObject("""
                select percentile_cont(0.95) within group(order by extract(epoch from (a.finished_at-a.started_at))*1000),
                    (select avg(extract(epoch from (started_at-queued_at))*1000)::double precision from jobs
                     where started_at >= now()-interval '24 hours' and %s)
                from job_attempts a join jobs j on j.id=a.job_id
                where a.finished_at >= now()-interval '24 hours' and %s
                """.formatted(own, own), (row, i) -> new Latencies(row.getObject(1, Double.class), row.getObject(2, Double.class)),
                actor.admin ? new Object[0] : new Object[]{actor.name, actor.name});
        var history = db.query("""
                with transitions as (
                    select date_trunc('minute',e.happened_at) as minute,
                        count(*) filter(where e.state='SUCCEEDED') as succeeded,
                        count(*) filter(where e.state in ('FAILED','DEAD_LETTERED')) as failed,
                        count(*) filter(where e.state='RETRY_WAIT') as retries
                    from job_events e join jobs j on j.id=e.job_id
                    where e.happened_at>=date_trunc('minute',now())-interval '29 minutes' and %s group by 1
                )
                select g.minute,coalesce(t.succeeded,0),coalesce(t.failed,0),coalesce(t.retries,0)
                from generate_series(date_trunc('minute',now())-interval '29 minutes',date_trunc('minute',now()),interval '1 minute') g(minute)
                left join transitions t on t.minute=g.minute order by g.minute
                """.formatted(own), (row, i) -> new Bucket(date(row, "minute"), row.getLong(2), row.getLong(3), row.getLong(4)), args.toArray());
        return new Metrics(total, counts, retries, throughput, workers.active, workers.capacity, workers.available,
                latencies.executionP95, latencies.queueWait, history);
    }

    private void ensureJob(Actor actor, UUID id) {
        var args = new ArrayList<Object>(List.of(id));
        if (!Boolean.TRUE.equals(db.queryForObject("select exists(select 1 from jobs where id=? and "
                + scope(actor, "owner", args) + ")", Boolean.class, args.toArray()))) throw missing("Job");
    }

    private <T> Page<T> page(String statement, RowMapper<T> mapper, List<?> supplied, int page, int size) {
        if (page < 0 || page > 5000 || size < 1 || size > 100) throw new DomainError(400, "Pagination parameters are out of range");
        var args = new ArrayList<Object>(supplied);
        args.add(size + 1);
        args.add((long) page * size);
        List<T> rows = db.query(statement + " limit ? offset ?", mapper, args.toArray());
        return new Page<>(rows.subList(0, Math.min(size, rows.size())), page, size, rows.size() > size);
    }

    private static String scope(Actor actor, String column, List<Object> args) {
        if (actor.admin) return "true";
        args.add(actor.name);
        return column + "=?";
    }

    private static JobRow job(ResultSet row) throws SQLException {
        return new JobRow(uuid(row, "id"), row.getString("name"), row.getString("handler"), row.getString("owner"),
                state(row.getString("state")), row.getInt("priority"), row.getInt("attempt_count"), row.getInt("max_attempts"),
                date(row, "created_at"), date(row, "available_at"), date(row, "queued_at"), date(row, "started_at"),
                date(row, "finished_at"), date(row, "expires_at"), uuid(row, "workflow_id"), uuid(row, "schedule_id"));
    }

    private Worker worker(ResultSet row) throws SQLException {
        Instant heartbeat = date(row, "heartbeat_at");
        String status = row.getString("status");
        if (heartbeat.isBefore(Instant.now().minusSeconds(heartbeatWindow))) status = "OFFLINE";
        return new Worker(uuid(row, "id"), row.getString("host"), row.getInt("concurrency"),
                status.equals("ACTIVE") ? row.getInt("available") : 0, status, date(row, "started_at"), heartbeat);
    }

    private static Workflow workflow(ResultSet row) throws SQLException {
        return new Workflow(uuid(row, "id"), row.getString("name"), row.getString("owner"), row.getString("state"),
                row.getString("policy"), date(row, "created_at"), date(row, "finished_at"), 0, 0);
    }

    private static Workflow counts(Workflow w, int[] counts) {
        return new Workflow(w.id, w.name, w.owner, w.state, w.policy, w.createdAt, w.finishedAt, counts[0], counts[1]);
    }

    private JsonNode parse(String value) throws SQLException {
        try {
            return value == null ? null : json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new SQLException("Invalid stored JSON", e);
        }
    }

    private static JobState state(String raw) { return raw == null ? null : JobState.valueOf(raw); }
    private static UUID uuid(ResultSet row, String name) throws SQLException { return row.getObject(name, UUID.class); }
    private static Instant date(ResultSet row, String name) throws SQLException {
        OffsetDateTime value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
    private static DomainError missing(String type) { return new DomainError(404, type + " not found"); }
}
