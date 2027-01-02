package atlas.ingestion;

import atlas.domain.TradingCalendar;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The policies and calendars registered for one book, oldest first, and which of them apply to a session. Imports
 * and stored runs are held to the same answer.
 */
public record Rules(List<Policy> policies, List<Calendar> calendars, List<Fx> fxPolicies) {
  public record Policy(String sha256, Mandate mandate) {}

  public record Calendar(String sha256, TradingCalendar calendar) {}

  public record Fx(String sha256, FxPolicy policy) {}

  /**
   * What a set or a run was calculated with. The FX policy is that of the close, and null for a method without one. That
   * of the opening belongs to the previous close.
   */
  public record Use(String policySha256, String calendarSha256, @Nullable String fxPolicySha256, LocalDate opening,
      LocalDate closing, Instant cutoff) {}

  public record Refusal(String code, String message) {}

  /** Of two policies that start on the same day, the one recorded later applies, then the one registered later. */
  private static final Comparator<Policy> PRECEDENCE = Comparator
      .comparing((Policy p) -> p.mandate().effectiveFrom()).thenComparing(p -> p.mandate().recordedAt());

  private static final Comparator<Fx> FX_PRECEDENCE = Comparator
      .comparing((Fx p) -> p.policy().effectiveFrom()).thenComparing(p -> p.policy().recordedAt());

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
    return use.fxPolicySha256() == null ? Optional.empty()
        : fxRefusal(use.fxPolicySha256(), fxInForce(use.closing(), use.cutoff()).orElse(null), use.closing());
  }

  /** Why this is not the FX policy that should be used for a close, or empty if it is. */
  public Optional<Refusal> fxRefusal(String used, @Nullable Fx inForce, LocalDate session) {
    if (fxPolicies.stream().noneMatch(p -> p.sha256().equals(used))) {
      return refused("FX_POLICY_NOT_REGISTERED", "An administrator has not registered this FX policy for this book");
    }
    return inForce != null && inForce.sha256().equals(used) ? Optional.empty()
        : refused("FX_POLICY_NOT_CURRENT", "Another registered FX policy applies to " + session
            + (inForce == null ? "" : ": " + inForce.policy().id() + " version " + inForce.policy().version()));
  }

  /** The FX policy that applies to a session, going by what had been recorded at a time. */
  public Optional<Fx> fxInForce(LocalDate session, Instant known) {
    return fxPolicies.stream()
        .filter(p -> !p.policy().effectiveFrom().isAfter(session) && !p.policy().recordedAt().isAfter(known))
        .reduce((a, b) -> FX_PRECEDENCE.compare(b, a) >= 0 ? b : a);
  }

  /** The policy that applies to a session, going by what had been recorded at a time. */
  public Optional<Policy> inForce(LocalDate closing, Instant known) {
    return policies.stream()
        .filter(p -> !p.mandate().effectiveFrom().isAfter(closing) && !p.mandate().recordedAt().isAfter(known))
        .reduce((a, b) -> PRECEDENCE.compare(b, a) >= 0 ? b : a);
  }

  /**
   * The policy that would apply if the cutoff were later, or empty if it is the one that was used. The cutoff is
   * what the importer says it is, so a reviewer has to see when it leaves a policy out.
   */
  public Optional<String> laterPolicy(Use use) {
    Optional<String> fx = Optional.ofNullable(use.fxPolicySha256())
        .flatMap(used -> fxInForce(use.closing(), Instant.MAX).filter(p -> !p.sha256().equals(used)))
        .map(Fx::policy).filter(p -> p.recordedAt().isAfter(use.cutoff()))
        .map(p -> later(p.id(), p.version(), p.recordedAt()));
    return inForce(use.closing(), Instant.MAX).filter(p -> !p.sha256().equals(use.policySha256()))
        .map(Policy::mandate).filter(m -> m.recordedAt().isAfter(use.cutoff()))
        .map(m -> later(m.id(), m.version(), m.recordedAt())).or(() -> fx);
  }

  private static String later(String id, String version, Instant recordedAt) {
    return id + " version " + version + ", recorded " + recordedAt;
  }

  private static Optional<Refusal> refused(String code, String message) {
    return Optional.of(new Refusal(code, message));
  }
}
