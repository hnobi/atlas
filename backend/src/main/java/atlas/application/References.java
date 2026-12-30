package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.ReferenceStore;
import atlas.adapters.ReferenceStore.Kind;
import atlas.adapters.ReferenceStore.Reference;
import atlas.adapters.RunStore.BookKey;
import atlas.domain.TradingCalendar;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.Mandate;
import atlas.ingestion.Rules.Refusal;
import atlas.ingestion.Rules.Use;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.Optional;

/**
 * Whoever supplies the records must not choose the rules they are checked against. An administrator registers a
 * book's policies and calendars, and a set is taken only if it uses the ones that apply to it.
 */
final class References {
  private References() {}

  /** Registering the same file again changes nothing. The book must be locked. */
  static void registerPolicy(Connection c, BookKey book, String organisation, String name, SourceFile file)
      throws SQLException {
    Mandate policy = Mandate.read(file.content());
    require(policy.organisation().equals(organisation) && policy.book().equals(name),
        "Policy belongs to another organisation or book");
    register(c, book, Kind.POLICY, new Reference(policy.id(), policy.version(), file));
  }

  /**
   * A later calendar may correct an earlier one but must cover the same dates, so that the latest one alone
   * can decide which sessions are consecutive.
   */
  static void registerCalendar(Connection c, BookKey book, SourceFile file) throws SQLException {
    TradingCalendar calendar = CalendarReader.read(file.content());
    if (register(c, book, Kind.CALENDAR, new Reference(calendar.id(), calendar.version(), file))) {
      for (Reference earlier : ReferenceStore.all(c, book.bookId(), Kind.CALENDAR)) {
        TradingCalendar before = CalendarReader.read(earlier.file().content());
        require(before.id().equals(calendar.id()), "This book uses the calendar " + before.id());
        require(!first(calendar).isAfter(first(before)) && !last(calendar).isBefore(last(before)),
            "A new version must cover every date of the earlier one");
      }
    }
  }

  static LocalDate last(TradingCalendar calendar) {
    return calendar.closes().keySet().stream().max(Comparator.naturalOrder()).orElseThrow();
  }

  private static LocalDate first(TradingCalendar calendar) {
    return calendar.closes().keySet().stream().min(Comparator.naturalOrder()).orElseThrow();
  }

  /** Returns false if it was registered already. */
  private static boolean register(Connection c, BookKey book, Kind kind, Reference reference) throws SQLException {
    for (Reference r : ReferenceStore.all(c, book.bookId(), kind)) {
      if (r.name().equals(reference.name()) && r.version().equals(reference.version())) {
        require(r.file().sha256().equals(reference.file().sha256()),
            "This version is registered with different content. Give the change a new version");
        return false;
      }
    }
    ReferenceStore.insert(c, book, kind, reference);
    return true;
  }

  static void requireLatestCalendar(Connection c, BookKey book, SourceFile file) throws SQLException {
    require(ReferenceStore.all(c, book.bookId(), Kind.CALENDAR).getLast().file().sha256().equals(file.sha256()),
        "A later version of this calendar is registered");
  }

  /** Refuses a set that does not use the policy and calendar in force for its sessions and cutoff. */
  static void check(Connection c, BookKey book, RunManifest set) throws SQLException {
    if (set.knowledgeCutoff().isAfter(Instant.now())) {
      throw BookService.rejected("CUTOFF_IN_FUTURE", "The knowledge cutoff is in the future");
    }
    Optional<Refusal> refusal = ReferenceStore.rules(c, book.bookId()).refusal(new Use(set.policySha256(),
        set.calendarSha256(), set.openingSession(), set.closingSession(), set.knowledgeCutoff()));
    if (refusal.isPresent()) {
      throw BookService.rejected(refusal.get().code(), refusal.get().message());
    }
  }
}
