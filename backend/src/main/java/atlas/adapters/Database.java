package atlas.adapters;

import static atlas.domain.InvalidInputException.require;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.PSQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** PostgreSQL connections and transactions. */
public final class Database {
  private static final Logger LOG = LoggerFactory.getLogger(Database.class);

  public interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private final DataSource source;

  private Database(DataSource source) {
    this.source = source;
  }

  /** Settings come from the environment, so a password never appears in a command line or a file here. */
  public static Database from(Map<String, String> environment) {
    String url = environment.get("ATLAS_DB_URL");
    String user = environment.get("ATLAS_DB_USER");
    String password = environment.get("ATLAS_DB_PASSWORD");
    require(url != null && user != null && password != null,
        "Set ATLAS_DB_URL, ATLAS_DB_USER and ATLAS_DB_PASSWORD");
    require(url.startsWith("jdbc:postgresql:"), "ATLAS_DB_URL must start with jdbc:postgresql:");
    PGSimpleDataSource source = new PGSimpleDataSource();
    source.setUrl(url);
    source.setUser(user);
    source.setPassword(password);
    return new Database(source);
  }

  /** Reuses connections, for the server. The caller closes the pool. */
  public static Database pooled(HikariDataSource pool) {
    return new Database(pool);
  }

  public HikariDataSource newPool() {
    HikariConfig config = new HikariConfig();
    config.setDataSource(source);
    return new HikariDataSource(config);
  }

  public void migrate() {
    Flyway.configure().dataSource(source).load().migrate();
  }

  public Connection open() throws SQLException {
    return source.getConnection();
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
