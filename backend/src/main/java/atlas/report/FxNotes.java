package atlas.report;

import atlas.ingestion.BatchRow;
import atlas.ingestion.Formats;
import atlas.ingestion.FxPolicies;
import atlas.ingestion.FxPolicy;
import atlas.ingestion.Role;
import atlas.ingestion.ValidationResult;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** What a reviewer should know about the rates of an accepted set. None of it is a mistake, so it changes no status. */
record FxNotes(List<Carried> carried, List<Late> late, List<FxPolicies.Change> policyChanges) {
  /** The rate of an earlier day, because nothing was fixed on that of the session. */
  record Carried(LocalDate session, String currency, LocalDate fixedOn, long ageDays) {}

  /** Published later than the policy expects. */
  record Late(LocalDate session, String currency, Duration publishedAfter) {}

  static FxNotes of(ValidationResult set) {
    FxPolicies policies = Objects.requireNonNull(set.fxPolicies());
    List<Carried> carried = new ArrayList<>();
    List<Late> late = new ArrayList<>();
    read(set, set.manifest().openingSession(), policies.opening(), carried, late);
    read(set, set.manifest().closingSession(), policies.closing(), carried, late);
    return new FxNotes(List.copyOf(carried), List.copyOf(late), policies.changes());
  }

  private static void read(ValidationResult set, LocalDate session, FxPolicy policy, List<Carried> carried,
      List<Late> late) {
    for (BatchRow row : set.batches().stream().filter(b -> b.manifest().role() == Role.FX
        && b.manifest().session().equals(session)).findFirst().orElseThrow().rows()) {
      String currency = row.values().get("quote_ccy");
      Instant observed = Formats.instant(row.values().get("observed_at"), "observed_at");
      LocalDate day = LocalDate.ofInstant(observed, policy.fixingZone());
      if (!day.equals(session)) {
        carried.add(new Carried(session, currency, day, ChronoUnit.DAYS.between(day, session)));
      }
      Duration after = Duration.between(observed, Formats.instant(row.values().get("available_at"), "available_at"));
      if (after.compareTo(policy.lateAfter()) > 0) {
        late.add(new Late(session, currency, after));
      }
    }
  }
}
