#!/usr/bin/env python3
"""Verify the running local workflow using credentials from the private .env file."""
import base64
from concurrent.futures import ThreadPoolExecutor
import http.client
import json
import os
import sys
import time
import uuid
from pathlib import Path
from threading import Barrier


def main():
    pickup_demo = "--pickup" in sys.argv[1:]
    if any(argument != "--pickup" for argument in sys.argv[1:]):
        raise SystemExit("Usage: python3 scripts/demo-local.py [--pickup]")
    port = int(os.getenv("INVENTORY_DEMO_PORT", "8080"))
    config = {}
    env_file = Path(os.getenv("INVENTORY_DEMO_ENV_FILE", Path(__file__).resolve().parents[1] / ".env"))
    for line in env_file.read_text().splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            config[key] = value
    if os.getenv("APP_AUTH_OTHER_PASSWORD"):
        config["APP_AUTH_OTHER_PASSWORD"] = os.environ["APP_AUTH_OTHER_PASSWORD"]
    if not config.get("APP_AUTH_OTHER_PASSWORD"):
        raise RuntimeError("Set APP_AUTH_OTHER_PASSWORD in .env to run the two-shopper demo")

    def request(method, path, account=None, body=None, expected=200, key=None, include_status=False):
        headers = {"Content-Type": "application/json"}
        if key is not None:
            headers["Idempotency-Key"] = key
        if account:
            password = config[f"APP_AUTH_{account.upper()}_PASSWORD"]
            headers["Authorization"] = "Basic " + base64.b64encode(f"{account}:{password}".encode()).decode()
        # Credentials from this file are only ever sent to the loopback service.
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        try:
            connection.request(method, path, json.dumps(body) if body is not None else None, headers)
            response = connection.getresponse()
            payload = response.read()
            allowed = expected if isinstance(expected, tuple) else (expected,)
            if response.status not in allowed:
                raise RuntimeError(f"{method} {path}: expected {expected}, received {response.status}")
            result = json.loads(payload)
            return (response.status, result) if include_status else result
        finally:
            connection.close()

    assert request("GET", "/actuator/health/readiness")["status"] == "UP"
    request("GET", "/api/v1/products", expected=401)
    product = request("POST", "/api/v1/products", "admin", {
        "sku": "CAMPUS-" + uuid.uuid4().hex[:12].upper(),
        "name": "Campus store notebook", "initialQuantity": 7,
    }, expected=201)
    key = str(uuid.uuid4())
    reservation_body = {"productId": product["id"], "quantity": 3}
    reservation = request("POST", "/api/v1/reservations", "customer", reservation_body, expected=201, key=key)
    assert request("POST", "/api/v1/reservations", "customer", reservation_body, key=key) == reservation
    request("POST", "/api/v1/reservations", "customer", {**reservation_body, "quantity": 4}, expected=409, key=key)
    product_path = "/api/v1/products/" + product["id"]
    assert request("GET", product_path, "customer")["availableQuantity"] == 4
    cancel_path = "/api/v1/reservations/" + reservation["id"] + "/cancel"
    cancelled = request("POST", cancel_path, "customer", {})
    assert cancelled["status"] == "CANCELLED"
    assert request("POST", cancel_path, "customer", {}) == cancelled
    assert request("POST", "/api/v1/reservations", "customer", reservation_body, key=key) == cancelled
    assert request("GET", product_path, "customer")["availableQuantity"] == 7

    last_item = request("POST", "/api/v1/products", "admin", {
        "sku": "PICKUP-" + uuid.uuid4().hex[:12].upper(),
        "name": "Campus store USB-C adapter", "initialQuantity": 1,
    }, expected=201)
    race_body = {"productId": last_item["id"], "quantity": 1}
    start = Barrier(2)

    def reserve_last_item(account):
        start.wait(timeout=10)
        return account, request("POST", "/api/v1/reservations", account, race_body,
                                expected=(201, 409), include_status=True)

    with ThreadPoolExecutor(max_workers=2) as workers:
        outcomes = list(workers.map(reserve_last_item, ("customer", "other")))
    winners = [(account, payload) for account, (status, payload) in outcomes if status == 201]
    assert len(winners) == 1 and sorted(status for _, (status, _) in outcomes) == [201, 409]
    winner_account, winning_reservation = winners[0]
    assert request("GET", "/api/v1/products/" + last_item["id"], "customer")["availableQuantity"] == 0
    records = [item for account in ("customer", "other")
               for item in request("GET", "/api/v1/reservations?page=0&size=100", account)["items"]
               if item["productId"] == last_item["id"]]
    assert len(records) == 1 and records[0]["id"] == winning_reservation["id"]
    losing_account = "other" if winner_account == "customer" else "customer"
    assert request("POST", "/api/v1/reservations/" + winning_reservation["id"] + "/cancel",
                   losing_account, {}, expected=404)["status"] == 404
    assert request("POST", "/api/v1/reservations/" + winning_reservation["id"] + "/cancel",
                   winner_account, {})["status"] == "CANCELLED"
    assert request("GET", "/api/v1/products/" + last_item["id"], "customer")["availableQuantity"] == 1

    if pickup_demo:
        pickup_product = request("POST", "/api/v1/products", "admin", {
            "sku": "READY-" + uuid.uuid4().hex[:12].upper(),
            "name": "Campus store pickup folder", "initialQuantity": 1,
        }, expected=201)
        pickup_reservation = request("POST", "/api/v1/reservations", "customer", {
            "productId": pickup_product["id"], "quantity": 1,
        }, expected=201)
        pickup_path = "/api/v1/reservations/" + pickup_reservation["id"]
        assert request("POST", pickup_path + "/ready", "customer", {}, expected=403)["status"] == 403
        ready = request("POST", pickup_path + "/ready", "admin", {})
        assert ready["status"] == "READY"
        assert request("POST", pickup_path + "/ready", "admin", {})["readyAt"] == ready["readyAt"]
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            status, receipt = request("GET", pickup_path + "/pickup-receipt", "customer",
                                      expected=(200, 404), include_status=True)
            if status == 200:
                assert receipt["reservationId"] == pickup_reservation["id"]
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("Pickup receipt was not delivered within 20 seconds")
        assert request("GET", pickup_path + "/pickup-receipt", "other", expected=404)["status"] == 404
        print("PASS: pickup ready transition, idempotent alert, and customer-only receipt", receipt["eventId"])

    print("PASS: readiness, authentication, keyed retry/conflict, last-item race (one reservation), ownership, and cancellation")
    print("Demo products:", product["id"], last_item["id"])
    print("Last-item winner:", winner_account, winning_reservation["id"])


if __name__ == "__main__":
    main()
