package atlas.ingestion;

import atlas.domain.TradingCalendar;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The policies and calendars registered for one book, oldest first, and which of them apply to a session. Imports
 * and stored runs are held to the same answer.
 */
public record Rules(List<Policy> policies, List<Calendar> calendars) {
  public record Policy(String sha256, Mandate mandate) {}

  public record Calendar(String sha256, TradingCalendar calendar) {}

  /** What a set or a run was calculated with. */
  public record Use(String policySha256, String calendarSha256, LocalDate opening, LocalDate closing, Instant cutoff) {}

  public record Refusal(String code, String message) {}

  /** Of two policies that start on the same day, the one recorded later applies, then the one registered later. */
  private static final Comparator<Policy> PRECEDENCE = Comparator
      .comparing((Policy p) -> p.mandate().effectiveFrom()).thenComparing(p -> p.mandate().recordedAt());

  /** Why these are not the rules in force, or empty if they are. */
  public Optional<Refusal> refusal(Use use) {
    if (policies.stream().noneMatch(p -> p.sha256().equals(use.policySha256()))) {
      return refused("POLICY_NOT_REGISTERED", "An administrator has not registered this policy for this book");
    }
    Policy inForce = inForce(use.closing(), use.cutoff()).orElse(null);
    if (inForce == null || !inForce.sha256().equals(use.policySha256())) {
      return refused("POLICY_NOT_CURRENT", "Another registered policy applies to this session"
          + (inForce == null ? "" : ": " + inForce.mandate().id() + " version " + inForce.mandate().version()));
    }
    TradingCalendar used = calendars.stream().filter(c -> c.sha256().equals(use.calendarSha256()))
        .map(Calendar::calendar).findFirst().orElse(null);
    if (used == null) {
      return refused("CALENDAR_NOT_REGISTERED", "An administrator has not registered this calendar for this book");
    }
    TradingCalendar latest = calendars.getLast().calendar();
    if (!latest.areConsecutive(use.opening(), use.closing())
        || !latest.closeOf(use.opening()).equals(used.closeOf(use.opening()))
        || !latest.closeOf(use.closing()).equals(used.closeOf(use.closing()))
        || !latest.fxFixingZone().equals(used.fxFixingZone())) {
      return refused("CALENDAR_OUTDATED",
          "Calendar version " + latest.version() + " has different sessions or closing times for these dates");
    }
    return Optional.empty();
  }

  /** The policy that applies to a session, going by what had been recorded at a time. */
  private Optional<Policy> inForce(LocalDate closing, Instant known) {
    return policies.stream()
        .filter(p -> !p.mandate().effectiveFrom().isAfter(closing) && !p.mandate().recordedAt().isAfter(known))
        .reduce((a, b) -> PRECEDENCE.compare(b, a) >= 0 ? b : a);
  }

  /**
   * The policy that would apply if the cutoff were later, or empty if it is the one that was used. The cutoff is
   * what the importer says it is, so a reviewer has to see when it leaves a policy out.
   */
  public Optional<Mandate> laterPolicy(Use use) {
    return inForce(use.closing(), Instant.MAX).filter(p -> !p.sha256().equals(use.policySha256()))
        .map(Policy::mandate).filter(m -> m.recordedAt().isAfter(use.cutoff()));
  }

  /** True if the closing date was a session of the calendar that was used and is none of the latest one. */
  public boolean sessionRemoved(Use use) {
    return calendars.stream().anyMatch(c -> c.sha256().equals(use.calendarSha256()))
        && !calendars.getLast().calendar().closes().containsKey(use.closing());
  }

  private static Optional<Refusal> refused(String code, String message) {
    return Optional.of(new Refusal(code, message));
  }
}
