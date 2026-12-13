# Pickup notifications

Pickup messaging is opt-in with `app.pickup.enabled=true`. The default reservation API does not need a broker. The Compose overlay adds RabbitMQ on the private Compose network and enables the pickup API in the local application. No external email, SMS, or customer message is sent; a receipt row is the demo's observable delivery result.

## Transaction and delivery path

1. An administrator calls `POST /api/v1/reservations/{id}/ready`. `PickupService` locks the reservation. The first transition from `ACTIVE` to `READY` inserts one outbox row in the same database transaction. A repeated call leaves the ready timestamp and outbox unchanged. A cancelled reservation cannot become ready.
2. `PickupPublisher` locks pending outbox rows with `FOR UPDATE SKIP LOCKED`, sends event IDs to `pickup.events`, and waits for a publisher confirm and a routed message. It marks an event published only after both checks succeed. A broker outage leaves it pending for a later attempt. The database lock makes concurrent publishers choose different rows.
3. `PickupReceiver` records a simulated receipt in a separate transaction, then acknowledges the message. If the receiver crashes between commit and acknowledgment, a redelivery reaches the unique `event_id` constraint and leaves one logical receipt.
4. A failed message moves through a one-second retry queue up to three times, then reaches `pickup.dead`. The dead queue retains it for inspection; it is not silently discarded.

Cancelling a reservation after it becomes `READY` restores the stock, but it does not retract an alert already queued or delivered. The receipt records the historical ready event, not the reservation's current status. A future external notification channel would need an explicit cancellation message if customers must be told about a later cancellation.

The outbox is durable in PostgreSQL. A publisher confirm means RabbitMQ accepted the message; it does not mean a customer read it. The receipt means the local receiver committed its database record. These guarantees are intentionally narrower than end-to-end external delivery.

## Verify locally

Run `./mvnw -B -ntp verify` with Docker available. `PickupMessagingIntegrationTest` uses disposable PostgreSQL and RabbitMQ containers to cover rollback, broker outage and recovery, duplicate delivery, dead lettering, and the HTTP authorization path. The normal `InventoryApiIntegrationTest` checks that the default profile remains healthy without RabbitMQ.

For the Compose demo, follow the README commands and run `python3 scripts/demo-local.py --pickup`. `compose.pickup.yaml` requires `PICKUP_RABBITMQ_PASSWORD`; the example in the README generates it for one shell session. Use `docker compose -f compose.yaml -f compose.pickup.yaml down` when finished. Do not use `down --volumes` unless the local database can be discarded.

If another local stack already uses ports 8080 and 5433, set `INVENTORY_APP_PORT` and `INVENTORY_DB_PORT` before `docker compose up`, and set `INVENTORY_DEMO_PORT` to the same application port when running the demo. Use a distinct Compose project name to keep its database volume separate.

The AWS staging plan does not provision RabbitMQ. Enabling pickup in that environment requires a broker, credentials, network policy, monitoring, and a separate deployment check before claiming hosted notification delivery.
