package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.instant;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import atlas.domain.Policy;
import atlas.domain.Shocks;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;

/**
 * One version of a book's policy file. The reconciliation tolerances are deliberately not in it, so a
 * policy cannot be used to wave a break through.
 */
public record Mandate(
    String id,
    String version,
    String source,
    String organisation,
    String book,
    LocalDate effectiveFrom,
    Instant recordedAt,
    Profile profile,
    String valuationPolicyId,
    Policy policy) {

  /** FULL needs an external valuation prepared under the named valuation policy. */
  public enum Profile { POSITIONS_ONLY, FULL }

  private static final Set<String> FIELDS = Set.of("policy_id", "version", "source", "organisation", "book",
      "effective_from", "recorded_at", "profile", "valuation_policy_id", "max_weight", "equity_shock", "usd_shock");

  public static Mandate read(byte[] content) {
    JsonNode root = StrictJson.settings(content);
    requireOnly(root, FIELDS, "policy");
    Profile profile = switch (text(root, "profile", "policy")) {
      case "POSITIONS_ONLY" -> Profile.POSITIONS_ONLY;
      case "FULL" -> Profile.FULL;
      default -> throw new InvalidInputException("policy.profile must be POSITIONS_ONLY or FULL");
    };
    require(root.has("valuation_policy_id") == (profile == Profile.FULL),
        "policy.valuation_policy_id is required for the FULL profile and not allowed otherwise");
    return new Mandate(label(root, "policy_id"), label(root, "version"), label(root, "source"),
        label(root, "organisation"), label(root, "book"), date(root, "effective_from", "policy"),
        instant(root, "recorded_at", "policy"), profile,
        profile == Profile.FULL ? label(root, "valuation_policy_id") : null,
        new Policy(decimal(root, "max_weight"),
            new Shocks(decimal(root, "equity_shock"), decimal(root, "usd_shock"))));
  }

  private static String label(JsonNode root, String field) {
    return requireText(text(root, field, "policy"), "policy." + field);
  }

  private static BigDecimal decimal(JsonNode root, String field) {
    return Formats.decimal(text(root, field, "policy"), "policy." + field);
  }
}
