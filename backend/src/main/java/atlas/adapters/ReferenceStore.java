package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.Mandate;
import atlas.ingestion.Rules;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** SQL for the policies and calendars registered for a book. Callers own the transaction. */
public final class ReferenceStore {
  public enum Kind { POLICY, CALENDAR }

  public record Reference(String name, String version, SourceFile file) {}

  private ReferenceStore() {}

  /** Oldest first. */
  public static List<Reference> all(Connection c, UUID bookId, Kind kind) throws SQLException {
    return many(c, """
        select r.name, r.version, f.sha256, f.content from book_reference r
        join source_file f on f.organisation_id = r.organisation_id and f.sha256 = r.sha256
        where r.book_id = ? and r.kind = ? order by r.id""",
        r -> new Reference(r.getString("name"), r.getString("version"),
            new SourceFile(r.getBytes("content"), r.getString("sha256"))), bookId, kind.name());
  }

  public static Rules rules(Connection c, UUID bookId) throws SQLException {
    return new Rules(
        all(c, bookId, Kind.POLICY).stream()
            .map(r -> new Rules.Policy(r.file().sha256(), Mandate.read(r.file().content()))).toList(),
        all(c, bookId, Kind.CALENDAR).stream()
            .map(r -> new Rules.Calendar(r.file().sha256(), CalendarReader.read(r.file().content()))).toList());
  }

  /** The current runs of a book whose rules have been replaced since, or were never registered. */
  static List<UUID> replaced(Connection c, UUID bookId) throws SQLException {
    record Used(UUID run, Rules.Use use) {}
    List<Used> runs = many(c, """
        select id, opening_session, closing_session, body ->> 'policy_sha256' as policy,
          body ->> 'calendar_sha256' as calendar, body ->> 'knowledge_cutoff' as cutoff
        from run cross join lateral (select canonical_input::jsonb as body) j
        where book_id = ? and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> new Used(uuid(r, "id"), new Rules.Use(r.getString("policy"), r.getString("calendar"),
            r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
            Instant.parse(r.getString("cutoff")))), bookId);
    Rules rules = rules(c, bookId);
    return runs.stream().filter(r -> rules.refusal(r.use()).isPresent()).map(Used::run).toList();
  }

  public static void insert(Connection c, BookKey book, Kind kind, Reference reference) throws SQLException {
    RunStore.storeFiles(c, book.organisationId(), reference.file(), Map.of());
    execute(c, "insert into book_reference (organisation_id, book_id, kind, name, version, sha256) "
        + "values (?, ?, ?, ?, ?, ?)", book.organisationId(), book.bookId(), kind.name(), reference.name(),
        reference.version(), reference.file().sha256());
  }
}
