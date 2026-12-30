package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.ReferenceStore;
import atlas.adapters.ReferenceStore.Kind;
import atlas.adapters.ReferenceStore.Reference;
import atlas.adapters.RunStore.BookKey;
import atlas.domain.TradingCalendar;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.Mandate;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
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
      for (Reference earlier : ReferenceStore.all(c, book, Kind.CALENDAR)) {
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
    for (Reference r : ReferenceStore.all(c, book, kind)) {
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
    require(ReferenceStore.all(c, book, Kind.CALENDAR).getLast().file().sha256().equals(file.sha256()),
        "A later version of this calendar is registered");
  }

  /** Refuses a set that does not use the policy and calendar in force for its sessions and cutoff. */
  static void check(Connection c, BookKey book, RunManifest set) throws SQLException {
    if (set.knowledgeCutoff().isAfter(Instant.now())) {
      throw BookService.rejected("CUTOFF_IN_FUTURE", "The knowledge cutoff is in the future");
    }
    List<Reference> policies = ReferenceStore.all(c, book, Kind.POLICY);
    find(policies, set.policySha256()).orElseThrow(() -> BookService.rejected("POLICY_NOT_REGISTERED",
        "An administrator has not registered this policy for this book"));
    Reference inForce = null;
    Mandate best = null;
    for (Reference r : policies) {
      Mandate m = Mandate.read(r.file().content());
      if (m.effectiveFrom().isAfter(set.closingSession()) || m.recordedAt().isAfter(set.knowledgeCutoff())) {
        continue;
      }
      // Of two that start on the same day, the one recorded later applies, and then the one registered later.
      if (best == null || Comparator.comparing(Mandate::effectiveFrom).thenComparing(Mandate::recordedAt)
          .compare(m, best) >= 0) {
        best = m;
        inForce = r;
      }
    }
    if (inForce == null || !inForce.file().sha256().equals(set.policySha256())) {
      throw BookService.rejected("POLICY_NOT_CURRENT", "Another registered policy applies to this session"
          + (inForce == null ? "" : ": " + inForce.name() + " version " + inForce.version()));
    }

    List<Reference> calendars = ReferenceStore.all(c, book, Kind.CALENDAR);
    TradingCalendar used = CalendarReader.read(find(calendars, set.calendarSha256()).orElseThrow(
        () -> BookService.rejected("CALENDAR_NOT_REGISTERED",
            "An administrator has not registered this calendar for this book")).file().content());
    TradingCalendar latest = CalendarReader.read(calendars.getLast().file().content());
    if (!latest.areConsecutive(set.openingSession(), set.closingSession())
        || !latest.closeOf(set.openingSession()).equals(used.closeOf(set.openingSession()))
        || !latest.closeOf(set.closingSession()).equals(used.closeOf(set.closingSession()))
        || !latest.fxFixingZone().equals(used.fxFixingZone())) {
      throw BookService.rejected("CALENDAR_OUTDATED",
          "Calendar version " + latest.version() + " has different sessions or closing times for these dates");
    }
  }

  private static Optional<Reference> find(List<Reference> references, String sha256) {
    return references.stream().filter(r -> r.file().sha256().equals(sha256)).findFirst();
  }
}
