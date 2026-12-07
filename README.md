# Inventory Cloud Service

A Spring Boot API for tracking stock and reserving it for customers. A reservation reduces available stock. Cancelling it restores the quantity once, even when cancellation requests arrive concurrently.

## How it works

The service uses PostgreSQL row locks and transactions to keep the available stock count consistent across competing requests. A customer can retry a reservation with the same `Idempotency-Key` and request body to recover the original reservation. Reusing the key with a different body returns `409`. Spring Security checks roles and reservation ownership.

A separate Flyway job applies migrations and provisions the restricted database role used by the API. Docker Compose starts those components in order. The production profile uses OIDC JWTs. The Terraform configuration targets AWS, and the operational drills run against disposable containers. See the [architecture](docs/architecture.md) and [operations guide](docs/operations.md).

## Run locally

Install Docker with Compose. Copy [`.env.example`](.env.example) to `.env` and replace all four example passwords with distinct local values. Use 12–72 UTF-8 bytes for the demo account passwords and at least 16 characters for `DATABASE_APP_PASSWORD`.

```bash
docker compose up --build -d --wait
./scripts/smoke.sh
python3 scripts/demo-local.py
```

The Python demo uses the local `admin` and `customer` accounts to create a product, reserve stock, retry the reservation, and cancel it. See the [local API guide](http://localhost:8080) and [OpenAPI spec](http://localhost:8080/openapi.yaml) for endpoints. Stop with `docker compose down`. The database volume is retained.

With Java 21 and Docker running, use `./mvnw -B -ntp verify` to run the test suite against disposable PostgreSQL instances. See [database setup](docs/database.md) for credential rotation and [retry semantics](docs/idempotency.md) for reservation behavior.
