package atlas.report;

import static atlas.domain.Decimals.display;

import atlas.domain.Attribution;
import atlas.domain.CloseResult;
import atlas.domain.Concentration;
import atlas.domain.Currency;
import atlas.domain.Decimals;
import atlas.domain.Finding;
import atlas.domain.FxTable;
import atlas.domain.Holding;
import atlas.domain.Instrument;
import atlas.domain.LargeFlow;
import atlas.domain.Money;
import atlas.ingestion.BatchRow;
import atlas.ingestion.Evidence;
import atlas.ingestion.Role;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Renders results as JSON. The only place where figures are rounded. */
public final class ReportWriter {
  private static final ObjectMapper JSON = new ObjectMapper();

  private ReportWriter() {}

  public static String report(CloseResult result, String inputSha256, String buildVersion) {
    return render(figures(result, inputSha256, buildVersion));
  }

  /** The same report, plus the pinned files it came from and any events left out of the window. */
  public static ObjectNode batchReport(CloseResult result, String inputSha256, String buildVersion, ValidationResult set) {
    ObjectNode root = figures(result, inputSha256, buildVersion);
    ObjectNode inputs = root.putObject("inputs");
    inputs.put("opening_book", result.openingStatus().name());
    ValidationWriter.writeInputs(inputs, set);
    return root;
  }

  /** What method 2 reports besides, always present. A large flow is for the reviewer and changes no status. */
  public static void addCashEntries(ObjectNode report, CloseResult result, BigDecimal largeFlow) {
    Attribution a = result.figures().attribution();
    ((ObjectNode) report.get("drivers_gbp"))
        .put("interest", display(a.interest()))
        .put("taxes", display(a.taxes()));
    report.put("large_flow", largeFlow.toPlainString());
    ArrayNode flows = report.putArray("large_flows");
    LargeFlow.above(largeFlow, result).forEach(f -> flows.addObject()
        .put("event_id", f.eventId())
        .put("amount_usd", inDollars(f.amount(), result.book().openingFx()))
        .put("opening_pct", percent(f.shareOfOpening())));
  }

  /** Exact in dollars. Another currency is translated at the opening rates, as the share of the opening is. */
  private static String inDollars(Money amount, FxTable rates) {
    return amount.currency().equals(Currency.USD) ? amount.amount().toPlainString()
        : display(Decimals.divide(amount.in(rates).amount(), rates.toBase(Currency.USD)));
  }

  /** A control of units or cash that is no more than declared has passed validation, or there would be no report. */
  public static void addEvidence(ObjectNode report, Evidence valuation) {
    report.putObject("evidence")
        .put("units", Evidence.DECLARED.name())
        .put("cash", Evidence.DECLARED.name())
        .put("external_valuation", valuation.name());
  }

  /**
   * The residual under a name that does not sound like evidence, and how long before each close the rates were fixed.
   * Method 2 accepts only one fixing per session, so any of its rates has the time.
   */
  public static void addBasis(ObjectNode report, ValidationResult set) {
    report.set("arithmetic_check_gbp", report.remove("residual_gbp"));
    ObjectNode gap = report.putObject("fx_fixing_to_close");
    gap.put("opening", fixingToClose(set, set.manifest().openingSession()).toString());
    gap.put("closing", fixingToClose(set, set.manifest().closingSession()).toString());
  }

