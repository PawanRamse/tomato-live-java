package live.tomato;

import static live.tomato.Store.*;

import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Support {
  private final Tracking tracking;

  Support(Tracking tracking) {
    this.tracking = tracking;
  }

  private Map<String, Object> getOrderStatus(String oid, Auth.User user) {
    var data = tracking.snapshot(oid);
    user.view(data, true);
    return data;
  }

  private String classifyDelay(Map<String, Object> o) {
    if (Set.of("DELIVERED", "CANCELLED").contains(o.get("status"))) return "CLOSED";
    if (number(o, "paid") == 0) return "AWAITING_PAYMENT";
    if (o.get("location") instanceof Map<?, ?> loc && Boolean.FALSE.equals(loc.get("online")))
      return "STALE_LOCATION";
    if ("READY".equals(o.get("status")) && o.get("rider_id") == null) return "AWAITING_RIDER";
    if (Set.of("PLACED", "ACCEPTED").contains(o.get("status"))
        && now() - number(o, "updated") > 900000) return "RESTAURANT_PENDING";
    return "UNKNOWN";
  }

  Map<String, Object> ask(String oid, String question, Auth.User user) {
    var o = getOrderStatus(oid, user);
    String reason = classifyDelay(o);
    boolean delay = Intent.classify(question) == Intent.DELAY;
    String answer = "Order " + oid + " is " + o.get("status") + ".";
    if (o.get("location") instanceof Map<?, ?> loc)
      answer += " Last rider position (" + loc.get("lat") + ", " + loc.get("lng") + ").";
    if (o.get("eta_seconds") != null)
      answer += " Estimated arrival in " + o.get("eta_seconds") + " seconds.";
    if (delay)
      answer +=
          reason.equals("UNKNOWN")
              ? " No confirmed cause."
              : " Recorded condition is " + reason + ".";
    var result = new LinkedHashMap<String, Object>();
    result.put("answer", answer);
    result.put("intent", delay ? "DELAY" : "STATUS");
    result.put("status", o.get("status"));
    result.put("eta_seconds", o.get("eta_seconds"));
    result.put("delay_reason", reason);
    result.put("tools", List.of("get_order_status", "classify_delay"));
    return result;
  }
}
