package live.tomato;

import static live.tomato.ApiError.check;
import static live.tomato.Store.*;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

record Point(
    @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
    @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}

@RestController
@RequestMapping("/api")
@Transactional
class Riders {
  private final Store db;
  private final Auth auth;
  private final Tracking tracking;
  private final boolean eval;
  private final Map<String, Deque<Long>> rates = new ConcurrentHashMap<>();

  Riders(Store db, Auth auth, Tracking tracking, @Value("${tomato.eval}") boolean eval) {
    this.db = db;
    this.auth = auth;
    this.tracking = tracking;
    this.eval = eval;
  }

  record Seed(
      @Min(0) @Max(500) int riders,
      @Min(0) @Max(500) int restaurants,
      @Min(0) @Max(500) int customers,
      @NotNull @Valid Point near,
      @Min(1) @Max(20) @com.fasterxml.jackson.annotation.JsonProperty("rider_capacity")
          Integer riderCapacity) {}

  @PostMapping("/eval/actors")
  @SecurityRequirements
  public Object seed(@RequestBody @Valid Seed body) {
    check(eval, 404, "Disabled");
    return Map.of(
        "riders",
        group("rider", body.riders(), body),
        "restaurants",
        group("restaurant", body.restaurants(), body),
        "customers",
        group("customer", body.customers(), body));
  }

  private List<Map<String, Object>> group(String role, int count, Seed seed) {
    var list = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < count; i++) {
      String actor = id();
      var p = seed.near();
      int capacity = Objects.requireNonNullElse(seed.riderCapacity(), 2);
      db.update(
          "INSERT INTO actors(id,role,capacity,lat,lng) VALUES(?,?,?,?,?)",
          actor,
          role,
          role.equals("rider") ? capacity : null,
          p.lat(),
          p.lng());
      var entry = new HashMap<String, Object>();
      entry.put("id", actor);
      entry.put("token", auth.token(actor, role));
      if (role.equals("rider")) {
        db.ping(actor, p.lat(), p.lng());
        entry.put("capacity", capacity);
      }
      list.add(entry);
    }
    return list;
  }

  @PostMapping("/riders/{id}/location")
  public Object location(@PathVariable String id, @Valid @RequestBody Point p) {
    auth.current().rider(id);
    long t = now();
    var times = rates.computeIfAbsent(id, k -> new ArrayDeque<>());
    synchronized (times) {
      while (!times.isEmpty() && times.peekFirst() <= t - 60000) times.removeFirst();
      check(times.size() < 120, 429, "Location rate exceeded");
      times.add(t);
    }
    db.ping(id, p.lat(), p.lng());
    db.rows("SELECT id FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP')", id)
        .forEach(o -> tracking.changed(o.get("id").toString()));
    return Map.of("ok", true);
  }

  @GetMapping("/riders/{id}/offers")
  public Object offers(@PathVariable String id) {
    auth.current().rider(id);
    return Map.of(
        "offers",
        db.rows(
            """
            SELECT id offer_id, order_id, expires/1000.0 expires_at FROM offers
            WHERE rider_id=? AND state='open' AND expires>?
            """,
            id,
            now()));
  }

  @PostMapping("/riders/{id}/offers/{offerId}/accept")
  public Object accept(@PathVariable String id, @PathVariable String offerId) {
    auth.current().rider(id);
    var offer = db.one("SELECT order_id FROM offers WHERE id=? AND rider_id=?", offerId, id);
    String oid = (String) offer.get("order_id");
    long t = now();
    // Claim only a live reservation. Any failure below rolls back this claim too.
    int claimed =
        db.update(
            """
            UPDATE offers SET state='won'
            WHERE id=? AND rider_id=? AND order_id=? AND state='open' AND expires>?
            """,
            offerId, id, oid, t);
    check(claimed == 1, 409, "Offer closed");
    int changed =
        db.update(
            """
            UPDATE orders SET rider_id=? WHERE id=? AND status='READY' AND rider_id IS NULL
            AND (SELECT count(*) FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP'))
              < (SELECT capacity FROM actors WHERE id=? AND seen>?)
            """,
            id,
            oid,
            id,
            id,
            t - 60000);
    check(changed == 1, 409, "Unavailable order or rider");
    db.update("DELETE FROM jobs WHERE order_id=?", oid);
    tracking.changed(oid);
    return tracking.snapshot(oid);
  }
}
