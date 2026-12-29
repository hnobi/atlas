package atlas.adapters;

import java.sql.SQLException;

/** The database failed or refused a statement. */
public final class DatabaseException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  DatabaseException(SQLException cause) {
    super(cause.getMessage(), cause);
  }
}
