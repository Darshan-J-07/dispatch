package io.dispatch.engine;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("delivery")
class DeliveryLoop {
    private final OutboxPublisher outbox;

    DeliveryLoop(OutboxPublisher outbox) { this.outbox = outbox; }

    @Scheduled(fixedDelayString = "${dispatch.tick-ms}")
    void publish() { outbox.publish(); }
}