  /**
   * The effect of each currency, because two can hide each other in one figure, each cash balance, the currency of each
   * holding with its price as money and as quoted, and what is unusual about the rates. The names of these fields are
   * not final before method 3 is released.
   */
  public static void addCurrencies(ObjectNode report, CloseResult result, ValidationResult set) {
    ArrayNode effects = report.putArray("currency_effects");
    result.currencies().effects().forEach(e -> effects.addObject()
        .put("currency", e.opening().currency().code())
        .put("opening", e.opening().amount().toPlainString())
        .put("effect", display(e.effect().amount()))
        .put("base_currency", e.effect().currency().code()));
    ((ObjectNode) report.get("drivers_gbp")).put("conversion", display(result.figures().attribution().conversion()));
    addCash(report, result, set);
    Map<String, BatchRow> quotes = quotes(set);
    for (Instrument i : result.book().instruments()) {
      Map<String, String> quote = quotes.get(i.id()).values();
      ((ObjectNode) report.get("holdings").get(i.id()))
          .put("currency", i.currency().code())
          .put("closing_price", i.closingPrice().toPlainString())
          .put("quoted_price", quote.get("raw_close"))
          .put("price_unit", quote.get("currency"));
    }
    FxNotes notes = FxNotes.of(set);
    ArrayNode carried = report.putArray("carried_rates");
    notes.carried().forEach(c -> carried.addObject().put("session", c.session().toString())
        .put("currency", c.currency()).put("fixed_on", c.fixedOn().toString()).put("age_days", c.ageDays()));
    ArrayNode late = report.putArray("late_rates");
    notes.late().forEach(l -> late.addObject().put("session", l.session().toString()).put("currency", l.currency())
        .put("published_after", l.publishedAfter().toString()));
    ArrayNode changes = report.putArray("fx_policy_changes");
    notes.policyChanges().forEach(c -> changes.addObject().put("setting", c.setting()).put("before", c.before())
        .put("after", c.after()));
  }

  /** What each balance opened and should close with, and how far it may go below zero. */
  private static void addCash(ObjectNode report, CloseResult result, ValidationResult set) {
    ArrayNode cash = report.putArray("cash");
    result.calculation().cash().forEach((currency, closing) -> {
      BigDecimal overdraft = set.mandate().overdrafts().get(currency);
      cash.addObject().put("currency", currency.code())
          .put("opening", plainOrNull(result.book().openingCash().get(currency)))
          .put("expected", closing.toPlainString())
          .put("overdraft", plainOrNull(overdraft));
    });
    List<LargeFlow> flows = LargeFlow.above(set.mandate().largeFlow(), result);
    for (int i = 0; i < flows.size(); i++) {
      ((ObjectNode) report.get("large_flows").get(i)).put("currency", flows.get(i).amount().currency().code())
          .put("amount", flows.get(i).amount().amount().toPlainString());
    }
  }

  /** The closing price of each instrument as its source wrote it. */
  private static Map<String, BatchRow> quotes(ValidationResult set) {
    return set.batches().stream()
        .filter(b -> b.manifest().role() == Role.PRICES && b.manifest().session().equals(set.manifest().closingSession()))
        .findFirst().orElseThrow().rows().stream()
        .collect(Collectors.toMap(r -> r.values().get("instrument_id"), r -> r));
  }

  private static Duration fixingToClose(ValidationResult set, LocalDate session) {
    String observed = set.batches().stream()
        .filter(b -> b.manifest().role() == Role.FX && b.manifest().session().equals(session))
        .findFirst().orElseThrow().rows().getFirst().values().get("observed_at");
    return Duration.between(OffsetDateTime.parse(observed).toInstant(), set.calendar().closeOf(session));
  }

