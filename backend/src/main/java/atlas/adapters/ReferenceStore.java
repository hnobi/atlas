package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;

import atlas.adapters.RunStore.BookKey;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** SQL for the policies and calendars registered for a book. Callers own the transaction. */
public final class ReferenceStore {
  public enum Kind { POLICY, CALENDAR }

  public record Reference(String name, String version, SourceFile file) {}

  private ReferenceStore() {}

  /** Oldest first. */
  public static List<Reference> all(Connection c, BookKey book, Kind kind) throws SQLException {
    return many(c, """
        select r.name, r.version, f.sha256, f.content from book_reference r
        join source_file f on f.organisation_id = r.organisation_id and f.sha256 = r.sha256
        where r.book_id = ? and r.kind = ? order by r.id""",
        r -> new Reference(r.getString("name"), r.getString("version"),
            new SourceFile(r.getBytes("content"), r.getString("sha256"))), book.bookId(), kind.name());
  }

  public static void insert(Connection c, BookKey book, Kind kind, Reference reference) throws SQLException {
    RunStore.storeFiles(c, book.organisationId(), reference.file(), Map.of());
    execute(c, "insert into book_reference (organisation_id, book_id, kind, name, version, sha256) "
        + "values (?, ?, ?, ?, ?, ?)", book.organisationId(), book.bookId(), kind.name(), reference.name(),
        reference.version(), reference.file().sha256());
  }
}
