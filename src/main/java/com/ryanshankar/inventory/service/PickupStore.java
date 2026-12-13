package com.ryanshankar.inventory.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PickupStore {
    private final JdbcTemplate jdbc;

    public PickupStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Pending(UUID eventId, UUID reservationId, String customerId, int attempts) { }
    public record Receipt(UUID eventId, UUID reservationId, Instant receivedAt) { }

    public void append(UUID reservationId, String customerId) {
        jdbc.update("INSERT INTO pickup_outbox (event_id, reservation_id, customer_id) VALUES (?, ?, ?)",
                UUID.randomUUID(), reservationId, customerId);
    }

    public List<Pending> lockPending(int limit) {
        return jdbc.query("""
                SELECT event_id, reservation_id, customer_id, publish_attempts
                FROM pickup_outbox WHERE published_at IS NULL
                ORDER BY created_at, event_id FOR UPDATE SKIP LOCKED LIMIT ?
                """, (row, number) -> new Pending(
                row.getObject("event_id", UUID.class), row.getObject("reservation_id", UUID.class),
                row.getString("customer_id"), row.getInt("publish_attempts")), limit);
    }

    public void recordAttempt(UUID eventId) {
        jdbc.update("UPDATE pickup_outbox SET publish_attempts = publish_attempts + 1 WHERE event_id = ?", eventId);
    }

    public void markPublished(UUID eventId) {
        jdbc.update("UPDATE pickup_outbox SET published_at = now() WHERE event_id = ?", eventId);
    }

    public void recordReceipt(UUID eventId) {
        int inserted = jdbc.update("""
                INSERT INTO pickup_receipts (event_id, reservation_id, customer_id)
                SELECT event_id, reservation_id, customer_id FROM pickup_outbox WHERE event_id = ?
                ON CONFLICT (event_id) DO NOTHING
                """, eventId);
        if (inserted == 0 && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pickup_outbox WHERE event_id = ?)", Boolean.class, eventId))) {
            throw new IllegalArgumentException("Unknown pickup event");
        }
    }

    public Optional<Receipt> findReceipt(UUID reservationId, String customerId) {
        return jdbc.query("""
                SELECT event_id, reservation_id, received_at FROM pickup_receipts
                WHERE reservation_id = ? AND customer_id = ?
                """, (row, number) -> new Receipt(
                row.getObject("event_id", UUID.class), row.getObject("reservation_id", UUID.class),
                row.getTimestamp("received_at").toInstant()), reservationId, customerId).stream().findFirst();
    }
}
