# Inventory Cloud Service

A Spring Boot API for tracking stock and reserving it for customers. A reservation reduces available stock. Cancelling it restores the quantity once, even when cancellation requests arrive concurrently.

## How it works

The service uses PostgreSQL row locks and transactions to keep the available stock count consistent across competing requests. A customer can retry a reservation with the same `Idempotency-Key` and request body to recover the original reservation. Reusing the key with a different body returns `409`. Spring Security checks roles and reservation ownership.

A separate Flyway job applies migrations and provisions the restricted database role used by the API. Docker Compose starts those components in order. The production profile uses OIDC JWTs. The Terraform configuration targets AWS, and the operational drills run against disposable containers. See the [architecture](docs/architecture.md), [operations guide](docs/operations.md), and [disposable AWS staging plan](docs/staging-plan.md).

## Run locally

Install Docker with Compose. Copy [`.env.example`](.env.example) to `.env` and replace the example passwords with distinct local values. Use 12–72 UTF-8 bytes for the demo account passwords and at least 16 characters for `DATABASE_APP_PASSWORD`. The `other` account is a second local customer used by the competition demo; production still uses OIDC identities.

```bash
docker compose up --build -d --wait
./scripts/smoke.sh
python3 scripts/demo-local.py
```

The Python demo creates fictional campus store items. It reserves an item, repeats a keyed request, confirms a changed-payload `409`, and cancels. Then `customer` and `other` compete for one adapter: expect one `201`, one `409`, one reservation record, and zero available stock. The losing customer receives `404` when trying to cancel the winner's reservation; the owner cancels and stock returns to one. The script prints `PASS` only after checking those outcomes. See the [local API guide](http://localhost:8080) and [OpenAPI spec](http://localhost:8080/openapi.yaml) for endpoints. Stop with `docker compose down`. The database volume is retained.

With Java 21 and Docker running, use `./mvnw -B -ntp verify` to run the test suite against disposable PostgreSQL instances. See [database setup](docs/database.md) for credential rotation and [retry semantics](docs/idempotency.md) for reservation behavior.

## Pickup alerts

The optional pickup workflow marks a reservation ready and saves an alert in the same PostgreSQL transaction. A RabbitMQ publisher confirms delivery to the broker; the receiver records a simulated customer receipt once per event. The broker stays private on the Compose network. Run it with the pickup overlay and a local broker password:

```bash
export PICKUP_RABBITMQ_PASSWORD="$(openssl rand -hex 24)"
docker compose -f compose.yaml -f compose.pickup.yaml up --build -d --wait
python3 scripts/demo-local.py --pickup
docker compose -f compose.yaml -f compose.pickup.yaml down
```

The demo checks that only an admin can mark an item ready, retries create one alert, and only the reservation's customer can read the receipt. The test suite also stops the broker during publication, verifies the outbox remains pending, restarts delivery, replays a message, and checks bounded retries and dead lettering. The database volume is retained by the `down` command. See [pickup design and failure cases](docs/pickup-notifications.md).
