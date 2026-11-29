package io.dispatch.api;

import io.dispatch.domain.DomainError;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@Profile("api")
class LiveEvents {
    private static final int MAX_CONNECTIONS = 64;
    private static final int MAX_CONNECTIONS_PER_SESSION = 4;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor senders = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("dispatch-sse-", 0).factory());

    @GetMapping(path = "/api/v1/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter connect(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session == null) throw new DomainError(401, "Sign in to continue");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        SseEmitter emitter = new SseEmitter(45_000L);
        Client client = new Client(emitter, new AtomicBoolean(), session, session.getId());
        register(client);
        emitter.onCompletion(() -> remove(client));
        emitter.onTimeout(() -> remove(client));
        emitter.onError(error -> remove(client));
        return emitter;
    }

    private synchronized void register(Client client) {
        if (clients.stream().filter(existing -> existing.sessionId.equals(client.sessionId)).count() >= MAX_CONNECTIONS_PER_SESSION) {
            throw new DomainError(429, "Too many live connections for this session");
        }
        if (clients.size() >= MAX_CONNECTIONS) throw new DomainError(503, "Live connection capacity is full");
        clients.add(client);
    }

    @Scheduled(fixedDelay = 1500)
    void tick() {
        // Invalidation events contain no job data. Clients refetch with normal ownership checks.
        for (Client client : clients) {
            if (!client.sending.compareAndSet(false, true)) continue;
            try {
                senders.execute(() -> send(client));
            } catch (RejectedExecutionException e) {
                client.sending.set(false);
            }
        }
    }

    private void send(Client client) {
        try {
            if (!sessionActive(client)) {
                remove(client);
                client.emitter.complete();
                return;
            }
            client.emitter.send(SseEmitter.event().name("refresh").reconnectTime(2000).data("1"));
        } catch (IOException | IllegalStateException e) {
            remove(client);
            client.emitter.completeWithError(e);
        } finally {
            client.sending.set(false);
        }
    }

    private boolean sessionActive(Client client) {
        HttpSession session = client.session;
        try {
            return client.sessionId.equals(session.getId()) && !ApiSecurity.sessionExpired(session)
                    && session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private synchronized void remove(Client client) { clients.remove(client); }

    @PreDestroy void shutdown() {
        senders.shutdownNow();
        for (Client client : clients) client.emitter.complete();
    }

    private record Client(SseEmitter emitter, AtomicBoolean sending, HttpSession session, String sessionId) {}
}
