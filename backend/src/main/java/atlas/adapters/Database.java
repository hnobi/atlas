package atlas.adapters;

import static atlas.domain.InvalidInputException.require;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.jdbc.AutoSave;
import org.postgresql.util.PSQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** PostgreSQL connections and transactions. */
public final class Database {
  private static final Logger LOG = LoggerFactory.getLogger(Database.class);

  public interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private static final int MOST_CONNECTIONS = 50;
  private static final int LONGEST_WAIT_SECONDS = 200; // Below the four minutes that Cloud Run gives a start.

  private final DataSource source;
  private final int connections;
  private final long waitUntil;
  private volatile boolean answered;

  private Database(DataSource source, int connections, Duration wait) {
    this.source = source;
    this.connections = connections;
    this.waitUntil = System.nanoTime() + wait.toNanos();
  }

  /** Settings come from the environment, so a password never appears in a command line or a file here. */
  public static Database from(Map<String, String> environment) {
    String url = environment.get("ATLAS_DB_URL");
    String user = environment.get("ATLAS_DB_USER");
    String password = environment.get("ATLAS_DB_PASSWORD");
    require(url != null && user != null && password != null,
        "Set ATLAS_DB_URL, ATLAS_DB_USER and ATLAS_DB_PASSWORD");
    require(url.startsWith("jdbc:postgresql:"), "ATLAS_DB_URL must start with jdbc:postgresql:");
    int connections = number(environment, "ATLAS_DB_POOL", 10, 1, MOST_CONNECTIONS);
    int wait = number(environment, "ATLAS_DB_WAIT", 0, 0, LONGEST_WAIT_SECONDS);
    PGSimpleDataSource source = new PGSimpleDataSource();
    source.setUrl(url);
    source.setUser(user);
    source.setPassword(password);
    // A migration can add a column while an older server runs. PostgreSQL then refuses each query that this connection
    // has prepared with the old columns, and the driver asks again. Nothing else is repeated.
    source.setAutosave(AutoSave.CONSERVATIVE);
    return new Database(source, connections, Duration.ofSeconds(wait));
  }

  private static int number(Map<String, String> environment, String name, int standard, int least, int most) {
    String text = environment.get(name);
    if (text == null) {
      return standard;
    }
    boolean valid = text.matches("[0-9]{1,4}") && Integer.parseInt(text) >= least && Integer.parseInt(text) <= most;
    require(valid, name + " must be a whole number from " + least + " to " + most);
    return Integer.parseInt(text);
  }

  /** Reuses connections, for the server. The caller closes the pool. */
  public static Database pooled(HikariDataSource pool) {
    return new Database(pool, pool.getMaximumPoolSize(), Duration.ZERO);
  }

  public HikariDataSource newPool() {
    HikariConfig config = new HikariConfig();
    config.setDataSource(source);
    config.setMaximumPoolSize(connections);
    return new HikariDataSource(config);
  }

  public void migrate() {
    inTransaction(c -> null); // Waits for the database, which Flyway would not.
    Flyway.configure().dataSource(source).load().migrate();
  }

  /**
   * The first connection may take time in a hosted network, which is not ready when the container starts. ATLAS_DB_WAIT
   * says for how many seconds after the start that is no failure. A wrong password or a missing database is one at once.
   */
  public Connection open() throws SQLException {
    while (true) {
      try {
        Connection connection = source.getConnection();
        answered = true;
        return connection;
      } catch (SQLException e) {
        if (answered || !unreachable(e) || System.nanoTime() - waitUntil >= 0) {
          throw e;
        }
        LOG.info("The database does not answer yet");
        pause(e);
      }
    }
  }

  private static boolean unreachable(SQLException e) {
    String state = e.getSQLState();
    return state != null && (state.startsWith("08") || state.equals("57P03")); // No connection, or still starting.
  }

  private static void pause(SQLException cause) throws SQLException {
    try {
      Thread.sleep(1000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw cause;
    }
  }

  /** Commits if the work returns, and rolls back if it throws. */
  public <T> T inTransaction(Work<T> work) {
    try (Connection connection = open()) {
      connection.setAutoCommit(false);
      try {
        T result = work.run(connection);
        connection.commit();
        return result;
      } catch (SQLException | RuntimeException | Error e) {
        connection.rollback();
        throw e;
      }
    } catch (SQLException e) {
      if ("42501".equals(e.getSQLState())) {
        LOG.error("{} at {}", ((PSQLException) e).getServerErrorMessage().getMessage(), place(e));
      }
      throw new DatabaseException(e);
    }
  }

  /** The line of ours that holds the statement. For a missing right the server names the table and no values. */
  private static String place(SQLException e) {
    return Arrays.stream(e.getStackTrace())
        .filter(f -> f.getClassName().startsWith("atlas.") && !f.getClassName().equals(Sql.class.getName()))
        .findFirst().map(StackTraceElement::toString).orElse("unknown");
  }
}
