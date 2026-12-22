# Tomato Live design

```mermaid
flowchart TD
  Client[Customer and restaurant] --> API[Spring MVC]
  Provider[Mock payment] --> Signature[HMAC verification]
  Signature --> SQL[(SQLite WAL)]
  API --> SQL
  Rider[Rider] --> Riders[Location and offers]
  Riders --> Geo[R*Tree]
  Riders --> SQL
  SQL --> Queue[Due jobs]
  Queue --> Worker[Scheduled worker]
  Geo --> Worker
  Worker --> SQL
  API --> SSE[After-commit SSE]
  Riders --> SSE
  SSE --> Client
  Client --> Support[Intent classifier and tools]
  Support --> SQL
```

## Data and guarantees

| Table | Key and role |
|---|---|
| actors | Integer n for spatial indexing, public UUID, role, capacity, latest coordinates and receipt time |
| geo | One rectangle per rider indexed by n |
| orders | Customer, restaurant, optional rider, total, destination, status, paid, timestamps, normalized payload and unique customer/key pair |
| payments | Event primary key and unique order ID prevent a second effect |
| jobs | Primary key order_id, indexed due time, survives a restart with persistent storage |
| offers | Expiry, rider, state and order. A partial unique index permits only one open or won offer per order |

Times in storage are Unix milliseconds. The webhook timestamp and public offer expiry use Unix seconds.

### Walkthrough

1. Orders.create verifies the JWT and binds checkout retries to the same customer. Payment verification uses the original bytes. Payment receipt and the paid flag commit atomically. ACCEPTED requires a paid order and the owning restaurant.
2. READY and job creation commit together. The HTTP handler never searches for a rider. Dispatch.drain polls every 100 ms after each batch. Each job has its own immediate transaction. If no rider is available it retries after one second.
3. Dispatch.nearest filters an indexed bounding box by exact Haversine distance, last ping and remaining capacity. It prefers fewer prior attempts for this order, then shorter distance. An open unexpired offer consumes one slot. This prevents a burst of orders promising the same slot.
4. At acceptance the server checks the deadline again. Even if timeout cleanup runs late, the old rider receives 409. A conditional update checks READY, rider_id IS NULL, freshness and remaining capacity. The winner, offer state and job deletion commit together. Another acceptance sees a closed offer. Cancellation invalidates open offers. Delivery and cancellation free a slot because neither status counts as active.
5. Each location ping updates one row and one R*Tree point. At five seconds per rider, 100 riders average 20 pings per second. Riders silent for 60 seconds drop out of selection. A stale assigned rider keeps the job, with last-known coordinates flagged offline and ETA withheld.
6. Tracking captures a snapshot inside the writing transaction and publishes after commit. Each subscription has a virtual thread and a bounded 32-message queue. Slow readers lose the oldest snapshot. A refresh every ten seconds detects silence. Reconnect fetches current state. ETA uses straight-line distance at 20 km/h and two minutes for handoff before pickup.
7. Intent uses multinomial Naive Bayes over short labeled phrases. Support invokes get_order_status and classify_delay locally. The response uses stored facts, with UNKNOWN when no cause is recorded. Restaurant pending means over 15 minutes in a paid pre-ready state. The classifier has limited vocabulary and never determines order status.

### Boundaries

One Spring Boot process, one pooled connection and short transactions serialize database access. This makes contention easy to explain but limits throughput. SSE listeners and the rate limiter live in memory. Multiple replicas would require shared event distribution and rate limits, plus row-level transactional locking or equivalent guarantees. For greater scale consider PostgreSQL/PostGIS, a transactional outbox and partitioned ingestion. The current project simulates payment and client pricing. Real commerce also needs catalog prices, identity onboarding, refunds, privacy retention and abuse controls.
