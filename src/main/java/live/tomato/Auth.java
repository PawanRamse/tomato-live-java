package live.tomato;

import static java.nio.charset.StandardCharsets.UTF_8;
import static live.tomato.ApiError.check;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import jakarta.servlet.http.HttpServletRequest;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Auth {
  record User(String id, String role, long expires) {
    boolean owns(String type, Object owner) {
      return type.equals(role) && id.equals(owner);
    }

    boolean admin() {
      return role.equals("admin");
    }

    void rider(String rid) {
      check(owns("rider", rid), 403, "Wrong rider");
    }

    void view(Map<String, Object> o, boolean customerOnly) {
      check(
          admin()
              || owns("customer", o.get("customer_id"))
              || (!customerOnly
                  && (owns("restaurant", o.get("restaurant_id"))
                      || owns("rider", o.get("rider_id")))),
          403,
          "Private order");
    }
  }

  private final Algorithm algorithm;
  private final String secret;
  private final HttpServletRequest request;

  Auth(
      @Value("${tomato.jwt}") String key,
      @Value("${tomato.webhook}") String secret,
      HttpServletRequest request) {
    if (key.length() < 32 || secret.isBlank())
      throw new IllegalStateException("Set JWT_SECRET (32+ chars) and WEBHOOK_SECRET");
    this.algorithm = Algorithm.HMAC256(key);
    this.secret = secret;
    this.request = request;
  }

  String token(String id, String role) {
    return JWT.create()
        .withSubject(id)
        .withClaim("role", role)
        .withExpiresAt(Instant.now().plusSeconds(86400))
        .sign(algorithm);
  }

  User current() {
    String header = request.getHeader("Authorization");
    check(header != null && header.startsWith("Bearer "), 401, "Bearer token required");
    try {
      var jwt =
          JWT.require(algorithm)
              .withClaimPresence("exp")
              .withClaimPresence("sub")
              .withClaimPresence("role")
              .build()
              .verify(header.substring(7));
      return new User(
          jwt.getSubject(),
          jwt.getClaim("role").asString(),
          jwt.getExpiresAtAsInstant().getEpochSecond());
    } catch (JWTVerificationException e) {
      throw new ApiError(401, "Invalid or expired token");
    }
  }

  void verify(String signature, byte[] raw) throws Exception {
    var m = Pattern.compile("t=([0-9]{1,12}),\\s*v1=([a-fA-F0-9]{64})").matcher(signature);
    check(
        m.matches() && Math.abs(Instant.now().getEpochSecond() - Long.parseLong(m.group(1))) <= 300,
        401,
        "Invalid or stale signature");
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
    mac.update((m.group(1) + ".").getBytes(UTF_8));
    check(
        MessageDigest.isEqual(mac.doFinal(raw), HexFormat.of().parseHex(m.group(2))),
        401,
        "Invalid signature");
  }
}
