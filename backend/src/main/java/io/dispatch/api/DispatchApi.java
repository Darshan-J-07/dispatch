package io.dispatch.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.domain.Dag;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import io.dispatch.domain.JobState;
import io.dispatch.engine.JobStore;
import io.dispatch.engine.WorkflowStore;
import io.dispatch.handlers.HandlerRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@RestController
@Profile("api")
@RequestMapping("/api/v1")
class DispatchApi {
    private final ReadModel read;
    private final JobStore jobs;
    private final WorkflowStore workflows;
    private final HandlerRegistry handlers;
    private final ObjectMapper json;

    DispatchApi(ReadModel read, JobStore jobs, WorkflowStore workflows, HandlerRegistry handlers, ObjectMapper json) {
        this.read = read;
        this.jobs = jobs;
        this.workflows = workflows;
        this.handlers = handlers;
        this.json = json;
    }

    @GetMapping("/auth/csrf") Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "header", token.getHeaderName());
    }

    @GetMapping("/auth/me") Map<String, Object> me(Authentication auth) {
        return Map.of("username", auth.getName(), "roles",
                auth.getAuthorities().stream().map(a -> a.getAuthority().substring(5)).toList());
    }

    @GetMapping("/handlers") List<String> handlers() { return handlers.names(); }

    @PostMapping("/jobs") ResponseEntity<ReadModel.JobDetail> submit(Authentication auth, @RequestBody JobSpec body,
                            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        if (key != null && !key.matches("[A-Za-z0-9_.:-]{1,128}")) throw new DomainError(400, "Invalid Idempotency-Key");
        JobSpec spec = handlers.validate(body);
        var submission = jobs.submit(auth.getName(), spec, key, key == null ? null : fingerprint(spec));
        var detail = read.job(actor(auth), submission.id());
        if (submission.replay()) return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(detail);
        return ResponseEntity.created(URI.create("/api/v1/jobs/" + submission.id())).body(detail);
    }

    @GetMapping("/jobs") ReadModel.Page<ReadModel.JobRow> jobs(Authentication auth,
            @RequestParam(required = false) JobState state, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "newest") String sort,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.jobs(actor(auth), state, search, sort, page, size);
    }

    @GetMapping("/jobs/{id}") ReadModel.JobDetail job(Authentication auth, @PathVariable UUID id) {
        return read.job(actor(auth), id);
    }

    @PostMapping("/jobs/{id}/cancel") ResponseEntity<Void> cancel(Authentication auth, @PathVariable UUID id) {
        jobs.cancel(id, auth.getName(), actor(auth).admin());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/jobs/{id}/retry") ResponseEntity<Void> retry(Authentication auth, @PathVariable UUID id) {
        jobs.retry(id, auth.getName(), actor(auth).admin(), false);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/jobs/{id}/attempts") ReadModel.Page<ReadModel.Attempt> attempts(Authentication auth, @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.attempts(actor(auth), id, page, size);
    }

    @GetMapping("/jobs/{id}/events") ReadModel.Page<ReadModel.Event> events(Authentication auth, @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.events(actor(auth), id, page, size);
    }

    @GetMapping("/workers") ReadModel.Page<ReadModel.Worker> workers(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) { return read.workers(page, size); }

    @GetMapping("/workers/{id}") ReadModel.WorkerDetail worker(@PathVariable UUID id) { return read.worker(id); }

    @PostMapping("/workflows") ResponseEntity<ReadModel.WorkflowDetail> createWorkflow(Authentication auth, @RequestBody Dag.Spec body) {
        UUID id = workflows.create(auth.getName(), body);
        return ResponseEntity.created(URI.create("/api/v1/workflows/" + id)).body(read.workflow(actor(auth), id));
    }

    @GetMapping("/workflows") ReadModel.Page<ReadModel.Workflow> workflows(Authentication auth,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.workflows(actor(auth), page, size);
    }

    @GetMapping("/workflows/{id}") ReadModel.WorkflowDetail workflow(Authentication auth, @PathVariable UUID id) {
        return read.workflow(actor(auth), id);
    }

    @PostMapping("/workflows/{id}/cancel") ResponseEntity<Void> cancelWorkflow(Authentication auth, @PathVariable UUID id) {
        workflows.cancel(id, auth.getName(), actor(auth).admin());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/schedules") ResponseEntity<Map<String, UUID>> createSchedule(Authentication auth, @RequestBody WorkflowStore.ScheduleSpec body) {
        UUID id = workflows.createSchedule(auth.getName(), body);
        return ResponseEntity.status(201).body(Map.of("id", id));
    }

    @GetMapping("/schedules") ReadModel.Page<ReadModel.Schedule> schedules(Authentication auth,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.schedules(actor(auth), page, size);
    }

    @PatchMapping("/schedules/{id}") ResponseEntity<Void> patchSchedule(Authentication auth, @PathVariable UUID id,
            @RequestBody WorkflowStore.SchedulePatch body) {
        workflows.patchSchedule(id, auth.getName(), actor(auth).admin(), body);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/dead-letter") ReadModel.Page<ReadModel.JobRow> deadLetter(Authentication auth,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return read.jobs(actor(auth), JobState.DEAD_LETTERED, null, "newest", page, size);
    }

    @PostMapping("/dead-letter/{id}/requeue") ResponseEntity<Void> requeue(Authentication auth, @PathVariable UUID id) {
        jobs.retry(id, auth.getName(), actor(auth).admin(), true);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/metrics/summary") ReadModel.Metrics metrics(Authentication auth) { return read.metrics(actor(auth)); }

    static ReadModel.Actor actor(Authentication auth) {
        return new ReadModel.Actor(auth.getName(), auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
    }

    private String fingerprint(JobSpec spec) {
        try {
            byte[] normalized = canonical(json.valueToTree(spec)).toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode canonical(JsonNode input) {
        if (input.isObject()) {
            var sorted = new TreeMap<String, JsonNode>();
            input.fields().forEachRemaining(item -> sorted.put(item.getKey(), canonical(item.getValue())));
            return json.createObjectNode().setAll(sorted);
        }
        if (input.isArray()) {
            var array = json.createArrayNode();
            input.forEach(value -> array.add(canonical(value)));
            return array;
        }
        return input;
    }
}
