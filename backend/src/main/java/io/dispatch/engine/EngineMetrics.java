package io.dispatch.engine;

import io.dispatch.DispatchSettings;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

@Component
@Profile("api")
class EngineMetrics {
    private final JdbcTemplate db;
    private final DispatchSettings settings;
    private final AtomicLong queue;
    private final AtomicLong retries;
    private final AtomicLong failures;
    private final AtomicLong completions;
    private final AtomicLong used;
    private final AtomicLong capacity;

    EngineMetrics(JdbcTemplate db, DispatchSettings settings, MeterRegistry metrics) {
        this.db = db;
        this.settings = settings;
        queue = metrics.gauge("dispatch.queue.depth", new AtomicLong());
        retries = metrics.gauge("dispatch.retries.last_minute", new AtomicLong());
        failures = metrics.gauge("dispatch.failures.last_minute", new AtomicLong());
        completions = metrics.gauge("dispatch.completions.last_minute", new AtomicLong());
        used = metrics.gauge("dispatch.worker.slots.used", new AtomicLong());
        capacity = metrics.gauge("dispatch.worker.slots.total", new AtomicLong());
    }

    @Scheduled(fixedDelay = 5000)
    void refresh() {
        queue.set(db.queryForObject("select count(*) from jobs where state='QUEUED'", Long.class));
        db.query("""
                select count(*) filter (where state='RETRY_WAIT'), count(*) filter (where state in ('FAILED','DEAD_LETTERED')),
                       count(*) filter (where state in ('SUCCEEDED','FAILED','DEAD_LETTERED'))
                from job_events where happened_at>=now()-interval '1 minute'
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            retries.set(row.getLong(1));
            failures.set(row.getLong(2));
            completions.set(row.getLong(3));
        });
        db.query("""
                select coalesce(sum(concurrency-available),0),coalesce(sum(concurrency),0) from workers
                where status='ACTIVE' and heartbeat_at>now()-(? * interval '1 second')
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            used.set(row.getLong(1));
            capacity.set(row.getLong(2));
        }, settings.leaseSeconds());
    }
}
