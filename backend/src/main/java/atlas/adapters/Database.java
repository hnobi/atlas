package atlas.adapters;

import static atlas.domain.InvalidInputException.require;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import org.flywaydb.core.Flyway;

/** PostgreSQL connections and transactions. */
public final class Database {
  public interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private final String url;
  private final String user;
  private final String password;

  private Database(String url, String user, String password) {
    this.url = url;
    this.user = user;
    this.password = password;
  }

  /** Settings come from the environment, so a password never appears in a command line or a file here. */
  public static Database from(Map<String, String> environment) {
    String url = environment.get("ATLAS_DB_URL");
    String user = environment.get("ATLAS_DB_USER");
    String password = environment.get("ATLAS_DB_PASSWORD");
    require(url != null && user != null && password != null,
        "Set ATLAS_DB_URL, ATLAS_DB_USER and ATLAS_DB_PASSWORD");
    require(url.startsWith("jdbc:postgresql:"), "ATLAS_DB_URL must start with jdbc:postgresql:");
    return new Database(url, user, password);
  }

  public void migrate() {
    Flyway.configure().dataSource(url, user, password).load().migrate();
  }

  public Connection open() throws SQLException {
    return DriverManager.getConnection(url, user, password);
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
      throw new DatabaseException(e);
    }
  }
}
