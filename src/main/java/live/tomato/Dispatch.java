package live.tomato;

import static live.tomato.Store.*;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class Dispatch {
  private final Store db;
  private final TransactionTemplate tx;
  private final double radius;

  Dispatch(Store db, TransactionTemplate tx, @Value("${tomato.radius}") double radius) {
    this.db = db;
    this.tx = tx;
    this.radius = radius;
  }

  @Scheduled(fixedDelay = 100)
  void drain() {
    // Each job gets its own IMMEDIATE transaction so incoming writes can interleave.
    for (int i = 0; i < 64; i++) {
      if (!Boolean.TRUE.equals(tx.execute(ignored -> tick()))) break;
    }
  }

  private boolean tick() {
    long t = now();
    var jobs = db.rows("SELECT order_id FROM jobs WHERE due<=? ORDER BY due LIMIT 1", t);
    if (jobs.isEmpty()) return false;
    Object oid = jobs.getFirst().get("order_id");
    db.update(
        "UPDATE offers SET state='expired' WHERE order_id=? AND state='open' AND expires<=?",
        oid,
        t);
    // A retried job may have been queued again after completion or before expiry.
    var order = db.one("SELECT status,rider_id FROM orders WHERE id=?", oid);
    if (!"READY".equals(order.get("status")) || order.get("rider_id") != null) {
      db.update("DELETE FROM jobs WHERE order_id=?", oid);
      return true;
    }
    var pending = db.rows("SELECT expires FROM offers WHERE order_id=? AND state='open'", oid);
    if (!pending.isEmpty()) {
      db.update("UPDATE jobs SET due=? WHERE order_id=?", pending.getFirst().get("expires"), oid);
      return true;
    }
    var shop =
        db.one("SELECT a.* FROM actors a JOIN orders o ON o.restaurant_id=a.id WHERE o.id=?", oid);
    var rider = nearest(shop, oid, t);
    long due = now() + (rider.isPresent() ? 30000 : 1000);
    rider.ifPresent(
        r -> db.update("INSERT INTO offers VALUES(?,?,?,?,'open')", id(), oid, r.get("id"), due));
    db.update("UPDATE jobs SET due=? WHERE order_id=?", due, oid);
    return true;
  }

  private Optional<Map<String, Object>> nearest(Map<String, Object> shop, Object oid, long t) {
    double lat = number(shop, "lat"), lng = number(shop, "lng");
    double dy = radius / 110,
        dx = dy / Math.max(1e-8, Math.cos(Math.toRadians(Math.min(90, Math.abs(lat) + dy))));
    boolean wrap = lng - dx < -180 || lng + dx > 180;
    var candidates =
        db.rows(
            """
SELECT a.id,a.lat,a.lng,
 (SELECT count(*) FROM offers WHERE order_id=? AND rider_id=a.id) attempts
FROM geo g CROSS JOIN actors a ON a.n=g.n
WHERE g.north>=? AND g.south<=? AND g.east>=? AND g.west<=?
 AND a.seen>? AND a.capacity >
  (SELECT count(*) FROM orders WHERE rider_id=a.id AND status IN ('READY','PICKED_UP')) +
  (SELECT count(*) FROM offers WHERE rider_id=a.id AND state='open' AND expires>?)
""",
            oid,
            lat - dy,
            lat + dy,
            wrap ? -180 : lng - dx,
            wrap ? 180 : lng + dx,
            t - 60000,
            t);
    return candidates.stream()
        .filter(r -> distance(r, shop) <= radius)
        .min(
            Comparator.<Map<String, Object>>comparingDouble(r -> number(r, "attempts"))
                .thenComparingDouble(r -> distance(r, shop))
                .thenComparing(r -> r.get("id").toString()));
  }
}
