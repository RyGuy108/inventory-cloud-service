package com.ryanshankar.inventory.service;

import java.util.UUID;

import com.ryanshankar.inventory.domain.DomainException;
import com.ryanshankar.inventory.domain.Reservation;
import com.ryanshankar.inventory.domain.ReservationStatus;
import com.ryanshankar.inventory.repository.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PickupService {
    private final ReservationRepository reservations;
    private final PickupStore store;

    public PickupService(ReservationRepository reservations, PickupStore store) {
        this.reservations = reservations;
        this.store = store;
    }

    @Transactional
    public Reservation markReady(UUID id) {
        Reservation reservation = reservations.findForUpdate(id)
                .orElseThrow(() -> new DomainException(DomainException.Kind.NOT_FOUND, "Reservation not found"));
        if (reservation.getStatus() == ReservationStatus.CANCELLED) {
            throw new DomainException(DomainException.Kind.CONFLICT, "Cancelled reservation cannot become ready");
        }
        if (reservation.markReady()) {
            store.append(reservation.getId(), reservation.getCustomerId());
        }
        reservation.getProduct().getSku();
        return reservation;
    }

    @Transactional(readOnly = true)
    public PickupStore.Receipt receiptFor(UUID id, String customerId) {
        reservations.findByIdAndCustomerId(id, customerId)
                .orElseThrow(() -> new DomainException(DomainException.Kind.NOT_FOUND, "Reservation not found"));
        return store.findReceipt(id, customerId)
                .orElseThrow(() -> new DomainException(DomainException.Kind.NOT_FOUND, "Pickup receipt not found"));
    }
}
