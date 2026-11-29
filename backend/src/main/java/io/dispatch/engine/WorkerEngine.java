package io.dispatch.engine;

import io.dispatch.DispatchSettings;
import io.dispatch.handlers.HandlerRegistry;
import io.dispatch.handlers.JobHandler;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
@Profile("worker")
public class WorkerEngine {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerEngine.class);
    private final UUID id = UUID.randomUUID();
    private final String host = host();
    private final JobStore jobs;
    private final WorkerStore workers;
    private final RedisDelivery redis;
    private final HandlerRegistry handlers;
    private final MeterRegistry meters;
    private final int concurrency;
    private final Semaphore capacity;
    private final ThreadPoolExecutor pool;
    private final ConcurrentHashMap<JobStore.Lease, Running> running = new ConcurrentHashMap<>();
    private volatile boolean accepting = true;
    private boolean registered;
    private boolean groupReady;
    private String cursor = "0-0";
    private long nextReclaim;

    public WorkerEngine(JobStore jobs, WorkerStore workers, RedisDelivery redis, HandlerRegistry handlers,
                        MeterRegistry meters, DispatchSettings settings) {
        this.jobs = jobs;
        this.workers = workers;
        this.redis = redis;
        this.handlers = handlers;
        this.meters = meters;
        concurrency = settings.concurrency();
        capacity = new Semaphore(concurrency);
        pool = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrency), Thread.ofPlatform().name("dispatch-job-", 0).factory());
    }

    @Scheduled(fixedDelayString = "${dispatch.tick-ms}")
    synchronized void receive() {
        if (!accepting || capacity.availablePermits() == 0) return;
        if (!registered) {
            report("ACTIVE");
            registered = true;
        }
        try {
            if (!groupReady) {
                redis.ensureGroup();
                groupReady = true;
            }
            int count = capacity.availablePermits();
            var messages = new ArrayDeque<RedisDelivery.Message>();
            if (System.nanoTime() - nextReclaim >= 0) {
                var reclaimed = redis.reclaim(id, cursor, count);
                cursor = reclaimed.cursor();
                nextReclaim = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                messages.addAll(reclaimed.messages());
                count -= messages.size();
            }
            if (count > 0) messages.addAll(redis.read(id, count));
            for (var message : messages) {
                if (message.job() == null) continue;
                if (!capacity.tryAcquire()) return;
                try {
                    pool.execute(() -> execute(message));
                } catch (RejectedExecutionException e) {
                    capacity.release();
                    meters.counter("dispatch.worker.errors").increment();
                    // The delivery is still pending and can be reclaimed by another worker.
                    return;
                }
            }
        } catch (DataAccessException e) {
            groupReady = false;
            meters.counter("dispatch.stream.errors").increment();
            LOG.warn("Redis stream read failed");
        }
    }

    private void execute(RedisDelivery.Message message) {
        try (var ignored = MDC.putCloseable("jobId", message.job().toString());
             var worker = MDC.putCloseable("workerId", id.toString())) {
            JobStore.Lease lease = jobs.claim(message.job(), message.revision(), id);
            if (lease == null) {
                redis.ack(message.streamId());
                return;
            }
            try (var attempt = MDC.putCloseable("attempt", Integer.toString(lease.attempt()))) {
                run(message, lease);
            }
        } catch (RuntimeException e) {
            meters.counter("dispatch.worker.errors").increment();
            LOG.atWarn().addKeyValue("jobId", message.job()).addKeyValue("workerId", id)
                    .addKeyValue("errorType", e.getClass().getSimpleName()).log("Attempt interrupted by an infrastructure error");
        } finally {
            capacity.release();
        }
    }

    private void run(RedisDelivery.Message message, JobStore.Lease lease) {
        Running active = new Running(lease, Thread.currentThread());
        running.put(lease, active);
        try {
            JobStore.Outcome outcome;
            try {
                outcome = JobStore.Outcome.success(handlers.execute(lease.handler(), lease.payload(),
                        new JobHandler.Context(lease.id(), lease.attempt())));
            } catch (InterruptedException e) {
                return;
            } catch (JobHandler.Rejected e) {
                outcome = JobStore.Outcome.failure(e.getMessage(), false);
            } catch (JobHandler.Retryable e) {
                outcome = JobStore.Outcome.failure(e.getMessage(), true);
            } catch (Exception e) {
                LOG.atWarn().addKeyValue("errorType", e.getClass().getSimpleName()).log("Unhandled job handler error");
                outcome = JobStore.Outcome.failure("Handler encountered an internal error", false);
            }
            if (active.canFinish() && jobs.finish(lease, outcome)) {
                meters.timer("dispatch.execution", "outcome", outcome.result() == null ? "failure" : "success")
                        .record(Duration.between(lease.startedAt(), Instant.now()));
                meters.timer("dispatch.queue.wait").record(Duration.between(lease.queuedAt(), lease.startedAt()));
                redis.ack(message.streamId());
            }
        } finally {
            active.closed();
            running.remove(lease, active);
            // A cancelled handler must not propagate its interrupt to another task on this thread.
            Thread.interrupted();
        }
    }

    @Scheduled(fixedDelay = 100)
    void interruptOverdue() {
        for (Running entry : running.values()) {
            if (System.nanoTime() - entry.until >= 0) entry.interrupt();
        }
    }

    @Scheduled(fixedDelayString = "${dispatch.heartbeat-ms}")
    void heartbeat() {
        if (!accepting && running.isEmpty()) return;
        for (Running entry : running.values()) {
            if (!entry.canFinish()) continue;
            try {
                if (!jobs.renew(entry.lease)) entry.interrupt();
            } catch (DataAccessException e) {
                meters.counter("dispatch.worker.heartbeat.errors").increment();
                break;
            }
        }
        try {
            report(accepting ? "ACTIVE" : "DRAINING");
        } catch (DataAccessException e) {
            meters.counter("dispatch.worker.heartbeat.errors").increment();
            LOG.warn("Worker heartbeat could not be persisted");
        }
    }

    private void report(String status) {
        workers.heartbeat(id, host, concurrency, status.equals("ACTIVE") ? capacity.availablePermits() : 0, status);
    }

    @PreDestroy
    public void shutdown() {
        synchronized (this) {
            accepting = false;
            pool.shutdown();
        }
        reportQuietly("DRAINING");
        try {
            if (!pool.awaitTermination(8, TimeUnit.SECONDS)) {
                capacity.release(pool.shutdownNow().size());
                pool.awaitTermination(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            capacity.release(pool.shutdownNow().size());
            Thread.currentThread().interrupt();
        } finally {
            reportQuietly("OFFLINE");
        }
    }

    private void reportQuietly(String status) {
        try {
            report(status);
        } catch (DataAccessException e) {
            LOG.warn("Worker shutdown status could not be persisted");
        }
    }

    private static String host() {
        String name = System.getenv("HOSTNAME");
        if (name == null) name = System.getenv("COMPUTERNAME");
        if (name == null || name.isBlank()) return "dispatch-worker";
        return name.substring(0, Math.min(name.length(), 100));
    }

    private static final class Running {
        private final JobStore.Lease lease;
        private final Thread thread;
        private final long until;
        private boolean cancelled;
        private boolean closed;

        Running(JobStore.Lease lease, Thread thread) {
            this.lease = lease;
            this.thread = thread;
            this.until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lease.timeoutMs());
        }

        synchronized boolean canFinish() { return !cancelled && !closed; }

        synchronized void interrupt() {
            if (closed || cancelled) return;
            cancelled = true;
            thread.interrupt();
        }

        synchronized void closed() { closed = true; }
    }
}
