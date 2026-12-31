package atlas.adapters.http;

import atlas.adapters.Database;
import io.swagger.v3.oas.annotations.Hidden;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells the hosting platform how the server is. Anyone may ask, so the answers give no detail, and however many ask
 * at once, the database is asked at most once a second.
 */
@RestController
@Hidden // For the platform, not part of the API.
class Health {
  private static final long LIMIT = TimeUnit.SECONDS.toNanos(1);

  private final Database database;
  private CompletableFuture<Boolean> latest;
  private long asked;

  Health(Database database) {
    this.database = database;
  }

  /** Does not look at the database: starting the server again would not bring that back. */
  @GetMapping("/health/live")
  ResponseEntity<Map<String, String>> live() {
    return answer(true);
  }

  @GetMapping("/health/ready")
  ResponseEntity<Map<String, String>> ready() throws InterruptedException {
    CompletableFuture<Boolean> check;
    long left;
    synchronized (this) {
      if (latest == null || latest.isDone() && System.nanoTime() - asked > LIMIT) {
        asked = System.nanoTime();
        CompletableFuture<Boolean> next = new CompletableFuture<>();
        Thread.ofPlatform().daemon().name("atlas-health").start(() -> next.complete(databaseAnswers()));
        latest = next;
      }
      check = latest;
      left = Math.max(0, asked + LIMIT - System.nanoTime());
    }
    try {
      return answer(check.get(left, TimeUnit.NANOSECONDS));
    } catch (TimeoutException | ExecutionException e) {
      return answer(false);
    }
  }

  private boolean databaseAnswers() {
    try (Connection connection = database.open()) {
      return connection.isValid(1);
    } catch (SQLException | RuntimeException | Error e) {
      return false;
    }
  }

  private static ResponseEntity<Map<String, String>> answer(boolean up) {
    return ResponseEntity.status(up ? 200 : 503).body(Map.of("status", up ? "UP" : "DOWN"));
  }
}
