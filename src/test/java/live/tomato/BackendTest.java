package live.tomato;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "tomato.eval=true",
      "tomato.jwt=${random.uuid}",
      "tomato.webhook=test-only",
      "spring.datasource.url=jdbc:sqlite::memory:?foreign_keys=on&transaction_mode=IMMEDIATE"
    })
class BackendTest {
  @LocalServerPort int port;
  @Autowired ObjectMapper json;
  @Autowired Store db;

  @org.springframework.beans.factory.annotation.Value("${tomato.webhook}")
  String secret;

  final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  JsonNode customer, shop, rider, other;

  @BeforeEach
  void setup() throws Exception {
    for (String table : List.of("jobs", "offers", "payments", "orders", "geo", "actors"))
      db.update("DELETE FROM " + table);
    var a = seed(2, 1);
    customer = a.at("/customers/0");
    shop = a.at("/restaurants/0");
    rider = a.at("/riders/0");
    other = a.at("/riders/1");
    send(other, "riders/" + id(other) + "/location", Map.of("lat", 18.02, "lng", 73), 200);
  }

  JsonNode seed(int riders, int capacity) throws Exception {
    return send(
        null,
        "eval/actors",
        Map.of(
            "riders",
            riders,
            "restaurants",
            1,
            "customers",
            2,
            "near",
            Map.of("lat", 18, "lng", 73),
            "rider_capacity",
            capacity),
        200);
  }

  static String id(JsonNode actor) {
    return actor.path("id").asText();
  }

