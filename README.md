# Tomato Live • Java dispatch backend

[Live API](https://tomato-live-java.onrender.com/) · [Swagger UI](https://tomato-live-java.onrender.com/docs) · [Health](https://tomato-live-java.onrender.com/health)

This is an evaluation deployment. Use only synthetic data. The free instance can sleep, and its SQLite data can disappear on restart or redeploy. Allow time for the first request. Never include JWTs or secrets in public issues.

How do you keep a rider's last slot from being promised twice? Tomato Live models a checkout, payment, restaurant, timed rider offers and customer tracking. It uses Java 21, Spring Boot Web, Bean Validation, Spring JDBC, SQLite R*Tree, JWT, SSE and JUnit 5. All application code and load tests are Java. See [design](ARCHITECTURE.md) and [five days of practice](FIVE_DAYS.md).

## IntelliJ quick start

Follow [START-HERE.txt](START-HERE.txt). The LocalTomato launcher runs on 127.0.0.1 with temporary secrets and evaluation enabled. Use the normal entry point for deployment.

## Run on Windows with standalone Maven

Install JDK 21 and Maven 3.9. Open the project folder containing pom.xml in IntelliJ IDEA or VS Code. Run these commands in PowerShell.

```powershell
java -version
mvn -version
.\run.ps1
```

The launcher generates temporary keys, enables test actors, runs the tests and starts the API on loopback. Alternatively run the following commands manually. Keep the keys in your terminal environment. A new signing key invalidates old tokens.

```powershell
$env:JWT_SECRET = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$env:WEBHOOK_SECRET = [guid]::NewGuid().ToString('N')
$env:ENABLE_EVAL = 'true'
mvn package
java -jar target/tomato-live-1.0.0.jar --server.address=127.0.0.1
```

On Linux or macOS use the same Maven and Java commands after setting environment variables.

```sh
export JWT_SECRET=$(openssl rand -hex 32)
export WEBHOOK_SECRET=$(openssl rand -hex 32)
export ENABLE_EVAL=true
mvn package
java -jar target/tomato-live-1.0.0.jar --server.address=127.0.0.1
```

Open [Swagger UI](http://localhost:8080/docs), [OpenAPI JSON](http://localhost:8080/openapi.json) or [health](http://localhost:8080/health). The server reads environment variables directly. The .env.example file documents their names.

## Integration tests and simulator

```sh
mvn test
mvn test -Dorders=200
mvn test -Dorders=300
```

The simulator is an opt-in JUnit test in BackendTest.java. It starts a real HTTP server on a random port with isolated in-memory SQLite, sends location updates for 100 virtual riders every five seconds, places orders concurrently, signs payments, collects offers, picks up and delivers in batches of up to two. It checks unique winners, rider identity and completed deliveries. It times out if work remains after two minutes. The ordinary test run skips this load scenario.

## Test logins

POST /api/eval/actors when ENABLE_EVAL=true. This public endpoint is for temporary evaluation data only.

```json
{"riders":2,"restaurants":1,"customers":1,"near":{"lat":18.52,"lng":73.85},"rider_capacity":2}
```

Use the returned token for each actor in Swagger Authorize. HTTP requests use Authorization with the value Bearer followed by a space and that token. There are no fixed user passwords. To issue a 24-hour operator token locally, run `java -jar target/tomato-live-1.0.0.jar --admin-token` with the same JWT_SECRET as the server. Do not share tokens or put them in screenshots.

## API walkthrough

| Step | Request | Who and what |
|---|---|---|
| 1 | POST /api/orders | Customer sends Idempotency-Key and the body below. Identical retries return the same order. A changed payload with that key returns 409. |
| 2 | POST /api/payments/webhook | Provider sends the signed event below. This marks the order paid. |
| 3 | POST /api/orders/{id}/status | Owning restaurant sends {"status":"ACCEPTED"} followed by READY. |
| 4 | POST /api/riders/{id}/location | Rider sends {"lat":18.52,"lng":73.85} every 5 seconds. Seeding counts as one ping. |
| 5 | GET /api/riders/{id}/offers | Rider receives offers containing offer_id and order_id. |
| 6 | POST /api/riders/{id}/offers/{offerId}/accept | Rider sends an empty POST within 30 seconds. The order remains READY with rider_id set. |
| 7 | GET /api/orders/{id}/track | Customer or admin receives SSE data frames with status, location and eta_seconds. Use an HTTP client with streaming and a bearer header. |
| 8 | POST /api/orders/{id}/status | Assigned rider sends PICKED_UP then DELIVERED. |
| 9 | GET /api/orders/{id} | Customer, owning restaurant, assigned rider or admin can read the snapshot. |
| 10 | POST /api/support/ask | Customer or admin sends {"order_id":"...","question":"Why is it late?"}. The response includes answer, status, ETA, tools and a delay_reason for operations. |

```json
{"restaurant_id":"replace-with-restaurant-id","items":[{"price":125,"quantity":2}],"delivery_location":{"lat":18.53,"lng":73.86}}
```

Amounts are positive integer minor units. A total may replace items. The server checks both agree if provided. The destination defaults to the customer's seed point. A customer can cancel PLACED or ACCEPTED. The owning restaurant and admin may also cancel READY. Use CANCELLED. No cancellation after pickup. Errors use {"error":{"code":409,"message":"Offer closed"}}.

The mock provider sends {"id":"unique-id","type":"payment.succeeded","data":{"order_id":"...","amount":250}}. Compute HMAC-SHA256 with WEBHOOK_SECRET over the Unix timestamp in seconds, a period and the original body bytes. Send X-Signature with value t=&lt;seconds&gt;,v1=&lt;hex&gt;. BackendTest.pay demonstrates signing. Invalid signatures or timestamps beyond five minutes return 401. Replay and mismatched amounts return 409. For a complete automated order run `mvn test "-Dtest=BackendTest#tracking"`.

## Hosting and submission

Run `docker build -t tomato-live-java .` and `docker run --rm -p 8080:8080 -v tomato-data:/data -e JWT_SECRET -e WEBHOOK_SECRET -e ENABLE_EVAL tomato-live-java` with the variables exported. Deploy one always-on container with a writable persistent disk mounted at /data, DB_PATH=/data/tomato.db, HTTPS, unbuffered SSE and health path /health. PORT defaults to 8080. Use a fresh private JWT_SECRET and set WEBHOOK_SECRET in the host secret settings to the evaluator value from the brief. Enable evaluation only for testing. Verify /docs and the public GitHub repository in an incognito window. Disable evaluation and rotate keys afterwards.

Implemented core routes, async dispatch, the payment gate, tracking, local statistical support and ops labels, concurrency tests, simulation and a 120-pings-per-minute rider limit. Supports multiple simultaneous jobs within capacity. Route optimization and surge assignment remain open. The Java API runs in Docker on Render. Public checks below cover a single synthetic delivery. Load tests run separately against an isolated local server.

## Release checks • December 26, 2026

- The hosted API accepted a mock signed payment, rejected its replay, and prevented restaurant acceptance before payment.
- A second live test used one simulated rider and one customer. SSE reported READY with a 320-second estimate, PICKED_UP with 200 seconds, then 20 seconds after movement. The support endpoint returned the same 20-second estimate. DELIVERED cleared tracking and ETA.
- The simulator now checks the database for one matching winning rider and payment per delivered order, no pending jobs and no open offers. A separate integration test checks that completing a delivery releases the rider's last slot.
- For an always-on deployment, use a writable persistent volume at /data and one application instance. Hosted load capacity and restart durability have not been verified.

## AI usage log

December 23, 2026 — OpenAI Codex helped port the earlier prototype to Java, implement the JDBC transactions and local classifier, generate tests and documentation, and run local checks. The runtime uses a small in-process classifier with fixed examples and authorized fact lookups.

December 23–26, 2026 — Codex assisted with payment validation tests, conditional offer acceptance, dispatch retries, offline tracking, support responses and delivery reconciliation. It also ran local simulations and tested synthetic requests on Render. The repository records the changes for review. No customer data is required.

## Earlier local validation

The Java 21 Maven package run with -Dorders=300 passed eight JUnit tests with no failures, errors or skips. The Java simulator completed 300 orders with 100 riders in 6.89 seconds using in-memory SQLite. A separate HTTP run against the packaged JAR with file-backed SQLite completed 300 simulated deliveries with 100 riders in 39.18 seconds. Observed peak batch size was two, with no duplicate assignments detected. The latter test used the earlier external simulator for compatibility. These workloads use different clients and databases. Neither measures production performance. The build environment used Java 21 source and target compiler settings because its runtime lacked release metadata.
