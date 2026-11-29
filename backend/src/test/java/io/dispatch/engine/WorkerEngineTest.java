package io.dispatch.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.DispatchSettings;
import io.dispatch.handlers.HandlerRegistry;
import io.dispatch.handlers.JobHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkerEngineTest {
    private final JobStore jobs = mock(JobStore.class);
    private final WorkerStore workers = mock(WorkerStore.class);
    private final RedisDelivery redis = mock(RedisDelivery.class);
    private final HandlerRegistry handlers = mock(HandlerRegistry.class);
    private final ObjectMapper json = new ObjectMapper();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DispatchSettings settings = new DispatchSettings(1, 8, 15, 250, 3000, 10, "", "", "", "", "");

    @Test void deadlineInterruptsHandlerAndReleasesSlotForNextDelivery() throws Exception {
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var hold = new CountDownLatch(1);
        var worker = new WorkerEngine(jobs, workers, redis, handlers, registry, settings);
        try {
            when(redis.reclaim(any(), anyString(), eq(1))).thenReturn(new RedisDelivery.Reclaimed("0-0", List.of()));
            when(redis.read(any(), eq(1))).thenReturn(
                    List.of(new RedisDelivery.Message("1-0", firstId, 1)),
                    List.of(new RedisDelivery.Message("2-0", secondId, 1)), List.of());
            var first = lease(firstId, "slow", 100);
            var second = lease(secondId, "fast", 10000);
            when(jobs.claim(eq(firstId), eq(1L), any())).thenReturn(first);
            when(jobs.claim(eq(secondId), eq(1L), any())).thenReturn(second);
            when(jobs.finish(eq(second), any())).thenReturn(true);
            when(handlers.execute(eq("slow"), anyString(), any())).thenAnswer(invocation -> {
                started.countDown();
                try {
                    hold.await();
                    return json.createObjectNode();
                } catch (InterruptedException error) {
                    interrupted.countDown();
                    throw error;
                }
            });
            when(handlers.execute(eq("fast"), anyString(), any())).thenReturn(json.createObjectNode());
            worker.receive();
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).until(() -> {
                worker.interruptOverdue();
                return interrupted.getCount() == 0;
            });
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                worker.receive();
                verify(redis).ack("2-0");
            });
            verify(jobs, never()).finish(eq(first), any());
            verify(redis, never()).ack("1-0");
        } finally {
            hold.countDown();
            worker.shutdown();
        }
    }

    @Test void gracefulStopFinishesInFlightWorkAndStopsReceiving() throws Exception {
        UUID job = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var draining = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var worker = new WorkerEngine(jobs, workers, redis, handlers, registry, settings);
            var lease = lease(job, "hold", 10000);
            when(redis.reclaim(any(), anyString(), eq(1))).thenReturn(new RedisDelivery.Reclaimed("0-0", List.of()));
            when(redis.read(any(), eq(1))).thenReturn(List.of(new RedisDelivery.Message("1-0", job, 1)));
            when(jobs.claim(eq(job), eq(1L), any())).thenReturn(lease);
            when(jobs.finish(eq(lease), any())).thenReturn(true);
            when(handlers.execute(eq("hold"), anyString(), any(JobHandler.Context.class))).thenAnswer(invocation -> {
                entered.countDown();
                released.await();
                return json.createObjectNode();
            });
            doAnswer(invocation -> { draining.countDown(); return null; }).when(workers)
                    .heartbeat(any(), anyString(), eq(1), eq(0), eq("DRAINING"));
            worker.receive();
            if (!entered.await(2, TimeUnit.SECONDS)) {
                released.countDown();
                worker.shutdown();
                throw new AssertionError("Handler did not start");
            }
            var stop = executor.submit(worker::shutdown);
            try {
                assertThat(draining.await(2, TimeUnit.SECONDS)).isTrue();
                worker.receive();
                verify(redis).read(any(), eq(1));
            } finally {
                released.countDown();
            }
            stop.get(2, TimeUnit.SECONDS);
            verify(jobs).finish(eq(lease), any());
            verify(redis).ack("1-0");
            verify(workers).heartbeat(any(), anyString(), eq(1), eq(0), eq("OFFLINE"));
        }
    }

    private JobStore.Lease lease(UUID job, String handler, int timeoutMs) {
        var now = Instant.now();
        return new JobStore.Lease(job, UUID.randomUUID(), 1, 1, handler, "{}", now, now, timeoutMs, null);
    }
}
