package live.tomato;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

class ApiError extends RuntimeException {
  final int code;

  ApiError(int code, String message) {
    super(message);
    this.code = code;
  }

  static void check(boolean ok, int code, String message) {
    if (!ok) throw new ApiError(code, message);
  }
}

@RestControllerAdvice
class Errors {
  @ExceptionHandler(Exception.class)
  ResponseEntity<?> error(Exception e) {
    int status =
        switch (e) {
          case ApiError a -> a.code;
          case MethodArgumentNotValidException ignored -> 422;
          case HttpMessageNotReadableException ignored -> 400;
          case ErrorResponse err -> err.getStatusCode().value();
          default -> 500;
        };
    if (status == 500) LoggerFactory.getLogger(Errors.class).error("Request failed", e);
    String message =
        e instanceof ApiError ? e.getMessage() : status == 500 ? "Server error" : "Invalid request";
    return ResponseEntity.status(status)
        .body(Map.of("error", Map.of("code", status, "message", message)));
  }
}
