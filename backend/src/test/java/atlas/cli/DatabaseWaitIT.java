package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A hosted network can need a minute before a new container reaches the database. */
class DatabaseWaitIT extends DatabaseTestBase {
  private static final int SOON_MILLIS = 3000;

  @Test
  void theFirstConnectionWaitsForTheNetwork() throws Exception {
    int port = freePort();
    Map<String, String> settings = at(port);
    settings.put("ATLAS_DB_WAIT", "60");
    Map<String, String> owner = new HashMap<>(settings);
    owner.putAll(Map.of("ATLAS_DB_USER", POSTGRES.getUsername(), "ATLAS_DB_PASSWORD", POSTGRES.getPassword()));
    CompletableFuture<Outcome> migrate = CompletableFuture.supplyAsync(() -> run(owner, "migrate"));
    CompletableFuture<Outcome> history = CompletableFuture.supplyAsync(() -> run(settings, "history", ORGANISATION, BOOK));
    Thread.sleep(SOON_MILLIS);
    assertTrue(!migrate.isDone() && !history.isDone());
    try (ServerSocket door = new ServerSocket(port, 50, InetAddress.getLoopbackAddress())) {
      Thread.ofVirtual().start(() -> relay(door));
      assertEquals("MIGRATED", migrate.get(30, TimeUnit.SECONDS).json().get("status").asText());
      assertEquals(0, history.get(30, TimeUnit.SECONDS).exit());
    }
  }

  @Test
  void theWaitEnds() throws Exception {
    Map<String, String> settings = at(freePort());
    assertTrue(failure(settings).toMillis() < SOON_MILLIS); // Without the setting there is none.
    settings.put("ATLAS_DB_WAIT", "4");
    long waited = failure(settings).toMillis();
    assertTrue(waited >= 4000 && waited < 4000 + SOON_MILLIS, () -> waited + " ms");
  }

  /** Waiting would only hide these. */
  @Test
  void aWrongPasswordFailsAtOnce() {
    Map<String, String> settings = new HashMap<>(environment);
    settings.put("ATLAS_DB_WAIT", "60");
    settings.put("ATLAS_DB_PASSWORD", "wrong");
    assertTrue(failure(settings).toMillis() < SOON_MILLIS);
  }

  /** A database that has answered once is known to be there, so its loss later is reported without a wait. */
  @Test
  void onlyTheStartWaits() throws Exception {
    int port = freePort();
    Map<String, String> settings = at(port);
    settings.put("ATLAS_DB_WAIT", "60");
    Database database = Database.from(settings);
    Thread relay;
    try (ServerSocket door = new ServerSocket(port, 50, InetAddress.getLoopbackAddress())) {
      relay = Thread.ofVirtual().start(() -> relay(door));
      database.open().close();
    }
    relay.join(); // Until it ends, it can still accept one connection, although the door is closed.
    long start = System.nanoTime();
    assertThrows(SQLException.class, database::open);
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < SOON_MILLIS);
  }

  @Test
  void theServerOpensNoMoreConnectionsThanItMay() throws Exception {
    Map<String, String> settings = new HashMap<>(environment);
    settings.put("ATLAS_DB_POOL", "2");
    List<Connection> open = new ArrayList<>();
    try (HikariDataSource pool = Database.from(settings).newPool()) {
      pool.setConnectionTimeout(500);
      open.add(pool.getConnection());
      open.add(pool.getConnection());
      assertThrows(SQLTransientConnectionException.class, pool::getConnection);
      for (Connection c : open) {
        c.close();
      }
    }
  }

  private Outcome run(Map<String, String> settings, String... command) {
    try {
      return atlas(settings, command);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Duration failure(Map<String, String> settings) {
    long start = System.nanoTime();
    assertThrows(SQLException.class, () -> Database.from(settings).open());
    return Duration.ofNanos(System.nanoTime() - start);
  }

  private Map<String, String> at(int port) {
    Map<String, String> settings = new HashMap<>(environment);
    settings.compute("ATLAS_DB_URL", (k, url) -> url.replaceFirst("//[^/]+/", "//127.0.0.1:" + port + "/"));
    return settings;
  }

  private static int freePort() throws IOException {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  /** Passes every connection on to the real database until the door is closed. */
  private static void relay(ServerSocket door) {
    while (!door.isClosed()) {
      try {
        Socket in = door.accept();
        Socket out = new Socket(POSTGRES.getHost(), POSTGRES.getFirstMappedPort());
        Thread.ofVirtual().start(() -> copy(in, out));
        Thread.ofVirtual().start(() -> copy(out, in));
      } catch (IOException e) {
        return;
      }
    }
  }

  private static void copy(Socket from, Socket to) {
    try (from; to) {
      from.getInputStream().transferTo(to.getOutputStream());
    } catch (IOException e) {
      // Either side has closed, which ends both.
    }
  }
}
