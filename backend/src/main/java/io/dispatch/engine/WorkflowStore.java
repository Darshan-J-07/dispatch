package io.dispatch.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.domain.CronSchedule;
import io.dispatch.domain.Dag;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import io.dispatch.handlers.HandlerRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.dispatch.engine.JobStore.date;
import static io.dispatch.engine.JobStore.ts;

@Repository
public class WorkflowStore {
    private static final String TERMINAL = "('SUCCEEDED','FAILED','CANCELLED','DEAD_LETTERED')";
    private final JdbcTemplate db;
    private final JobStore jobs;
    private final HandlerRegistry handlers;
    private final ObjectMapper json;

    public WorkflowStore(JdbcTemplate db, JobStore jobs, HandlerRegistry handlers, ObjectMapper json) {
        this.db = db;
        this.jobs = jobs;
        this.handlers = handlers;
        this.json = json;
    }

    public record ScheduleSpec(String name, String cron, JobSpec job) {}
    public record SchedulePatch(Boolean enabled, String cron) {}

    @Transactional
    public UUID create(String owner, Dag.Spec spec) {
        String name = name(spec.name());
        Dag.Policy policy = spec.policy() == null ? Dag.Policy.REQUIRE_SUCCESS : spec.policy();
        Dag.topologicalOrder(spec.nodes());
        Map<String, UUID> ids = new LinkedHashMap<>();
        UUID workflow = UUID.randomUUID();
        db.update("insert into workflows(id,owner,name,policy) values (?,?,?,?)", workflow, owner, name, policy.name());
        Instant now = jobs.now();
        for (Dag.Node node : spec.nodes()) {
            JobSpec job = handlers.validate(node.job());
            if (job.runAt() != null) throw new DomainError(400, "Workflow nodes are released by prerequisites");
            UUID id = UUID.randomUUID();
            ids.put(node.key(), id);
            jobs.insert(id, owner, job, parents(node).isEmpty() ? now : null, workflow, null, null);
            db.update("insert into workflow_nodes(workflow_id,node_key,job_id) values (?,?,?)", workflow, node.key(), id);
        }
        for (Dag.Node node : spec.nodes()) {
            for (String parent : parents(node)) {
                db.update("insert into workflow_dependencies(workflow_id,node_key,depends_on) values (?,?,?)",
                        workflow, node.key(), parent);
            }
        }
        jobs.audit(owner, "WORKFLOW_CREATED", workflow);
        return workflow;
    }

    @Transactional
    public void cancel(UUID id, String actor, boolean admin) {
        var workflow = db.queryForList("select owner,state from workflows where id=? for update", id);
        if (workflow.isEmpty() || (!admin && !actor.equals(workflow.getFirst().get("owner")))) {
            throw new DomainError(404, "Workflow not found");
        }
        if (!"RUNNING".equals(workflow.getFirst().get("state"))) throw new DomainError(409, "Workflow is terminal");
        jobs.cancelWorkflowJobs(id, "Workflow cancelled");
        db.update("update workflows set state='CANCELLED',finished_at=now() where id=?", id);
        jobs.audit(actor, "WORKFLOW_CANCELLED", id);
    }

    @Transactional
    public void advance() {
        // Rows with running jobs and no ready node must not monopolize the reconciliation batch.
        List<UUID> ready = db.query("""
                select w.id from workflows w where w.state='RUNNING' and (
                    not exists (
                        select 1 from workflow_nodes n join jobs j on j.id=n.job_id
                        where n.workflow_id=w.id and j.state not in %s
                    ) or exists (
                        select 1 from workflow_nodes n join jobs j on j.id=n.job_id
                        where n.workflow_id=w.id and j.state='SCHEDULED' and j.available_at is null
                          and not exists (
                            select 1 from workflow_dependencies d
                            join workflow_nodes parent on parent.workflow_id=d.workflow_id and parent.node_key=d.depends_on
                            join jobs p on p.id=parent.job_id
                            where d.workflow_id=n.workflow_id and d.node_key=n.node_key and p.state not in %s
                          )
                    )
                ) order by w.created_at,w.id limit 16 for update of w skip locked
                """.formatted(TERMINAL, TERMINAL), (row, index) -> row.getObject(1, UUID.class));
        for (UUID id : ready) advance(id);
    }

