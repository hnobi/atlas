package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.instant;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.Currency;
import atlas.domain.InvalidInputException;
import atlas.domain.Policy;
import atlas.domain.Shocks;
import atlas.ingestion.BatchValidator.Rules;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One version of a book's policy file. The reconciliation tolerances are deliberately not in it, so a
 * policy cannot be used to wave a break through. A flow above largeFlow, a fraction of the opening value, is pointed
 * out to the reviewer. Method 1 has no such threshold. Overdrafts need method 3.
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
    Policy policy,
    @Nullable BigDecimal largeFlow,
    Map<Currency, BigDecimal> overdrafts) {

  /** FULL needs an external valuation prepared under the named valuation policy. */
  public enum Profile { POSITIONS_ONLY, FULL }

  private static final Set<String> FIELDS = Set.of("policy_id", "version", "source", "organisation", "book",
      "effective_from", "recorded_at", "profile", "valuation_policy_id", "max_weight", "equity_shock", "usd_shock");

  private static final String OVERDRAFT = "overdraft";
  private static final String LARGE_FLOW = "large_flow";
  private static final BigDecimal USUAL_LARGE_FLOW = new BigDecimal("0.10");

  public static Mandate read(byte[] content, Rules rules) {
    JsonNode root = StrictJson.parse(content);
    Set<String> fields = new HashSet<>(FIELDS);
    if (rules != Rules.ONE) {
      fields.add(LARGE_FLOW);
    }
    if (rules == Rules.THREE) {
      fields.add(OVERDRAFT);
    }
    requireOnly(root, fields, "policy");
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
            new Shocks(decimal(root, "equity_shock"), decimal(root, "usd_shock"))),
        rules == Rules.ONE ? null : largeFlow(root), overdrafts(root));
  }

  /** How far the cash of a currency may go below zero. Without an entry it may not. */
  private static Map<Currency, BigDecimal> overdrafts(JsonNode root) {
    Map<Currency, BigDecimal> limits = new HashMap<>();
    if (root.has(OVERDRAFT)) {
      JsonNode node = root.get(OVERDRAFT);
      require(node.isObject(), "policy.overdraft must be an object with an amount for each currency");
      node.fieldNames().forEachRemaining(code -> {
        BigDecimal limit = Formats.decimal(text(node, code, "policy.overdraft"), "policy.overdraft." + code);
        require(limit.signum() > 0, "policy.overdraft." + code + " must be above 0");
        limits.put(new Currency(code), limit);
      });
    }
    return Map.copyOf(limits);
  }

  private static BigDecimal largeFlow(JsonNode root) {
    if (!root.has(LARGE_FLOW)) {
      return USUAL_LARGE_FLOW;
    }
    BigDecimal limit = decimal(root, LARGE_FLOW);
    require(limit.signum() > 0 && limit.compareTo(BigDecimal.ONE) <= 0, "policy.large_flow must be above 0 and at most 1");
    return limit;
  }

  private static String label(JsonNode root, String field) {
    return requireText(text(root, field, "policy"), "policy." + field);
  }

  private static BigDecimal decimal(JsonNode root, String field) {
    return Formats.decimal(text(root, field, "policy"), "policy." + field);
  }
}
