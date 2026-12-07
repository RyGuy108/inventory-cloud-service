package com.ryanshankar.inventory.service;

import java.util.concurrent.TimeUnit;

import com.ryanshankar.inventory.config.PickupMessagingConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile({"local", "test"})
@ConditionalOnProperty(name = "app.pickup.enabled", havingValue = "true")
public class PickupPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(PickupPublisher.class);
    private final PickupStore store;
    private final RabbitTemplate rabbit;

    public PickupPublisher(PickupStore store, RabbitTemplate rabbit) {
        this.store = store;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void publishPending() {
        for (var event : store.lockPending(20)) {
            store.recordAttempt(event.eventId());
            try {
                var confirmation = new CorrelationData(event.eventId().toString());
                rabbit.convertAndSend(PickupMessagingConfiguration.EXCHANGE, "ready",
                        event.eventId().toString(), confirmation);
                var confirm = confirmation.getFuture().get(5, TimeUnit.SECONDS);
                if (!confirm.isAck() || confirmation.getReturned() != null) {
                    throw new IllegalStateException("Pickup event was not confirmed and routed");
                }
                store.markPublished(event.eventId());
            } catch (Exception failure) {
                LOG.warn("Pickup event {} remains pending after publish attempt {}: {}",
                        event.eventId(), event.attempts() + 1, failure.toString());
                break;
            }
        }
    }
}
