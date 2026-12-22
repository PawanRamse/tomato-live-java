package live.tomato;

import static java.lang.Math.*;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Store {
  final JdbcTemplate sql;

  Store(JdbcTemplate sql) {
    this.sql = sql;
  }

  static String id() {
    return UUID.randomUUID().toString();
  }

  static long now() {
    return System.currentTimeMillis();
  }

  List<Map<String, Object>> rows(String query, Object... args) {
    return sql.queryForList(query, args);
  }

  Map<String, Object> one(String query, Object... args) {
    var result = rows(query, args);
    if (result.isEmpty()) throw new ApiError(404, "Resource not found");
    return result.getFirst();
  }

  Map<String, Object> order(String id) {
    return one("SELECT * FROM orders WHERE id=?", id);
  }

  int update(String query, Object... args) {
    return sql.update(query, args);
  }

  long count(String query, Object... args) {
    return sql.queryForObject(query, Long.class, args);
  }

  static double number(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).doubleValue();
  }

  static double distance(Map<String, Object> from, Map<String, Object> to) {
    double a = toRadians(number(from, "lat")), b = toRadians(number(to, "lat"));
    double delta = toRadians(number(from, "lng") - number(to, "lng"));
    double h = pow(sin((a - b) / 2), 2) + cos(a) * cos(b) * pow(sin(delta / 2), 2);
    return 12742 * asin(sqrt(min(1, h)));
  }

  void ping(String id, double lat, double lng) {
    ApiError.check(
        update(
                "UPDATE actors SET lat=?,lng=?,seen=? WHERE id=? AND role='rider'",
                lat,
                lng,
                now(),
                id)
            == 1,
        404,
        "Unknown rider");
    update("INSERT OR REPLACE INTO geo SELECT n,lat,lat,lng,lng FROM actors WHERE id=?", id);
  }
}
