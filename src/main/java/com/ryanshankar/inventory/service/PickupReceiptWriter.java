package com.ryanshankar.inventory.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PickupReceiptWriter {
    private final PickupStore store;

    public PickupReceiptWriter(PickupStore store) {
        this.store = store;
    }

    @Transactional
    public void record(UUID eventId) {
        store.recordReceipt(eventId);
    }
}
