package live.tomato;

import static live.tomato.Store.*;

import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
class Tracking {
  private final Store db;
  private final ConcurrentMap<String, Set<BlockingQueue<Map<String, Object>>>> listeners =
      new ConcurrentHashMap<>();

  Tracking(Store db) {
    this.db = db;
  }

  Map<String, Object> snapshot(String oid) {
    var o = db.order(oid);
    o.remove("payload");
    o.remove("idem");
    o.put("location", null);
    o.put("eta_seconds", null);
    if (o.get("rider_id") != null && Set.of("READY", "PICKED_UP").contains(o.get("status"))) {
      var rider = db.one("SELECT lat,lng,seen FROM actors WHERE id=?", o.get("rider_id"));
      boolean online = number(rider, "seen") > now() - 60000;
      rider.put("online", online);
      o.put("location", rider);
      if (online) {
        long eta = Math.round(180 * distance(rider, o));
        if ("READY".equals(o.get("status"))) {
          var shop = db.one("SELECT lat,lng FROM actors WHERE id=?", o.get("restaurant_id"));
          eta = 120 + Math.round(180 * (distance(rider, shop) + distance(shop, o)));
        }
        o.put("eta_seconds", eta);
      }
    }
    return o;
  }

  void changed(String oid) {
    if (!listeners.containsKey(oid)) return;
    var data = snapshot(oid);
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            for (var q : listeners.getOrDefault(oid, Set.of())) {
              if (!q.offer(data)) {
                q.poll();
                q.offer(data);
              }
            }
          }
        });
  }

  SseEmitter subscribe(String oid, Auth.User user) {
    user.view(db.order(oid), true);
    var queue = new ArrayBlockingQueue<Map<String, Object>>(32);
    listeners.compute(
        oid,
        (k, set) -> {
          if (set == null) set = ConcurrentHashMap.newKeySet();
          set.add(queue);
          return set;
        });
    var emitter = new SseEmitter(1800000L);
    var writer =
        Thread.ofVirtual()
            .unstarted(
                () -> {
                  try {
                    var data = snapshot(oid);
                    while (now() < user.expires() * 1000) {
                      emitter.send(data);
                      if (Set.of("DELIVERED", "CANCELLED").contains(data.get("status"))) break;
                      data = queue.poll(10, TimeUnit.SECONDS);
                      if (data == null) data = snapshot(oid);
                    }
                    emitter.complete();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  } catch (Exception e) {
                    emitter.completeWithError(e);
                  } finally {
                    listeners.computeIfPresent(
                        oid,
                        (k, set) -> {
                          set.remove(queue);
                          return set.isEmpty() ? null : set;
                        });
                  }
                });
    emitter.onCompletion(writer::interrupt);
    writer.start();
    return emitter;
  }
}