    private void advance(UUID id) {
        var ready = db.query("""
                select j.id, w.policy, bool_and(p.state='SUCCEEDED') as successful
                from workflow_nodes n join jobs j on j.id=n.job_id join workflows w on w.id=n.workflow_id
                join workflow_dependencies d on d.workflow_id=n.workflow_id and d.node_key=n.node_key
                join workflow_nodes parent on parent.workflow_id=d.workflow_id and parent.node_key=d.depends_on
                join jobs p on p.id=parent.job_id
                where n.workflow_id=? and j.state='SCHEDULED' and j.available_at is null
                group by j.id,w.policy having bool_and(p.state in %s) order by j.id
                """.formatted(TERMINAL), (row, index) -> new ReadyNode(row.getObject(1, UUID.class),
                row.getBoolean(3) || row.getString(2).equals(Dag.Policy.ALL_TERMINAL.name())), id);
        for (ReadyNode node : ready) {
            if (node.permitted) {
                db.update("update jobs set available_at=now() where id=? and state='SCHEDULED' and available_at is null", node.id);
            } else {
                jobs.skipBlocked(node.id);
            }
        }
        db.update("""
                update workflows set state=case when exists (
                      select 1 from workflow_nodes n join jobs j on j.id=n.job_id
                      where n.workflow_id=? and j.state<>'SUCCEEDED'
                    ) then 'FAILED' else 'SUCCEEDED' end, finished_at=now()
                where id=? and not exists (
                    select 1 from workflow_nodes n join jobs j on j.id=n.job_id
                    where n.workflow_id=? and j.state not in %s)
                """.formatted(TERMINAL), id, id, id);
    }

    private record ReadyNode(UUID id, boolean permitted) {}

    @Transactional
    public UUID createSchedule(String owner, ScheduleSpec request) {
        String name = name(request.name());
        JobSpec job = handlers.validate(request.job());
        if (job.runAt() != null || job.expiresAt() != null) throw new DomainError(400, "A recurring template cannot include fixed dates");
        Instant next = CronSchedule.next(request.cron(), jobs.now());
        UUID id = UUID.randomUUID();
        db.update("""
                insert into recurring_schedules(id,owner,name,cron,job_spec,next_at) values (?,?,?,?,?::jsonb,?)
                """, id, owner, name, request.cron(), json.valueToTree(job).toString(), ts(next));
        jobs.audit(owner, "SCHEDULE_CREATED", id);
        return id;
    }

    @Transactional
    public void patchSchedule(UUID id, String actor, boolean admin, SchedulePatch patch) {
        var rows = db.queryForList("select owner, cron, enabled, next_at from recurring_schedules where id=? for update", id);
        if (rows.isEmpty() || (!admin && !actor.equals(rows.getFirst().get("owner")))) throw new DomainError(404, "Schedule not found");
        var row = rows.getFirst();
        String cron = patch.cron() == null ? (String) row.get("cron") : patch.cron();
        boolean enabled = patch.enabled() == null ? (boolean) row.get("enabled") : patch.enabled();
        Object next = patch.cron() != null || (enabled && !(boolean) row.get("enabled"))
                ? ts(CronSchedule.next(cron, jobs.now())) : row.get("next_at");
        db.update("update recurring_schedules set cron=?,enabled=?,next_at=? where id=?", cron, enabled, next, id);
        jobs.audit(actor, "SCHEDULE_UPDATED", id);
    }

    @Transactional
    public void occurrences() {
        var due = db.query("""
                select id,owner,cron,job_spec,next_at from recurring_schedules where enabled and next_at <= now()
                order by next_at,id limit 32 for update skip locked
                """, (row, index) -> new Recurrence(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                row.getString(4), date(row, "next_at")));
        Instant now = jobs.now();
        for (Recurrence item : due) {
            boolean active = Boolean.TRUE.equals(db.queryForObject("""
                    select exists(select 1 from jobs where schedule_id=? and state not in %s)
                    """.formatted(TERMINAL), Boolean.class, item.id));
            if (!active) jobs.insert(UUID.randomUUID(), item.owner, deserialize(item.job), now, null, item.id, item.when);
            Instant next = CronSchedule.next(item.cron, now.isAfter(item.when) ? now : item.when);
            db.update("update recurring_schedules set next_at=? where id=?", ts(next), item.id);
        }
    }

    private record Recurrence(UUID id, String owner, String cron, String job, Instant when) {}

    private JobSpec deserialize(String value) {
        try {
            return json.readValue(value, JobSpec.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored schedule template could not be read", e);
        }
    }

    private static List<String> parents(Dag.Node node) {
        return node.dependsOn() == null ? List.of() : node.dependsOn();
    }

    private static String name(String value) {
        if (value == null || value.isBlank() || value.length() > 120) throw new DomainError(400, "Name must contain 1–120 characters");
        return value.strip();
    }
}
