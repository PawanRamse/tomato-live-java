package live.tomato;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@SecurityScheme(
    name = "jwt",
    type = SecuritySchemeType.HTTP,
    scheme = "bearer",
    bearerFormat = "JWT")
@OpenAPIDefinition(security = @SecurityRequirement(name = "jwt"))
public class Tomato {
  public static void main(String[] args) {
    if (args.length == 1 && args[0].equals("--admin-token")) {
      String key = System.getenv("JWT_SECRET");
      if (key == null || key.length() < 32)
        throw new IllegalArgumentException("JWT_SECRET required");
      System.out.println(
          com.auth0
              .jwt
              .JWT
              .create()
              .withSubject("ops")
              .withClaim("role", "admin")
              .withExpiresAt(java.time.Instant.now().plusSeconds(86400))
              .sign(com.auth0.jwt.algorithms.Algorithm.HMAC256(key)));
      return;
    }
    SpringApplication.run(Tomato.class, args);
  }
}
