package live.tomato;

import static live.tomato.ApiError.check;
import static live.tomato.Store.*;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class Orders {
  private final Store db;
  private final Auth auth;
  private final Tracking tracking;
  private final Support support;
  private final ObjectMapper json;

  Orders(Store db, Auth auth, Tracking tracking, Support support, ObjectMapper json) {
    this.db = db;
    this.auth = auth;
    this.tracking = tracking;
    this.support = support;
    this.json = json;
  }

  record Item(
      @NotNull @Positive @Max(999999999999L) @JsonAlias("unit_price") Long price,
      @Min(1) @Max(1000) @JsonAlias("qty") Integer quantity) {}

  record Create(
      @NotBlank @com.fasterxml.jackson.annotation.JsonProperty("restaurant_id") String restaurantId,
      @com.fasterxml.jackson.annotation.JsonProperty("customer_id") String customerId,
      @Positive @Max(999999999999L) Long total,
      @Size(min = 1, max = 100) List<@NotNull @Valid Item> items,
      @JsonAlias({"delivery", "dropoff"})
          @Valid
          @com.fasterxml.jackson.annotation.JsonProperty("delivery_location")
          Point deliveryLocation) {}

  record Change(@NotBlank String status) {}

  record Question(
      @NotBlank @com.fasterxml.jackson.annotation.JsonProperty("order_id") String orderId,
      @NotBlank @Size(max = 500) @JsonAlias("message") String question) {}

  record Payment(
      @com.fasterxml.jackson.annotation.JsonProperty("order_id") String orderId, long amount) {}

  record Event(String id, String type, Payment data) {}

  @GetMapping({"/", "/health"})
  @SecurityRequirements
  public Object health() {
    return Map.of("ok", db.count("SELECT 1") == 1, "docs", "/docs");
  }

  @PostMapping("/api/orders")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  public Object create(
      @RequestHeader("Idempotency-Key") String key, @RequestBody @Valid Create body)
      throws Exception {
    var user = auth.current();
    String cid = user.id();
    check(
        user.role().equals("customer")
            && (body.customerId() == null || cid.equals(body.customerId())),
        403,
        "Customer only");
    check(!key.isBlank() && key.length() <= 200, 422, "Invalid key");
    long total = Objects.requireNonNullElse(body.total(), 0L);
    if (body.items() != null) {
      long sum =
          body.items().stream()
              .mapToLong(i -> i.price() * Objects.requireNonNullElse(i.quantity(), 1))
              .sum();
      check(total == 0 || total == sum, 422, "Mismatched total");
      total = sum;
    }
    check(total > 0 && total < 1000000000000L, 422, "Invalid total");
    String payload = json.writeValueAsString(body);
    var previous =
        db.rows("SELECT id,payload FROM orders WHERE customer_id=? AND idem=?", cid, key);
    if (!previous.isEmpty()) {
      check(
          payload.equals(previous.getFirst().get("payload")), 409, "Key reused with changed body");
      return tracking.snapshot((String) previous.getFirst().get("id"));
    }
    db.one("SELECT id FROM actors WHERE id=? AND role='restaurant'", body.restaurantId());
    var home = db.one("SELECT lat,lng FROM actors WHERE id=?", cid);
    var p = body.deliveryLocation();
    String oid = id();
    long t = now();
    db.update(
        """
INSERT INTO orders(id,customer_id,restaurant_id,total,lat,lng,status,created,updated,idem,payload)
VALUES(?,?,?,?,?,?,'PLACED',?,?,?,?)
""",
        oid,
        cid,
        body.restaurantId(),
        total,
        p == null ? home.get("lat") : p.lat(),
        p == null ? home.get("lng") : p.lng(),
        t,
        t,
        key,
        payload);
    return tracking.snapshot(oid);
  }

  @GetMapping("/api/orders/{id}")
  @Transactional
  public Object read(@PathVariable String id) {
    auth.current().view(db.order(id), false);
    return tracking.snapshot(id);
  }

  @PostMapping(value = "/api/payments/webhook", consumes = "application/json")
  @SecurityRequirements
  @Transactional
  @io.swagger.v3.oas.annotations.parameters.RequestBody(
      required = true,
      content =
          @io.swagger.v3.oas.annotations.media.Content(
              schema = @io.swagger.v3.oas.annotations.media.Schema(implementation = Event.class)))
  public Object webhook(
      @RequestBody byte[] raw,
      @RequestHeader(value = "X-Signature", defaultValue = "") String signature)
      throws Exception {
    auth.verify(signature, raw);
    Event event;
    try {
      event = json.readValue(raw, Event.class);
    } catch (Exception e) {
      throw new ApiError(400, "Bad event");
    }
    check(
        event != null
            && event.id() != null
            && !event.id().isBlank()
            && event.id().length() <= 200
            && "payment.succeeded".equals(event.type())
            && event.data() != null
            && event.data().orderId() != null,
        422,
        "Invalid payment");
    String oid = event.data().orderId();
    check(db.count("SELECT count(*) FROM payments WHERE id=?", event.id()) == 0, 409, "Replay");
    check(
        db.update(
                "UPDATE orders SET paid=1 WHERE id=? AND paid=0 AND status='PLACED' AND total=?",
                oid,
                event.data().amount())
            == 1,
        409,
        "Invalid order or amount");
    db.update("INSERT INTO payments VALUES(?,?)", event.id(), oid);
    tracking.changed(oid);
    return Map.of("received", true);
  }

  private static final Map<String, String> NEXT =
      Map.of(
          "PLACED",
          "ACCEPTED",
          "ACCEPTED",
          "READY",
          "READY",
          "PICKED_UP",
          "PICKED_UP",
          "DELIVERED");

  @PostMapping("/api/orders/{id}/status")
  @Transactional
  public Object status(@PathVariable String id, @Valid @RequestBody Change change) {
    var user = auth.current();
    var o = db.order(id);
    String old = (String) o.get("status"), next = change.status();
    boolean shop = user.owns("restaurant", o.get("restaurant_id"));
    if (next.equals("CANCELLED")) {
      boolean customer = user.owns("customer", o.get("customer_id"));
      check(user.admin() || shop || customer, 403, "Cannot cancel");
      check(
          Set.of("PLACED", "ACCEPTED").contains(old) || (old.equals("READY") && !customer),
          409,
          "Too late");
      db.update("DELETE FROM jobs WHERE order_id=?", id);
      db.update("UPDATE offers SET state='cancelled' WHERE order_id=? AND state='open'", id);
    } else {
      check(NEXT.containsValue(next), 422, "Unknown status");
      check(
          Set.of("ACCEPTED", "READY").contains(next) ? shop : user.owns("rider", o.get("rider_id")),
          403,
          "Wrong actor");
      check(
          number(o, "paid") == 1 && next.equals(NEXT.get(old)),
          409,
          "Unpaid or illegal transition");
      if (next.equals("READY")) db.update("INSERT INTO jobs VALUES(?,?)", id, now());
    }
    db.update("UPDATE orders SET status=?,updated=? WHERE id=?", next, now(), id);
    tracking.changed(id);
    return tracking.snapshot(id);
  }

  @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> track(@PathVariable String id) {
    var stream = tracking.subscribe(id, auth.current());
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .header("X-Accel-Buffering", "no")
        .contentType(MediaType.TEXT_EVENT_STREAM)
        .body(stream);
  }

  @PostMapping("/api/support/ask")
  @Transactional
  public Object ask(@Valid @RequestBody Question body) {
    return support.ask(body.orderId(), body.question(), auth.current());
  }
}
