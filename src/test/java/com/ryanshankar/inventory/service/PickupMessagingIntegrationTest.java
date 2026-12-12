package com.ryanshankar.inventory.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import com.ryanshankar.inventory.config.PickupMessagingConfiguration;
import com.ryanshankar.inventory.domain.Product;
import com.ryanshankar.inventory.domain.Reservation;
import com.ryanshankar.inventory.domain.ReservationStatus;
import com.ryanshankar.inventory.repository.ProductRepository;
import com.ryanshankar.inventory.repository.ReservationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.pickup.enabled=true",
        "app.auth.admin-password=Test-admin-7dQ9!",
        "app.auth.customer-password=Test-customer-4mP8!",
        "app.auth.other-password=Test-other-2vR6!"
})
@ActiveProfiles("test")
@Testcontainers
@Timeout(90)
class PickupMessagingIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.1-alpine")
            .withAdminUser("pickup")
            .withAdminPassword("pickup-test-password");

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.rabbitmq.host", () ->
                "localhost".equals(RABBIT.getHost()) ? "127.0.0.1" : RABBIT.getHost());
        properties.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        properties.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        properties.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @Autowired private ProductRepository products;
    @Autowired private ReservationRepository reservations;
    @Autowired private PickupService pickup;
    @Autowired private RabbitTemplate rabbit;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @LocalServerPort private int port;

    @Test
    void onlyAnAdminCanMarkReadyAndOnlyTheCustomerCanReadTheReceipt() throws Exception {
        UUID id = reservation();
        assertEquals(403, request("POST", id, "/ready", "customer").statusCode());
        assertEquals(200, request("POST", id, "/ready", "admin").statusCode());
        assertEquals(200, request("POST", id, "/ready", "admin").statusCode());
        assertEquals(1, count("pickup_outbox", id));

        await(() -> request("GET", id, "/pickup-receipt", "customer").statusCode() == 200,
                Duration.ofSeconds(15));
        assertEquals(404, request("GET", id, "/pickup-receipt", "other").statusCode());
        assertEquals(401, request("GET", id, "/pickup-receipt", null).statusCode());
    }

    @Test
    void readyTransitionAndOutboxRollBackTogether() {
        UUID id = reservation();
        var transaction = new TransactionTemplate(transactions);

        assertThrows(IllegalStateException.class, () -> transaction.execute(status -> {
            pickup.markReady(id);
            throw new IllegalStateException("roll back the ready transition");
        }));

        assertEquals(ReservationStatus.ACTIVE, reservations.findById(id).orElseThrow().getStatus());
        assertEquals(0, count("pickup_outbox", id));
        assertEquals(0, count("pickup_receipts", id));
    }

    @Test
    void brokerOutagePreservesTheEventAndRedeliveryCreatesOneReceipt() throws Exception {
        UUID id = reservation();
        RABBIT.getDockerClient().pauseContainerCmd(RABBIT.getContainerId()).exec();
        try {
            assertEquals(ReservationStatus.READY, pickup.markReady(id).getStatus());
            assertEquals(ReservationStatus.READY, pickup.markReady(id).getStatus());
            assertEquals(1, count("pickup_outbox", id));
            await(() -> attempts(id) > 0, Duration.ofSeconds(12));
            assertFalse(published(id));
            assertEquals(0, count("pickup_receipts", id));
        } finally {
            RABBIT.getDockerClient().unpauseContainerCmd(RABBIT.getContainerId()).exec();
        }

        await(() -> published(id) && count("pickup_receipts", id) == 1, Duration.ofSeconds(20));
        UUID eventId = eventId(id);
        assertEquals(eventId, pickup.receiptFor(id, "customer").eventId());

        rabbit.convertAndSend(PickupMessagingConfiguration.EXCHANGE, "ready", eventId.toString());
        await(() -> readyQueueDepth() == 0, Duration.ofSeconds(10));
        assertEquals(1, count("pickup_receipts", id));
    }

    @Test
    void invalidMessageReachesDeadLetterQueueAfterBoundedRetries() throws Exception {
        rabbit.send(PickupMessagingConfiguration.EXCHANGE, "ready",
                MessageBuilder.withBody("invalid-event-id".getBytes(StandardCharsets.UTF_8)).build());

        Message dead = rabbit.receive(PickupMessagingConfiguration.DEAD, 15_000);
        assertTrue(dead != null, "the invalid message must reach the dead-letter queue");
        assertEquals("invalid-event-id", new String(dead.getBody(), StandardCharsets.UTF_8));
        assertEquals(4, ((Number) dead.getMessageProperties().getHeaders().get("pickup-attempts")).intValue());
    }

    private UUID reservation() {
        return new TransactionTemplate(transactions).execute(status -> {
            Product product = products.save(new Product("PICKUP-" + UUID.randomUUID(), "Notebook", 1));
            return reservations.save(new Reservation(product, 1, "customer")).getId();
        });
    }

    private HttpResponse<String> request(String method, UUID id, String suffix, String account)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/reservations/" + id + suffix));
        if (account != null) {
            String password = switch (account) {
                case "admin" -> "Test-admin-7dQ9!";
                case "customer" -> "Test-customer-4mP8!";
                case "other" -> "Test-other-2vR6!";
                default -> throw new IllegalArgumentException("Unknown test account");
            };
            String credentials = Base64.getEncoder().encodeToString(
                    (account + ":" + password).getBytes(StandardCharsets.UTF_8));
            builder.header("Authorization", "Basic " + credentials);
        }
        builder.method(method, HttpRequest.BodyPublishers.noBody());
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private int count(String table, UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE reservation_id = ?", Integer.class, id);
    }

    private int attempts(UUID id) {
        return jdbc.queryForObject("SELECT publish_attempts FROM pickup_outbox WHERE reservation_id = ?",
                Integer.class, id);
    }

    private boolean published(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT published_at IS NOT NULL FROM pickup_outbox WHERE reservation_id = ?",
                Boolean.class, id));
    }

    private UUID eventId(UUID id) {
        return jdbc.queryForObject("SELECT event_id FROM pickup_outbox WHERE reservation_id = ?", UUID.class, id);
    }

    private int readyQueueDepth() {
        return rabbit.execute(channel -> channel.queueDeclarePassive(PickupMessagingConfiguration.READY)
                .getMessageCount());
    }

    private static void await(Check check, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (check.done()) return;
            Thread.sleep(100);
        }
        assertTrue(check.done(), "condition did not become true within " + timeout);
    }

    @FunctionalInterface
    private interface Check {
        boolean done() throws Exception;
    }
}
