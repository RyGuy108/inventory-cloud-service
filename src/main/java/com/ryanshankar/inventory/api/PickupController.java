package com.ryanshankar.inventory.api;

import java.time.Instant;
import java.util.UUID;

import com.ryanshankar.inventory.api.ApiModels.ReservationResponse;
import com.ryanshankar.inventory.service.PickupService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reservations/{id}")
@Profile({"local", "test"})
@ConditionalOnProperty(name = "app.pickup.enabled", havingValue = "true")
public class PickupController {
    private final PickupService pickup;

    public PickupController(PickupService pickup) {
        this.pickup = pickup;
    }

    @PostMapping("/ready")
    public ReservationResponse markReady(@PathVariable UUID id) {
        return ReservationResponse.from(pickup.markReady(id));
    }

    @GetMapping("/pickup-receipt")
    public ReceiptResponse receipt(@PathVariable UUID id, Authentication auth) {
        var receipt = pickup.receiptFor(id, auth.getName());
        return new ReceiptResponse(receipt.eventId(), receipt.reservationId(), receipt.receivedAt());
    }

    public record ReceiptResponse(UUID eventId, UUID reservationId, Instant receivedAt) { }
}
