# Inventory Cloud Service

A Spring Boot API for tracking stock and reserving it for customers. A reservation reduces available stock. Cancelling it restores the quantity once, even when cancellation requests arrive concurrently.

## See it run

These are real sessions against the service built from this repository with `mvn -B -ntp -DskipTests package`. The one-shot migration job (`migrate` profile) prepared a PostgreSQL 17 container, then the API ran with the `local` profile, the restricted `inventory_app` login and startup Flyway disabled. For these captures the API listened on port 3401 instead of 8080. `admin.netrc` and `customer.netrc` hold the local demo account passwords so they stay off the command line.

![Creating a product, reserving stock, retrying with the same Idempotency-Key and getting a conflict for a changed body](docs/images/reserve-and-retry.png)

1. **Authentication:** requests without credentials get 401.
2. **First reservation:** reserving 3 units returns 201 with `Idempotency-Replayed: false`.
3. **Retry:** the same key and body return the same reservation with 200 and `Idempotency-Replayed: true`, without reserving stock again.
4. **Changed body:** reusing the key with quantity 4 returns 409.
5. **Stock:** 10 units minus the one reservation of 3 leaves 7 available.

![Eight parallel cancels of one reservation, then twelve parallel one-unit reservations against ten units](docs/images/concurrent-cancel.png)

1. **Concurrent cancels:** eight cancel requests for the same reservation run in parallel and all return 200.
2. **One cancellation:** the reservation is `CANCELLED` with a single `cancelledAt` time.
3. **Stock restored once:** availability goes back to 10, not 10 plus 3 for every cancel.
4. **Competing reservations:** twelve parallel requests for one unit each against 10 units give exactly 10 successes and 2 conflicts, and availability ends at 0.

![The API guide page served at the root of the running service](docs/images/api-guide.png)

1. **Health links:** links to the OpenAPI spec and the health, readiness and liveness endpoints.
2. **Endpoints:** each route with the role it requires.
3. **Guarantees:** stock changes and reservations commit in one transaction, and cancelling restores stock once.
4. **Auth note:** production uses OIDC bearer tokens; the password accounts exist only in the local and test profiles.

![Health probes, metrics access control and the business and HTTP counters after the two sessions above](docs/images/health-and-metrics.png)

1. **Probes:** liveness and readiness both report `UP`.
2. **Protected metrics:** `/actuator/prometheus` refuses anonymous (401) and customer (403) requests.
3. **Business counters:** the eight cancels above counted as 1 cancellation and 7 replayed cancellations.
4. **HTTP counters:** Micrometer records all 8 cancel requests as successful 200 responses.

To reproduce with the default ports, follow the steps below and run the same `curl` commands against `http://localhost:8080`.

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
