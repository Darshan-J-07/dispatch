package io.dispatch.engine;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("scheduler")
class SchedulerLoop {
    private final JobStore jobs;
    private final WorkflowStore workflows;

    SchedulerLoop(JobStore jobs, WorkflowStore workflows) {
        this.jobs = jobs;
        this.workflows = workflows;
    }

    @Scheduled(fixedDelayString = "${dispatch.tick-ms}")
    void tick() { jobs.schedule(); }

    @Scheduled(fixedDelay = 500)
    void materializeOccurrences() { workflows.occurrences(); }

    @Scheduled(fixedDelay = 500)
    void advanceWorkflows() { workflows.advance(); }
}

@Component
@Profile("recovery")
class RecoveryLoop {
    private final JobStore jobs;
    private final JdbcTemplate db;
    private final RedisDelivery delivery;

    RecoveryLoop(JobStore jobs, JdbcTemplate db, RedisDelivery delivery) {
        this.jobs = jobs;
        this.db = db;
        this.delivery = delivery;
    }

    @Scheduled(fixedDelay = 500)
    void recoverAttempts() { jobs.recover(); }

    @Scheduled(fixedDelay = 500)
    void redeliverJobs() { jobs.redeliver(); }

    @Scheduled(fixedDelay = 60000)
    void cleanConsumers() { delivery.pruneConsumers(java.time.Duration.ofMinutes(10)); }

    @Scheduled(fixedDelay = 60000)
    void retention() {
        db.update("delete from worker_heartbeats where minute < now() - interval '7 days'");
        db.update("""
                delete from outbox o using jobs j where o.job_id=j.id
                    and o.published_at < now() - interval '1 day'
                    and (j.state <> 'QUEUED' or j.revision <> o.revision)
                """);
    }
}
