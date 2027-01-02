package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.domain.TradingCalendar;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.FxPolicy;
import atlas.ingestion.Mandate;
import atlas.ingestion.Rules;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** SQL for the policies and calendars registered for a book. Callers own the transaction. */
public final class ReferenceStore {
  public enum Kind { POLICY, CALENDAR, FX_POLICY }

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

  /** Each policy was checked when it was registered. The newest rules know every setting there is. */
  public static Rules rules(Connection c, UUID bookId) throws SQLException {
    return new Rules(
        all(c, bookId, Kind.POLICY).stream()
            .map(r -> new Rules.Policy(r.file().sha256(), Mandate.read(r.file().content(), BatchValidator.Rules.THREE))).toList(),
        all(c, bookId, Kind.CALENDAR).stream()
            .map(r -> new Rules.Calendar(r.file().sha256(), CalendarReader.read(r.file().content()))).toList(),
        all(c, bookId, Kind.FX_POLICY).stream()
            .map(r -> new Rules.Fx(r.file().sha256(), FxPolicy.read(r.file().content()))).toList());
  }

  /** The calendar that decides what is a session, or empty if none is registered. */
  public static Optional<TradingCalendar> latestCalendar(Connection c, UUID bookId) throws SQLException {
    List<Reference> calendars = all(c, bookId, Kind.CALENDAR);
    return calendars.isEmpty() ? Optional.empty()
        : Optional.of(CalendarReader.read(calendars.getLast().file().content()));
  }

  /** Tells whether a date that was a session once is none of the latest calendar. */
  static Predicate<LocalDate> removedSessions(Connection c, UUID bookId) throws SQLException {
    Optional<TradingCalendar> latest = latestCalendar(c, bookId);
    return date -> latest.isPresent() && latest.get().isNoSession(date);
  }

  /** What became of a run's rules after it was calculated. */
  enum Change { RULES_REPLACED, SESSION_REMOVED }

  private record Used(UUID run, Rules.Use use) {}

  /** Offset 0 makes PostgreSQL decode each document once instead of once for every field. */
  private static List<Used> used(Connection c, UUID bookId) throws SQLException {
    return many(c, """
        select id, opening_session, closing_session, body ->> 'policy_sha256' as policy,
          body ->> 'calendar_sha256' as calendar, body #>> '{fx_policy,closing,sha256}' as fx, body ->> 'knowledge_cutoff' as cutoff
        from run cross join lateral (select canonical_input::jsonb as body offset 0) j
        where book_id = ? and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> new Used(uuid(r, "id"), new Rules.Use(r.getString("policy"), r.getString("calendar"), r.getString("fx"),
            r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
            Instant.parse(r.getString("cutoff")))), bookId);
  }

  /** The current runs of a book whose rules have been replaced since, or were never registered. */
  static Map<UUID, Change> changed(Connection c, UUID bookId) throws SQLException {
    Rules rules = rules(c, bookId);
    Predicate<LocalDate> removed = removedSessions(c, bookId);
    Map<UUID, Change> changed = new HashMap<>();
    for (Used u : used(c, bookId)) {
      if (removed.test(u.use().closing())) {
        changed.put(u.run(), Change.SESSION_REMOVED);
      } else if (rules.refusal(u.use()).isPresent()) {
        changed.put(u.run(), Change.RULES_REPLACED);
      }
    }
    return changed;
  }

  /** The policy or FX policy that the cutoff of a current run leaves out, if there is one. */
  public static Optional<String> laterPolicy(Connection c, UUID bookId, UUID runId) throws SQLException {
    Rules rules = rules(c, bookId);
    return used(c, bookId).stream().filter(u -> u.run().equals(runId)).findFirst()
        .flatMap(u -> rules.laterPolicy(u.use()));
  }

  public static void insert(Connection c, BookKey book, Kind kind, Reference reference) throws SQLException {
    RunStore.storeFiles(c, book.organisationId(), reference.file(), Map.of());
    execute(c, "insert into book_reference (organisation_id, book_id, kind, name, version, sha256) "
        + "values (?, ?, ?, ?, ?, ?)", book.organisationId(), book.bookId(), kind.name(), reference.name(),
        reference.version(), reference.file().sha256());
  }
}
