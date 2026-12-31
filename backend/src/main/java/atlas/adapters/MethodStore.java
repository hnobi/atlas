package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.one;

import atlas.adapters.RunStore.BookKey;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/** SQL for the calculation method that each book uses from a session on. Callers own the transaction. */
public final class MethodStore {
  private MethodStore() {}

  /** The method for sets that close on this session. */
  public static int method(Connection c, UUID bookId, LocalDate closing) throws SQLException {
    return one(c, "select coalesce(max(method), 1) as method from book_method where book_id = ? and first_session <= ?",
        r -> r.getInt("method"), bookId, closing).orElseThrow();
  }

  /** The first session of a method, or empty if the book does not use it. */
  public static Optional<LocalDate> start(Connection c, UUID bookId, int method) throws SQLException {
    return one(c, "select first_session from book_method where book_id = ? and method = ? order by first_session limit 1",
        r -> r.getObject("first_session", LocalDate.class), bookId, method);
  }

  public static void insert(Connection c, BookKey book, int method, LocalDate firstSession) throws SQLException {
    execute(c, "insert into book_method (organisation_id, book_id, method, first_session) values (?, ?, ?, ?)",
        book.organisationId(), book.bookId(), method, firstSession);
  }
}