  private static ObjectNode figures(CloseResult result, String inputSha256, String buildVersion) {
    ObjectNode root = JSON.createObjectNode();
    root.put("book", result.book().name());
    root.put("start", result.book().start().toString());
    root.put("end", result.book().end().toString());
    root.put("input_sha256", inputSha256);
    root.put("build_version", buildVersion);
    // As supplied, not rounded: a clear report must show what it was cleared against.
    root.put("max_weight", result.policy().maxWeight().toPlainString());
    root.putObject("shocks")
        .put("equity", result.policy().shocks().equity().toPlainString())
        .put("usd", result.policy().shocks().usdInGbp().toPlainString());
    root.put("status", result.dataStatus().name());
    root.put("risk_status", result.riskStatus().name());
    root.put("external_valuation", result.externalStatus().name());
    ArrayNode exceptions = root.putArray("exceptions");
    result.findings().forEach(f -> write(exceptions.addObject(), f, result.currencies() != null));
    root.put("opening_gbp", display(result.figures().opening()));
    root.put("closing_gbp", display(result.figures().closing()));
    root.put("flow_gbp", display(result.figures().flow()));
    Attribution a = result.figures().attribution();
    root.put("pnl_gbp", display(a.economicPnl()));
    root.putObject("drivers_gbp")
        .put("market", display(a.market()))
        .put("execution", display(a.execution()))
        .put("income", display(a.income()))
        .put("fees", display(a.fees()))
        .put("currency", display(a.currency()));
    root.put("residual_gbp", display(a.residual().abs()));
    ObjectNode holdings = root.putObject("holdings");
    for (Holding h : result.calculation().translatedHoldings()) {
      holdings.putObject(h.instrumentId())
          .put("units", h.units().toPlainString())
          .put("weight_pct", percent(Concentration.weight(h, result.calculation())))
          .put("local_drivers_gbp", display(h.baseContribution()));
    }
    root.put("stressed_gbp", display(result.stressedGbp()));
    root.put("scenario_change_gbp", display(result.scenarioChangeGbp()));
    return root;
  }

  public static String invalid(String reason) {
    return render(invalidReport(reason));
  }

  public static ObjectNode invalidReport(String reason) {
    return JSON.createObjectNode()
        .put("status", "INVALID")
        .put("risk_status", "UNAVAILABLE")
        .put("reason", reason);
  }

  private static void write(ObjectNode node, Finding finding, boolean several) {
    switch (finding) {
      case Finding.Cash c -> {
        node.put("kind", "CASH");
        if (several) {
          node.put("currency", c.currency().code());
        }
        node.put("expected", plainOrNull(c.expected())).put("reported", plainOrNull(c.reported()));
      }
      case Finding.Units u -> node.put("kind", "UNITS")
          .put("id", u.instrumentId())
          .put("expected", plainOrNull(u.expected()))
          .put("reported", plainOrNull(u.reported()));
      case Finding.Opening o -> {
        node.put("kind", "OPENING").put("item", o.item().name()).put("id", o.instrumentId());
        if (several && o.currency() != null) {
          node.put("currency", o.currency().code());
        }
        node.put("previous_close", o.previousClose().toPlainString()).put("opening", o.opening().toPlainString());
      }
      case Finding.OpeningCurrency o -> node.put("kind", "OPENING")
          .put("item", "CURRENCY")
          .put("id", o.instrumentId())
          .put("previous_close", o.previousClose().code())
          .put("opening", o.opening().code());
      case Finding.PreviousClose p -> node.put("kind", "PREVIOUS_CLOSE")
          .put("reason", p.reason().name());
      case Finding.Residual r -> node.put("kind", "RESIDUAL")
          .put("amount_gbp", r.amountGbp().toPlainString());
      case Finding.Valuation e -> node.put("kind", "VALUATION")
          .put("measure", e.measure().name())
          .put("atlas_gbp", display(e.atlasGbp()))
          .put("external_gbp", display(e.externalGbp()))
          .put("difference_gbp", display(e.differenceGbp()))
          // Only totals are supplied, so the gap cannot be split into price and FX differences.
          .put("mark_attribution", "UNAVAILABLE");
      case Finding.Weight w -> node.put("kind", "WEIGHT")
          .put("id", w.instrumentId())
          .put("limit_pct", percent(w.limit()))
          .put("actual_pct", percent(w.actual()));
    }
  }

  private static String percent(BigDecimal fraction) {
    return display(fraction.movePointRight(2));
  }

  private static String plainOrNull(@Nullable BigDecimal value) {
    return value == null ? null : value.toPlainString();
  }

  public static String render(ObjectNode root) {
    // A fixed newline keeps the bytes identical on every operating system.
    DefaultIndenter indent = new DefaultIndenter("  ", "\n");
    DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
    printer.indentObjectsWith(indent);
    printer.indentArraysWith(indent);
    try {
      return JSON.writer(printer).writeValueAsString(root) + "\n";
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Could not render the report", e);
    }
  }
}
