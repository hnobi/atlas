package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.Currency;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The FX policies of one set. The opening rates stay those of the previous close, so they are judged by the policy of
 * that close. Both are the same unless the policy changed in between.
 */
public record FxPolicies(FxPolicy opening, FxPolicy closing) {
  /** A setting that decides which rates count and is not the same at both closes. */
  public record Change(String setting, String before, String after) {}

  static FxPolicies read(RunManifest manifest, InputFiles files, boolean arriving) {
    RunManifest.FxPolicyFiles pinned = manifest.fxPolicies();
    require(pinned != null, "manifest.fx_policy is missing. This calculation method needs the FX policies of both closes");
    FxPolicies policies = new FxPolicies(read(pinned.opening(), files, arriving), read(pinned.closing(), files, arriving));
    policies.check(manifest);
    return policies;
  }

  private static FxPolicy read(RunManifest.Pin pin, InputFiles files, boolean arriving) {
    SourceFile file = files.open(pin.file());
    require(file.sha256().equals(pin.sha256()), "FX policy does not match its checksum");
    if (arriving) {
      Limits.requireSettings(file);
    }
    return FxPolicy.read(file.content());
  }

  private void check(RunManifest manifest) {
    for (FxPolicy p : List.of(opening, closing)) {
      LocalDate session = p == opening ? manifest.openingSession() : manifest.closingSession();
      require(p.organisation().equals(manifest.organisation()) && p.book().equals(manifest.book()),
          "FX policy belongs to another organisation or book");
      require(!p.effectiveFrom().isAfter(session), "FX policy " + p.id() + " version " + p.version()
          + " applies from " + p.effectiveFrom() + " and not yet on " + session);
      require(!p.recordedAt().isAfter(manifest.knowledgeCutoff()), "FX policy was recorded after the knowledge cutoff");
      // Files and reports cannot name any other yet.
      require(p.baseCurrency().equals(Currency.GBP) && p.quoteBase().equals(Currency.EUR),
          "Only a book in GBP with rates quoted for one EUR is supported");
    }
  }

  FxPolicy of(LocalDate session, RunManifest manifest) {
    return session.equals(manifest.openingSession()) ? opening : closing;
  }

  /** Empty if only other settings changed, such as a fixing calendar that now covers another year. */
  public List<Change> changes() {
    List<Change> changes = new ArrayList<>();
    add(changes, "producing_system", opening.producingSystem(), closing.producingSystem());
    add(changes, "fixing", opening.fixing(), closing.fixing());
    add(changes, "rate_type", opening.rateType(), closing.rateType());
    add(changes, "quote_base", opening.quoteBase(), closing.quoteBase());
    add(changes, "fixing_time", opening.fixingTime(), closing.fixingTime());
    add(changes, "fixing_zone", opening.fixingZone(), closing.fixingZone());
    return changes;
  }

  private static void add(List<Change> changes, String setting, Object before, Object after) {
    if (!Objects.equals(before, after)) {
      changes.add(new Change(setting, before.toString(), after.toString()));
    }
  }
}
