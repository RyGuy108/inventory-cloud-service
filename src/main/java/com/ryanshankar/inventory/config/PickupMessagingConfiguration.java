package com.ryanshankar.inventory.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableRabbit
@EnableScheduling
@Profile({"local", "test"})
@ConditionalOnProperty(name = "app.pickup.enabled", havingValue = "true")
public class PickupMessagingConfiguration {
    public static final String EXCHANGE = "pickup.events";
    public static final String READY = "pickup.ready";
    public static final String RETRY = "pickup.retry";
    public static final String DEAD_EXCHANGE = "pickup.dead.events";
    public static final String DEAD = "pickup.dead";

    @Bean
    DirectExchange pickupExchange() { return new DirectExchange(EXCHANGE, true, false); }

    @Bean
    DirectExchange pickupDeadExchange() { return new DirectExchange(DEAD_EXCHANGE, true, false); }

    @Bean
    Queue pickupReadyQueue() { return QueueBuilder.durable(READY).build(); }

    @Bean
    Queue pickupRetryQueue() {
        return QueueBuilder.durable(RETRY)
                .withArgument("x-message-ttl", 1000)
                .withArgument("x-dead-letter-exchange", EXCHANGE)
                .withArgument("x-dead-letter-routing-key", "ready")
                .build();
    }

    @Bean
    Queue pickupDeadQueue() { return QueueBuilder.durable(DEAD).build(); }

    @Bean
    Binding pickupReadyBinding(Queue pickupReadyQueue, DirectExchange pickupExchange) {
        return BindingBuilder.bind(pickupReadyQueue).to(pickupExchange).with("ready");
    }

    @Bean
    Binding pickupRetryBinding(Queue pickupRetryQueue, DirectExchange pickupExchange) {
        return BindingBuilder.bind(pickupRetryQueue).to(pickupExchange).with("retry");
    }

    @Bean
    Binding pickupDeadBinding(Queue pickupDeadQueue, DirectExchange pickupDeadExchange) {
        return BindingBuilder.bind(pickupDeadQueue).to(pickupDeadExchange).with("dead");
    }
}