  HttpRequest.Builder request(JsonNode actor, String path) {
    var b =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + path))
            .timeout(Duration.ofSeconds(20));
    if (actor != null) b.header("Authorization", "Bearer " + actor.path("token").asText());
    return b;
  }

  JsonNode send(JsonNode actor, String path, Object body, int code, String... headers)
      throws Exception {
    var req = request(actor, path).header("Content-Type", "application/json");
    if (headers.length > 0) req.headers(headers);
    if (body != null)
      req.POST(
          HttpRequest.BodyPublishers.ofByteArray(
              body instanceof byte[] raw ? raw : json.writeValueAsBytes(body)));
    var response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(code, response.statusCode(), path + " " + response.body());
    return json.readTree(response.body());
  }

  String place(String key) throws Exception {
    return id(
        send(
            customer,
            "orders",
            Map.of(
                "restaurant_id",
                id(shop),
                "total",
                100,
                "delivery_location",
                Map.of("lat", 18.01, "lng", 73)),
            201,
            "Idempotency-Key",
            key));
  }

  void pay(String oid, String event, int code) throws Exception {
    byte[] raw = paymentBody(oid, event, 100);
    send(null, "payments/webhook", raw, code, "X-Signature", sign(raw, Instant.now()));
  }

  private byte[] paymentBody(String oid, String event, long amount) throws Exception {
    return json.writeValueAsBytes(
        Map.of(
            "id", event,
            "type", "payment.succeeded",
            "data", Map.of("order_id", oid, "amount", amount)));
  }

  private String sign(byte[] raw, Instant time) throws Exception {
    String t = Long.toString(time.getEpochSecond());
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
    mac.update((t + ".").getBytes(UTF_8));
    return "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal(raw));
  }

  private void assertPayment(String oid, int paid, String state) throws Exception {
    JsonNode order = send(customer, "orders/" + oid, null, 200);
    assertEquals(paid, order.required("paid").asInt());
    assertEquals(state, order.required("status").asText());
    assertEquals(paid, db.count("SELECT count(*) FROM payments WHERE order_id=?", oid));
  }

  @Test
  void signedBodyMustMatchExactly() throws Exception {
    String oid = place("day2-body");
    byte[] raw = paymentBody(oid, "evt-body", 100);
    String signature = sign(raw, Instant.now());

    // Trailing whitespace keeps the JSON equivalent but changes the signed bytes.
    byte[] changed = Arrays.copyOf(raw, raw.length + 1);
    changed[raw.length] = ' ';
    assertEquals(json.readTree(raw), json.readTree(changed));
    send(null, "payments/webhook", changed, 401, "X-Signature", signature);
    assertPayment(oid, 0, "PLACED");
    status(shop, oid, "ACCEPTED", 409);

    send(null, "payments/webhook", raw, 200, "X-Signature", signature);
    assertPayment(oid, 1, "PLACED");
    send(null, "payments/webhook", raw, 409, "X-Signature", signature);
    assertPayment(oid, 1, "PLACED");
    status(shop, oid, "ACCEPTED", 200);
    assertPayment(oid, 1, "ACCEPTED");
  }

  @Test
  void staleOrWrongAmountDoesNotConsumeEvent() throws Exception {
    String oid = place("day2-amount");
    byte[] raw = paymentBody(oid, "evt-retry", 100);
    String stale = sign(raw, Instant.now().minusSeconds(360));
    send(null, "payments/webhook", raw, 401, "X-Signature", stale);
    assertPayment(oid, 0, "PLACED");

    byte[] wrong = paymentBody(oid, "evt-retry", 99);
    send(null, "payments/webhook", wrong, 409, "X-Signature", sign(wrong, Instant.now()));
    assertPayment(oid, 0, "PLACED");

    pay(oid, "evt-retry", 200);
    assertPayment(oid, 1, "PLACED");
  }

  void status(JsonNode actor, String oid, String state, int code) throws Exception {
    send(actor, "orders/" + oid + "/status", Map.of("status", state), code);
  }

  String ready(String key) throws Exception {
    String oid = place(key);
    pay(oid, key, 200);
    status(shop, oid, "ACCEPTED", 200);
    status(shop, oid, "READY", 200);
    return oid;
  }

  String offer(JsonNode r) throws Exception {
    String path = "riders/" + id(r) + "/offers";
    for (int i = 0; i < 60; i++) {
      var offers = send(r, path, null, 200).get("offers");
      if (!offers.isEmpty()) return path + "/" + offers.get(0).get("offer_id").asText() + "/accept";
      Thread.sleep(50);
    }
    throw new AssertionError("No offer");
  }

  @Test
  void supportIntents() {
    assertEquals(Intent.DELAY, Intent.classify("Why is it late?"));
    assertEquals(Intent.STATUS, Intent.classify("Where is my order?"));
  }

  @Test
  void offlineAndCancellation() throws Exception {
    String oid = ready("cancel");
    String first = offer(rider);
    status(shop, oid, "CANCELLED", 200);
    send(rider, first, Map.of(), 409);
    assertEquals(0, db.count("SELECT count(*) FROM jobs"));
    db.update("UPDATE actors SET seen=? WHERE id=?", Store.now() - 61000, id(rider));
    String second = ready("offline");
    assertEquals(second, id(send(other, offer(other), Map.of(), 200)));
  }

  @Test
  void paymentAndIdempotency() throws Exception {
    String oid = place("a");
    assertEquals(oid, place("a"));
    status(shop, oid, "ACCEPTED", 409);
    send(null, "payments/webhook", Map.of(), 401, "X-Signature", "forged");
    pay(oid, "first", 200);
    pay(oid, "first", 409);
    pay(place("b"), "first", 409);
    status(shop, oid, "READY", 409);
    status(customer, oid, "ACCEPTED", 403);
    status(shop, oid, "ACCEPTED", 200);
    status(customer, oid, "CANCELLED", 200);
    status(shop, oid, "READY", 409);
  }

  @Test
  @Timeout(20)
  void twoReadyOrdersCompeteForOneSlot() throws Exception {
    // Only one capacity-one rider is in the five-kilometre search radius.
    String otherLocation = "riders/" + id(other) + "/location";
    send(other, otherLocation, Map.of("lat", 18.10, "lng", 73), 200);
    var orders = List.of(place("slot-a"), place("slot-b"));
    for (String oid : orders) {
      pay(oid, oid, 200);
      status(shop, oid, "ACCEPTED", 200);
    }

    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks = new ArrayList<Future<Void>>();
      for (String oid : orders) {
        tasks.add(pool.submit(() -> {
          gate.await(5, TimeUnit.SECONDS);
          status(shop, oid, "READY", 200);
          return null;
        }));
      }
      for (var task : tasks) task.get(10, TimeUnit.SECONDS);
    }

    // Wait until both jobs have been examined, including the one with no free slot.
    awaitCount(2, "SELECT count(*) FROM jobs WHERE due>?", Store.now());
    String first = offer(rider);
    assertEquals(1, db.count("SELECT count(*) FROM offers WHERE state='open'"));
    String winner = id(send(rider, first, Map.of(), 200));
    String waiting = orders.get(0).equals(winner) ? orders.get(1) : orders.get(0);
    assertTrue(orders.contains(winner));
    assertEquals(1, db.count("SELECT count(*) FROM jobs WHERE order_id=?", waiting));
    assertNull(db.order(waiting).get("rider_id"));

    // Once the other rider moves within range, the waiting job can be dispatched.
    send(other, otherLocation, Map.of("lat", 18.01, "lng", 73), 200);
    assertEquals(waiting, id(send(other, offer(other), Map.of(), 200)));
    assertEquals(2, db.count("SELECT count(DISTINCT rider_id) FROM orders"));
    assertEquals(0, db.count("SELECT count(*) FROM jobs"));
  }

  @Test
  void failedAssignmentRollsBackOfferClaim() throws Exception {
    String oid = ready("rollback");
    String path = offer(rider);
    db.update("UPDATE actors SET seen=? WHERE id=?", Store.now() - 61000, id(rider));
    send(rider, path, Map.of(), 409);
    assertNull(db.order(oid).get("rider_id"));
    assertEquals(1, db.count("SELECT count(*) FROM offers WHERE order_id=? AND state='open'", oid));
    assertEquals(1, db.count("SELECT count(*) FROM jobs WHERE order_id=?", oid));

    send(rider, "riders/" + id(rider) + "/location", Map.of("lat", 18, "lng", 73), 200);
    assertEquals(oid, id(send(rider, path, Map.of(), 200)));
    send(rider, path, Map.of(), 409);
  }

  @Test
  void workerHandlesEarlyAndRepeatedJobs() throws Exception {
    String oid = ready("retry");
    String path = offer(rider);
    db.update("UPDATE jobs SET due=0 WHERE order_id=?", oid);
    awaitCount(1, "SELECT count(*) FROM jobs j JOIN offers o ON o.order_id=j.order_id "
        + "WHERE j.order_id=? AND j.due=o.expires AND o.state='open'", oid);
    assertEquals(oid, id(send(rider, path, Map.of(), 200)));
    db.update("INSERT INTO jobs(order_id,due) VALUES(?,0)", oid);
    awaitCount(0, "SELECT count(*) FROM jobs WHERE order_id=?", oid);
    assertEquals(1, db.count("SELECT count(*) FROM offers WHERE order_id=?", oid));
    assertEquals(id(rider), db.order(oid).get("rider_id"));
  }

  private void awaitCount(long expected, String query, Object... args) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      if (db.count(query, args) == expected) return;
      Thread.sleep(25);
    }
    assertEquals(expected, db.count(query, args), query);
  }

  @Test
  void parallelAccepts() throws Exception {
    for (int i = 0; i < 4; i++) ready("k" + i);
    String a = offer(rider), b = offer(other);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> responses = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        var req =
            request(i % 2 == 0 ? rider : other, i % 2 == 0 ? a : b)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        responses.add(
            pool.submit(
                () -> client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode()));
      }
      int wins = 0;
      for (var f : responses) {
        int status = f.get();
        if (status == 200) wins++;
        else assertEquals(409, status);
      }
      assertEquals(2, wins);
    }
    assertEquals(
        2, db.count("SELECT count(DISTINCT rider_id) FROM orders WHERE rider_id IS NOT NULL"));
    assertEquals(2, db.count("SELECT count(*) FROM jobs"));
  }

  @Test
  void expiry() throws Exception {
    String oid = ready("expiry");
    String first = offer(rider);
    db.update("UPDATE offers SET expires=0");
    send(rider, first, Map.of(), 409);
    db.update("UPDATE jobs SET due=0");
    assertEquals(oid, id(send(other, offer(other), Map.of(), 200)));
  }

  @Test
  @Timeout(30)
  void tracking() throws Exception {
    String oid = ready("sse");
    var q = Map.of("order_id", oid, "question", "why is it late?");
    send(other, "support/ask", q, 403);
    assertEquals(
        "AWAITING_RIDER", send(customer, "support/ask", q, 200).get("delay_reason").asText());
    var res =
        client.send(
            request(customer, "orders/" + oid + "/track").GET().build(),
            HttpResponse.BodyHandlers.ofLines());
    assertEquals(200, res.statusCode());
    try (var lines = res.body()) {
      var data = lines.filter(s -> s.startsWith("data:")).map(s -> s.substring(5)).iterator();
      assertEquals("READY", json.readTree(data.next()).get("status").asText());
      send(rider, offer(rider), Map.of(), 200);
      assertEquals(id(rider), json.readTree(data.next()).get("rider_id").asText());
      status(rider, oid, "PICKED_UP", 200);
      int eta = json.readTree(data.next()).get("eta_seconds").asInt();
      send(rider, "riders/" + id(rider) + "/location", Map.of("lat", 18.009, "lng", 73), 200);
      assertTrue(json.readTree(data.next()).get("eta_seconds").asInt() < eta);
      status(rider, oid, "DELIVERED", 200);
      assertEquals("DELIVERED", json.readTree(data.next()).get("status").asText());
    }
  }

  @Test
  void refreshTracksTheExactOfflineBoundary() {
    Map<String, Object> data = Map.of("tracking_state", "LIVE", "location", Map.of("seen", 1000L));
    assertEquals(10_000, Tracking.nextRefreshMs(data, 1000));
    assertEquals(1, Tracking.nextRefreshMs(data, 60_999));
    assertEquals(0, Tracking.nextRefreshMs(data, 61_000));
    assertEquals(10_000, Tracking.nextRefreshMs(Map.of("tracking_state", "STALE"), 61_000));
  }

  @Test
  @Timeout(25)
  void silentRiderAndRecoveryOnOneStream() throws Exception {
    String oid = ready("live-recovery");
    send(rider, offer(rider), Map.of(), 200);
    status(rider, oid, "PICKED_UP", 200);
    String path = "orders/" + oid;
    var question = Map.of("order_id", oid, "question", "Why is it late?");

    // Start 57 seconds into a silence. No sleep or fake event triggers the transition.
    db.update("UPDATE actors SET seen=? WHERE id=?", Store.now() - 57_000, id(rider));
    var response = client.send(request(customer, path + "/track").GET().build(),
            HttpResponse.BodyHandlers.ofLines());
    assertEquals(200, response.statusCode());
    try (var lines = response.body()) {
      assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
      assertEquals("no", response.headers().firstValue("X-Accel-Buffering").orElse(""));
      var frames = lines.filter(s -> s.startsWith("data:")).map(s -> s.substring(5)).iterator();
      var live = json.readTree(frames.next());
      assertEquals("LIVE", live.required("tracking_state").asText());
      assertTrue(live.required("eta_seconds").isNumber());

      var stale = json.readTree(frames.next());
      assertEquals("STALE", stale.required("tracking_state").asText());
      assertFalse(stale.at("/location/online").asBoolean(true));
      assertTrue(stale.at("/location/age_seconds").asLong() >= 60);
      assertTrue(stale.required("eta_seconds").isNull());
      assertEquals("PICKED_UP", stale.required("status").asText());
      assertEquals(id(rider), stale.required("rider_id").asText());
      var support = send(customer, "support/ask", question, 200);
      assertEquals("STALE_LOCATION", support.required("delay_reason").asText());
      assertEquals("STALE", support.required("tracking_state").asText());
      assertTrue(support.required("eta_seconds").isNull());
      assertTrue(support.required("answer").asText().contains("unconfirmed"));
      assertFalse(support.required("answer").asText().contains("Last rider position"));

      send(rider, "riders/" + id(rider) + "/location", Map.of("lat", 18.009, "lng", 73), 200);
      var recovered = json.readTree(frames.next());
      assertEquals("LIVE", recovered.required("tracking_state").asText());
      assertTrue(recovered.required("eta_seconds").isNumber());
      assertTrue(recovered.get("eta_seconds").asInt() < live.get("eta_seconds").asInt());
      var current = send(customer, path, null, 200);
      var answer = send(customer, "support/ask", question, 200);
      assertEquals("UNKNOWN", answer.required("delay_reason").asText());
      assertEquals(recovered.get("eta_seconds"), current.get("eta_seconds"));
      assertEquals(current.get("eta_seconds"), answer.get("eta_seconds"));

      status(rider, oid, "DELIVERED", 200);
      var end = json.readTree(frames.next());
      assertEquals("INACTIVE", end.required("tracking_state").asText());
      assertTrue(end.required("location").isNull());
      assertTrue(end.required("eta_seconds").isNull());
      assertFalse(frames.hasNext());
    }
  }

  @Test
  void anotherCustomerCannotReadLiveOrder() throws Exception {
    String oid = ready("private-stream");
    send(rider, offer(rider), Map.of(), 200);
    var stranger = seed(0, 1).at("/customers/0");
    send(stranger, "orders/" + oid, null, 403);
    send(stranger, "orders/" + oid + "/track", null, 403);
    send(stranger, "support/ask",
        Map.of("order_id", oid, "question", "Where is my order?"), 403);
  }

  @Test
  void openApi() throws Exception {
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/openapi.json"))
            .GET()
            .build();
    var spec = json.readTree(client.send(req, HttpResponse.BodyHandlers.ofString()).body());
    assertTrue(spec.at("/components/schemas/Create/properties").has("restaurant_id"));
    assertTrue(spec.at("/components/schemas/Seed/properties").has("rider_capacity"));
  }

  // Reconcile HTTP responses with committed records on this isolated test database.
  private void verifyCompletedBatch(int count) {
    assertEquals(count, db.count("SELECT count(*) FROM orders"));
    assertEquals(count, db.count("SELECT count(*) FROM offers WHERE state='won'"));
    assertEquals(
        count,
        db.count(
            """
            SELECT count(DISTINCT o.id) FROM orders o
            JOIN payments p ON p.order_id=o.id
            JOIN offers f ON f.order_id=o.id AND f.rider_id=o.rider_id
            WHERE o.status='DELIVERED' AND o.paid=1 AND f.state='won'
            """),
        "Each delivered order must have a payment and a matching winning rider");
    assertEquals(0, db.count("SELECT count(*) FROM jobs"), "Dispatch jobs remain");
    assertEquals(0, db.count("SELECT count(*) FROM offers WHERE state='open'"), "Open offers remain");
  }

  @Test
  void deliveryReleasesLastSlotAndDrainsQueue() throws Exception {
    // One rider in range, capacity one. The other rider is outside the radius.
    send(other, "riders/" + id(other) + "/location", Map.of("lat", 18.1, "lng", 73), 200);
    String first = ready("finish-first");
    assertEquals(first, id(send(rider, offer(rider), Map.of(), 200)));
    status(rider, first, "PICKED_UP", 200);
    String second = ready("finish-second");
    awaitCount(1, "SELECT count(*) FROM jobs WHERE order_id=? AND due>?", second, Store.now());
    assertEquals(0, db.count("SELECT count(*) FROM offers WHERE order_id=?", second));
    status(rider, first, "DELIVERED", 200);
    assertEquals(second, id(send(rider, offer(rider), Map.of(), 200)));
    status(rider, second, "PICKED_UP", 200);
    status(rider, second, "DELIVERED", 200);
    verifyCompletedBatch(2);
  }

  @Test
  @Timeout(125)
  @org.junit.jupiter.api.condition.EnabledIfSystemProperty(
      named = "orders",
      matches = "[1-9][0-9]*")
  void simulate() throws Exception {
    int count = Integer.getInteger("orders", 200);
    long start = System.nanoTime();
    db.update("UPDATE actors SET seen=0");
    var riders = seed(100, 2).get("riders");
    var winners = ConcurrentHashMap.<String>newKeySet();
    var delivered = ConcurrentHashMap.<String>newKeySet();
    var finish = new java.util.concurrent.atomic.AtomicBoolean();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var workers = new ArrayList<Future<?>>();
      for (var r : riders) {
        int index = workers.size();
        workers.add(
            pool.submit(
                () -> {
                  String path = "riders/" + id(r);
                  long last = 0;
                  while (!finish.get() && delivered.size() < count) {
                    long now = System.currentTimeMillis();
                    if (now - last >= 5000) {
                      send(
                          r,
                          path + "/location",
                          Map.of(
                              "lat",
                              18 + index / 10000.0,
                              "lng",
                              73 + (System.nanoTime() - start) / 1e13),
                          200);
                      last = now;
                    }
                    var batch = new ArrayList<String>();
                    for (var offer : send(r, path + "/offers", null, 200).get("offers")) {
                      String uri = path + "/offers/" + offer.get("offer_id").asText() + "/accept";
                      var win = send(r, uri, Map.of(), 200);
                      assertEquals(id(r), win.get("rider_id").asText());
                      assertTrue(winners.add(id(win)), "Duplicate assignment");
                      batch.add(id(win));
                    }
                    assertTrue(batch.size() <= r.required("capacity").asInt());
                    for (var oid : batch) status(r, oid, "PICKED_UP", 200);
                    if (!batch.isEmpty()) Thread.sleep(1000);
                    for (var oid : batch) {
                      status(r, oid, "DELIVERED", 200);
                      delivered.add(oid);
                    }
                    Thread.sleep(500);
                  }
                  return null;
                }));
      }
      try {
        var jobs = new ArrayList<Future<String>>();
        var slots = new Semaphore(20);
        for (int i = 0; i < count; i++) {
          String key = "order-" + i;
          jobs.add(
              pool.submit(
                  () -> {
                    slots.acquire();
                    try {
                      return ready(key);
                    } finally {
                      slots.release();
                    }
                  }));
        }
        for (var job : jobs) job.get();
        while (delivered.size() < count && System.nanoTime() - start < 120_000_000_000L) {
          for (var worker : workers) if (worker.isDone()) worker.get();
          Thread.sleep(100);
        }
      } finally {
        finish.set(true);
      }
      for (var worker : workers) worker.get();
      assertEquals(count, delivered.size());
      assertEquals(winners, delivered);
      verifyCompletedBatch(count);
      double seconds = (System.nanoTime() - start) / 1e9;
      assertTrue(seconds <= 120, "Exceeded two minutes including final checks");
      System.out.printf(
          "Verified %d deliveries, 100 riders, zero pending jobs or open offers in %.2f s%n",
          count, seconds);
    }
  }
}
