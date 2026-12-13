ALTER TABLE reservations ADD COLUMN ready_at TIMESTAMPTZ;
ALTER TABLE reservations DROP CONSTRAINT reservations_status_valid;
ALTER TABLE reservations ADD CONSTRAINT reservations_status_valid
    CHECK (status IN ('ACTIVE', 'READY', 'CANCELLED'));
ALTER TABLE reservations DROP CONSTRAINT reservations_cancellation_consistent;
ALTER TABLE reservations ADD CONSTRAINT reservations_cancellation_consistent CHECK (
    (status = 'ACTIVE' AND cancelled_at IS NULL AND ready_at IS NULL)
    OR (status = 'READY' AND cancelled_at IS NULL AND ready_at IS NOT NULL AND ready_at >= created_at)
    OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancelled_at >= created_at)
);

CREATE TABLE pickup_outbox (
    event_id UUID PRIMARY KEY,
    reservation_id UUID NOT NULL UNIQUE REFERENCES reservations (id),
    customer_id VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    publish_attempts INTEGER NOT NULL DEFAULT 0 CHECK (publish_attempts >= 0)
);
CREATE INDEX pickup_outbox_pending_idx ON pickup_outbox (created_at, event_id)
    WHERE published_at IS NULL;

CREATE TABLE pickup_receipts (
    event_id UUID PRIMARY KEY,
    reservation_id UUID NOT NULL REFERENCES reservations (id),
    customer_id VARCHAR(200) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX pickup_receipts_reservation_idx ON pickup_receipts (reservation_id, customer_id);
