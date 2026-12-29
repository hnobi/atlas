package atlas.report;

import static atlas.domain.Decimals.display;

import atlas.domain.Attribution;
import atlas.domain.CloseResult;
import atlas.domain.Concentration;
import atlas.domain.Finding;
import atlas.domain.HoldingValue;
import atlas.domain.Valuation;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;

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

  private static ObjectNode figures(CloseResult result, String inputSha256, String buildVersion) {
    Valuation v = result.valuation();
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
    result.findings().forEach(f -> write(exceptions.addObject(), f));
    root.put("opening_gbp", display(v.openingGbp()));
    root.put("closing_gbp", display(v.closingGbp()));
    root.put("flow_gbp", display(v.flowGbp()));
    Attribution a = v.attribution();
    root.put("pnl_gbp", display(a.economicPnl()));
    root.putObject("drivers_gbp")
        .put("market", display(a.market()))
        .put("execution", display(a.execution()))
        .put("income", display(a.income()))
        .put("fees", display(a.fees()))
        .put("currency", display(a.currency()));
    root.put("residual_gbp", display(a.residual().abs()));
    ObjectNode holdings = root.putObject("holdings");
    for (HoldingValue h : v.holdings()) {
      holdings.putObject(h.instrumentId())
          .put("units", h.units().toPlainString())
          .put("weight_pct", percent(Concentration.weight(h, v)))
          .put("local_drivers_gbp", display(h.localPnlUsd().multiply(v.closingFx())));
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

  private static void write(ObjectNode node, Finding finding) {
    switch (finding) {
      case Finding.Cash c -> node.put("kind", "CASH")
          .put("expected", c.expected().toPlainString())
          .put("reported", c.reported().toPlainString());
      case Finding.Units u -> node.put("kind", "UNITS")
          .put("id", u.instrumentId())
          .put("expected", plainOrNull(u.expected()))
          .put("reported", plainOrNull(u.reported()));
      case Finding.Opening o -> node.put("kind", "OPENING")
          .put("item", o.item().name())
          .put("id", o.instrumentId())
          .put("previous_close", o.previousClose().toPlainString())
          .put("opening", o.opening().toPlainString());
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

  private static String plainOrNull(BigDecimal value) {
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
