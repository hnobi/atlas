package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.MethodStore;
import atlas.adapters.ReferenceStore;
import atlas.adapters.ReferenceStore.Kind;
import atlas.adapters.ReferenceStore.Reference;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.BookKey;
import atlas.domain.TradingCalendar;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.FxPolicy;
import atlas.ingestion.Limits;
import atlas.ingestion.Mandate;
import atlas.ingestion.Rules;
import atlas.ingestion.Rules.Refusal;
import atlas.ingestion.Rules.Use;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.Optional;

/**
 * Whoever supplies the records must not choose the rules they are checked against. An administrator registers a
 * book's policies and calendars, and a set is taken only if it uses the ones that apply to it.
 */
final class References {
  private References() {}

  /** Registering the same file again changes nothing. The book must be locked. */
  static void registerPolicy(Connection c, Methods methods, BookKey book, String organisation, String name, SourceFile file)
      throws SQLException {
    Limits.requireSettings(file);
    Mandate policy = methods.known().getLast().policy(file.content());
    // Method 1 refuses a setting it does not know, so no import from the policy's first day could use the file.
    methods.choose(MethodStore.method(c, book.bookId(), policy.effectiveFrom())).policy(file.content());
    require(policy.organisation().equals(organisation) && policy.book().equals(name),
        "Policy belongs to another organisation or book");
    // It would be registered and never apply, while everyone believes the limit has changed.
    require(!policy.recordedAt().isAfter(Instant.now()), "The policy's recorded_at is in the future");
    register(c, book, Kind.POLICY, new Reference(policy.id(), policy.version(), file));
  }

  /** Nothing would use it before this version has a method that does, while everyone believes that it applies. */
  static void registerFxPolicy(Connection c, Methods methods, BookKey book, String organisation, String name,
      SourceFile file) throws SQLException {
    require(methods.known().stream().anyMatch(Method::needsFxPolicy),
        "No calculation method of this version of Atlas uses an FX policy");
    Limits.requireSettings(file);
    FxPolicy policy = FxPolicy.read(file.content());
    require(policy.organisation().equals(organisation) && policy.book().equals(name),
        "FX policy belongs to another organisation or book");
    require(!policy.recordedAt().isAfter(Instant.now()), "The FX policy's recorded_at is in the future");
    register(c, book, Kind.FX_POLICY, new Reference(policy.id(), policy.version(), file));
  }

  /**
   * A later calendar may correct an earlier one but must cover the same dates, so that the latest one alone
   * can decide which sessions are consecutive.
   */
  static void registerCalendar(Connection c, BookKey book, SourceFile file) throws SQLException {
    Limits.requireSettings(file);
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
    Rules rules = ReferenceStore.rules(c, book.bookId());
    Optional<Refusal> refusal = rules.refusal(use(set, set.knowledgeCutoff()));
    if (refusal.isPresent()) {
      throw BookService.rejected(refusal.get().code(), refusal.get().message());
    }
    requireLatestPolicy(c, book, set, rules);
    if (set.fxPolicies() != null) {
      requireFxPolicyOfPreviousClose(c, book, set, rules);
    }
  }

  /**
   * The opening rates are those of the previous close, so the policy is the one that close was made with. The first
   * session with FX policies follows from a close without one, so there it is the one that applied on that day.
   */
  private static void requireFxPolicyOfPreviousClose(Connection c, BookKey book, RunManifest set, Rules rules)
      throws SQLException {
    String used = set.fxPolicies().opening().sha256();
    Optional<String> previous = RunStore.closingFxPolicy(c, book, set.openingSession());
    Rules.Fx expected = previous.isPresent()
        ? rules.fxPolicies().stream().filter(p -> p.sha256().equals(previous.get())).findFirst().orElse(null)
        : rules.fxInForce(set.openingSession(), set.knowledgeCutoff()).orElse(null);
    Optional<Refusal> refusal = rules.fxRefusal(used, expected, set.openingSession());
    if (refusal.isPresent()) {
      throw BookService.rejected(refusal.get().code(), refusal.get().message());
    }
  }

  /** The importer chooses the cutoff, so an earlier one must not bring back a policy that has been replaced. */
  private static void requireLatestPolicy(Connection c, BookKey book, RunManifest set, Rules rules)
      throws SQLException {
    Optional<Instant> current =
        RunStore.currentCutoff(c, book, set.closingSession()).map(OffsetDateTime::toInstant);
    if (current.filter(set.knowledgeCutoff()::isBefore).flatMap(t -> rules.refusal(use(set, t))).isPresent()) {
      throw BookService.rejected("CUTOFF_TOO_EARLY", "This session was already calculated under a policy recorded "
          + "after this knowledge cutoff. Use that policy and a later cutoff");
    }
  }

  private static Use use(RunManifest set, Instant cutoff) {
    return new Use(set.policySha256(), set.calendarSha256(),
        set.fxPolicies() == null ? null : set.fxPolicies().closing().sha256(), set.openingSession(), set.closingSession(), cutoff);
  }
}
