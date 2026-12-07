package com.ryanshankar.inventory.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.rabbitmq.client.Channel;
import com.ryanshankar.inventory.config.PickupMessagingConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
@Profile({"local", "test"})
@ConditionalOnProperty(name = "app.pickup.enabled", havingValue = "true")
public class PickupReceiver {
    private static final Logger LOG = LoggerFactory.getLogger(PickupReceiver.class);
    private static final String ATTEMPTS = "pickup-attempts";
    private final PickupReceiptWriter receipts;
    private final RabbitTemplate rabbit;

    public PickupReceiver(PickupReceiptWriter receipts, RabbitTemplate rabbit) {
        this.receipts = receipts;
        this.rabbit = rabbit;
    }

    @RabbitListener(id = "pickupReceiver", queues = PickupMessagingConfiguration.READY, ackMode = "MANUAL")
    public void receive(Message message, Channel channel) throws Exception {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        try {
            UUID eventId = UUID.fromString(new String(message.getBody(), StandardCharsets.UTF_8));
            receipts.record(eventId);
        } catch (Exception failure) {
            LOG.warn("Pickup message could not be processed: {}", failure.toString());
            try {
                retryOrDeadLetter(message);
                channel.basicAck(deliveryTag, false);
            } catch (Exception republishFailure) {
                channel.basicNack(deliveryTag, false, true);
            }
            return;
        }
        // The receipt transaction has committed; a crash before this ack causes a harmless replay.
        channel.basicAck(deliveryTag, false);
    }

    private void retryOrDeadLetter(Message original) throws Exception {
        Object raw = original.getMessageProperties().getHeaders().get(ATTEMPTS);
        int attempts = raw instanceof Number number ? number.intValue() : 0;
        boolean exhausted = attempts >= 3;
        Message next = MessageBuilder.withBody(original.getBody())
                .setHeader(ATTEMPTS, attempts + 1).build();
        var confirmation = new CorrelationData(UUID.randomUUID().toString());
        rabbit.send(exhausted ? PickupMessagingConfiguration.DEAD_EXCHANGE : PickupMessagingConfiguration.EXCHANGE,
                exhausted ? "dead" : "retry", next, confirmation);
        var confirm = confirmation.getFuture().get(5, TimeUnit.SECONDS);
        if (!confirm.isAck() || confirmation.getReturned() != null) {
            throw new IllegalStateException("Failed pickup message was not routed");
        }
    }
}
