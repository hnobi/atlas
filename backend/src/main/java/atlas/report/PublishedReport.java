package atlas.report;

import atlas.adapters.ReviewStore.ReviewEvent;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.SourceStore.Strength;
import atlas.domain.CloseResult;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.Mandate;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The report as published, as JSON and as a page to print. The page is made from the JSON alone, so the two
 * cannot differ. Neither says when it was published, so writing it again gives the same bytes.
 */
public record PublishedReport(SourceFile json, SourceFile html) {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int CONTRIBUTORS = 5;
  private static final String STYLE = """
      body{max-width:900px;margin:32px auto;padding:0 20px;font:14px/1.5 system-ui,sans-serif;color:#142e3c;overflow-wrap:anywhere}
      h1{font-size:24px;margin-bottom:4px}h2{font-size:17px;margin:28px 0 8px}
      table{width:100%;border-collapse:collapse}th,td{padding:5px 8px 5px 0;border-top:1px solid #c9d5d8;text-align:left;vertical-align:top}
      .n{text-align:right;white-space:nowrap}.note{padding:8px 12px;border:2px solid #744500;background:#fdf0d5}
      .q{color:#4d636d}.p{white-space:pre-wrap}tr,.note{break-inside:avoid}
      @media print{body{margin:0;max-width:none;font-size:12px}.d{white-space:nowrap}h2{break-after:avoid}}""";

  /** Lets the page use its own style and nothing else: no script, no request, no form. */
  public static final String CONTENT_SECURITY_POLICY = "default-src 'none'; style-src 'sha256-" + styleHash()
      + "'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; sandbox";

  public static PublishedReport write(ValidationResult set, CloseResult result, HistoryEntry run,
      List<ReviewEvent> events, String storedReport, List<Strength> strengths) {
    ObjectNode root = json(set, result, run, events, storedReport);
    addStrengths(root, strengths);
    return new PublishedReport(
        SourceFile.of(ReportWriter.render(root).getBytes(StandardCharsets.UTF_8)),
        SourceFile.of(html(root).getBytes(StandardCharsets.UTF_8)));
  }

  /** Left out for a run from before sources could be registered. */
  private static void addStrengths(ObjectNode root, List<Strength> strengths) {
    if (strengths.isEmpty()) {
      return;
    }
    ObjectNode all = root.putObject("independence");
    for (Strength s : strengths) {
      ObjectNode one = all.putObject(s.then().fact().name().toLowerCase(Locale.ROOT));
      one.putObject("when_calculated").put("level", s.then().level().name()).put("reason", s.then().reason());
      if (s.now() != null) {
        one.putObject("when_published").put("level", s.now().level().name()).put("reason", s.now().reason());
      }
    }
  }

  private static ObjectNode json(ValidationResult set, CloseResult result, HistoryEntry run,
      List<ReviewEvent> events, String storedReport) {
    Trace trace = new Trace(set, result);
    Trace.Bridge bridge = trace.bridge();
    Trace.Risk risk = trace.risk();
    Mandate mandate = set.mandate();
    ReviewEvent approval = events.getLast();
    ObjectNode root = JSON.createObjectNode()
        .put("format", "atlas-published-report-1")
        .put("notice", "A risk and reconciliation report. It is not an official fund valuation.")
        .put("organisation", set.manifest().organisation())
        .put("book", set.manifest().book())
        .put("opening_session", run.openingSession().toString())
        .put("closing_session", run.closingSession().toString())
        .put("time_zone", bridge.timeZone())
        .put("opening_close_at", bridge.openingClose().toString())
        .put("closing_close_at", bridge.closingClose().toString())
        .put("knowledge_cutoff", set.manifest().knowledgeCutoff().toString())
        .put("currency", "GBP")
        .put("run_id", run.runId().toString())
        .put("revision", run.revision())
        .put("calculation_method", run.method())
        .put("calculated_by", run.submittedBy())
        .put("data_status", run.dataState())
        .put("risk_status", run.riskState())
        .put("external_valuation", bridge.externalValuation())
        .put("opening_book", bridge.openingBook());
    Timing times = Timing.of(run);
    ObjectNode timing = root.putObject("timing");
    timing.putObject("declared_by_source").put("knowledge_cutoff", times.declaredCutoff().toString());
    timing.putObject("recorded_by_atlas")
        .put("ingested_at", text(times.ingestedAt()))
        .put("calculated_at", text(times.calculatedAt()));
    timing.put("ingestion_delay", text(times.delay()))
        .put("ingestion_delay_text", times.delayText())
        .put("notice", "The delay is for information. It does not show that the data was available by the cutoff.");
    root.putObject("valuation_policy")
        .put("mandate", mandate.id())
        .put("version", mandate.version())
        .put("source", mandate.source())
        .put("control_profile", mandate.profile().name())
        .put("valuation_policy_id", mandate.valuationPolicyId())
        .put("translation", "Flows and local results at the closing rate. The currency effect is on the opening value.");
    root.putObject("value")
        .put("opening_gbp", bridge.openingGbp())
        .put("net_flow_gbp", bridge.netFlowGbp())
        .put("pnl_gbp", bridge.pnlGbp())
        .put("closing_gbp", bridge.closingGbp());
    ArrayNode drivers = root.putArray("drivers");
    bridge.drivers().forEach(d -> drivers.addObject().put("name", d.name()).put("usd", d.usd()).put("gbp", d.gbp()));
    root.put("rounding_gbp", bridge.roundingGbp());
    root.put("residual_gbp", bridge.residualGbp());

    Comparator<Trace.Holding> byAmount = Comparator.comparing(h -> new BigDecimal(h.localDriversGbp()));
    ObjectNode contributors = root.putObject("contributors_before_currency");
    ArrayNode up = contributors.putArray("largest_positive");
    trace.holdings().stream().filter(h -> new BigDecimal(h.localDriversGbp()).signum() > 0)
        .sorted(byAmount.reversed()).limit(CONTRIBUTORS).forEach(h -> contributor(up, h));
    ArrayNode down = contributors.putArray("largest_negative");
    trace.holdings().stream().filter(h -> new BigDecimal(h.localDriversGbp()).signum() < 0)
        .sorted(byAmount).limit(CONTRIBUTORS).forEach(h -> contributor(down, h));

    root.put("max_weight", risk.maxWeight());
    ArrayNode breaches = root.putArray("unresolved_breaches");
    risk.breaches().forEach(b -> breaches.addObject()
        .put("instrument_id", b.instrumentId())
        .put("limit", risk.maxWeight())
        .put("actual", b.actual())
        .put("excess", b.excess())
        .put("excess_bps", b.excessBps())
        .put("acknowledged_by", approval.actor()));
    root.putObject("stress")
        .put("equity_shock", risk.equityShock())
        .put("usd_in_gbp_shock", risk.usdInGbpShock())
        .put("equity_effect_gbp", risk.equityEffectGbp())
        .put("currency_effect_gbp", risk.currencyEffectGbp())
        .put("stressed_gbp", risk.stressedGbp())
        .put("change_gbp", risk.changeGbp());

    ArrayNode reviews = root.putArray("reviews");
    for (ReviewEvent e : events) {
      ArrayNode acknowledged = reviews.addObject()
          .put("action", e.action())
          .put("actor", e.actor())
          .put("decided_at", e.decidedAt().toInstant().toString())
          .put("comment", e.comment())
          .putArray("acknowledged_breaches");
      e.acknowledged().forEach(acknowledged::add);
    }
    ArrayNode inputs = root.putArray("inputs");
    for (BatchResult batch : set.batches()) {
      BatchManifest m = batch.manifest();
      ObjectNode input = inputs.addObject()
          .put("role", m.role().name())
          .put("session", m.session().toString())
          .put("file", m.file())
          .put("producing_system", m.producingSystem())
          .put("exported_at", text(m.exportedAt()))
          .put("received_at", m.receivedAt().toString())
          .put("sha256", m.sha256());
      if (set.manifest().isGenerated()) { // Older reports stay as they are.
        input.put("rows_declared", m.rowCount()).put("rows_read", m.rowsObserved())
            .put("complete_confirmed_by", m.completeConfirmedBy());
      }
      if (m.original() != null) {
        input.put("original_name", m.originalName()).put("original_sha256", m.original().sha256())
            .put("mapping_version", m.mappingVersion()).put("mapping_sha256", m.original().mappingSha256());
      }
    }
    root.put("calculation_report_sha256", SourceFile.of(storedReport.getBytes(StandardCharsets.UTF_8)).sha256());
    try {
      root.set("calculation_report", JSON.readTree(storedReport));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
    return root;
  }

  private static void contributor(ArrayNode list, Trace.Holding h) {
    list.addObject().put("instrument_id", h.instrumentId()).put("symbol", h.symbol())
        .put("gbp", h.localDriversGbp()).put("weight_pct", h.weightPct());
  }

  private static String html(JsonNode r) {
    StringBuilder b = new StringBuilder("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><title>");
    b.append(text(r, "book")).append(' ').append(text(r, "closing_session")).append("</title><style>").append(STYLE)
        .append("</style></head><body>\n<h1>").append(text(r, "book")).append("</h1>\n<p>")
        .append(text(r, "organisation")).append(". Session ").append(text(r, "opening_session")).append(" to ")
        .append(text(r, "closing_session")).append(", revision ").append(text(r, "revision")).append(".</p>\n<p class=\"q\">")
        .append(text(r, "notice")).append(" A later revision may exist. Atlas shows whether it does.</p>\n");
    for (JsonNode x : r.get("unresolved_breaches")) {
      b.append("<p class=\"note\"><strong>Unresolved limit breach.</strong> ").append(text(x, "instrument_id"))
          .append(" is ").append(rounded(x, "actual")).append("% of the book. The limit is ")
          .append(percent(x, "limit")).append("%, so it is ").append(text(x, "excess_bps"))
          .append(" basis points over. Acknowledged by ").append(text(x, "acknowledged_by"))
          .append(". Publishing does not waive it.</p>\n");
    }
    JsonNode evidence = r.get("calculation_report").path("evidence");
    if (evidence.path("external_valuation").asText().equals("SHARED_SOURCE")) {
      b.append("<p class=\"note\"><strong>External valuation not independent.</strong> It comes from the system that supplies ")
          .append("the prices or rates, so agreeing with it proves little.</p>\n");
    } else if (r.get("external_valuation").asText().equals("UNVERIFIED")) {
      b.append("<p class=\"note\"><strong>External valuation unverified.</strong> No independent valuation or P&amp;L ")
          .append("was supplied. Units and cash agree with the statement.</p>\n");
    }
    for (JsonNode f : r.get("calculation_report").path("large_flows")) {
      b.append("<p class=\"note\"><strong>Large flow.</strong> ").append(text(f, "event_id")).append(" moves ")
          .append(f.has("currency") ? text(f, "currency") : "USD").append(' ')
          .append(money(f, f.has("amount") ? "amount" : "amount_usd")).append(", which is ").append(money(f, "opening_pct"))
          .append("% of the opening value. It is counted as money moved in or out and not as profit.</p>\n");
    }
    rates(b, r.get("calculation_report"));
    JsonNode v = r.get("value");
    section(b, "Value in GBP");
    row(b, "Opening value", money(v, "opening_gbp"));
    row(b, "Net flows", money(v, "net_flow_gbp"));
    row(b, "Economic P&L", money(v, "pnl_gbp"));
    row(b, "Closing value", money(v, "closing_gbp"));
    section(b, "What moved the value, in GBP");
    r.get("drivers").forEach(d -> row(b, words(d.get("name").asText()), money(d, "gbp")));
    row(b, "Display rounding", money(r, "rounding_gbp"));
    b.append("</table>\n<p class=\"q\">Arithmetic check: the lines add up to the P&amp;L with £")
        .append(money(r, "residual_gbp")).append(" left over. This tests the calculation and not the data it was given.</p>\n");
    JsonNode c = r.get("contributors_before_currency");
    heading(b, "Largest positive contributors before currency, in GBP");
    contributors(b, c.get("largest_positive"));
    section(b, "Largest negative contributors before currency, in GBP");
    contributors(b, c.get("largest_negative"));
    JsonNode s = r.get("stress");
    section(b, "Stress in the mandate, in GBP");
    row(b, "Equity prices " + percent(s, "equity_shock") + "%", money(s, "equity_effect_gbp"));
    row(b, "Value of USD in GBP " + percent(s, "usd_in_gbp_shock") + "%", money(s, "currency_effect_gbp"));
    row(b, "Stressed value", money(s, "stressed_gbp"));
    row(b, "Change", money(s, "change_gbp"));
    b.append("</table>\n<p class=\"q\">A fixed what-if. It says nothing about how likely it is.</p>\n<h2>Reviews</h2>\n<table>");
    for (JsonNode e : r.get("reviews")) {
      b.append("<tr><th>").append(words(e.get("action").asText())).append("</th><td>").append(text(e, "actor"))
          .append(", ").append(time(e, "decided_at"));
      if (!e.get("comment").isNull()) {
        b.append("<div class=\"p\">").append(text(e, "comment")).append("</div>");
      }
      b.append("</td></tr>\n");
    }
    JsonNode p = r.get("valuation_policy");
    b.append("</table>\n<h2>Basis</h2>\n<table>");
    fact(b, "Mandate", text(p, "mandate") + ", version " + text(p, "version"));
    fact(b, "Limit for one name", percent(r, "max_weight") + "%");
    fact(b, "Translation", text(p, "translation"));
    fact(b, "Control profile", escape(words(p.get("control_profile").asText())));
    fact(b, "Opening book", escape(words(r.get("opening_book").asText())));
    fact(b, "Exchange time zone", text(r, "time_zone"));
    JsonNode gap = r.get("calculation_report").path("fx_fixing_to_close");
    if (!gap.isMissingNode()) {
      fact(b, "Rates fixed, opening session", beforeClose(gap, "opening"));
      fact(b, "Rates fixed, closing session", beforeClose(gap, "closing"));
    }
    fact(b, "Calculation method", text(r, "calculation_method"));
    fact(b, "Calculated by", text(r, "calculated_by"));
    fact(b, "Run", text(r, "run_id"));
    fact(b, "Calculation report SHA-256", text(r, "calculation_report_sha256"));
    JsonNode strengths = r.path("independence");
    if (!evidence.isMissingNode() || !strengths.isMissingNode()) {
      b.append("</table>\n<h2>What the checks rest on</h2>\n<table>");
      fact(b, "Units", level(evidence, strengths, "units"));
      fact(b, "Cash", level(evidence, strengths, "cash"));
      fact(b, "External valuation", level(evidence, strengths, "external_valuation"));
    }
    boolean generated = r.get("inputs").path(0).has("rows_declared");
    JsonNode t = r.get("timing");
    b.append("</table>\n<h2>When the data was known and received</h2>\n<table>");
    fact(b, "Knowledge cutoff, declared by the source", exact(t.get("declared_by_source").get("knowledge_cutoff")));
    fact(b, "Files received by Atlas", exact(t.get("recorded_by_atlas").get("ingested_at")));
    fact(b, "Delay", t.get("ingestion_delay_text").isNull() ? "Not available" : text(t, "ingestion_delay_text"));
    fact(b, "Calculated by Atlas", exact(t.get("recorded_by_atlas").get("calculated_at")));
    b.append("</table>\n<p class=\"q\">").append(text(t, "notice")).append("</p>\n<h2>Inputs</h2>\n<table><tr><th>File</th><th>Session</th><th>From</th>")
        .append("<th>Exported, as declared</th><th>Received").append(generated ? "" : ", as declared").append("</th></tr>\n");
    for (JsonNode i : r.get("inputs")) {
      b.append("<tr><td>").append(text(i, "file")).append("</td><td class=\"d\">").append(text(i, "session")).append("</td><td>")
          .append(text(i, "producing_system")).append("</td><td class=\"d\">").append(i.get("exported_at").isNull() ? "Not stated" : time(i, "exported_at")).append("</td><td class=\"d\">")
          .append(time(i, "received_at")).append("</td></tr>\n");
    }
    b.append("</table>\n");
    unstated(b, r.get("inputs"), "exported_at", "The source did not state when these were exported, so Atlas cannot "
        + "tell whether that was too early");
    unstated(b, r.get("inputs"), "rows_declared", "The source did not state how many rows these have, so there is "
        + "nothing to compare the count with");
    for (JsonNode i : r.get("inputs")) {
      if (i.hasNonNull("complete_confirmed_by")) {
        b.append("<p class=\"q\">").append(text(i, "file")).append(" is complete according to ")
            .append(text(i, "complete_confirmed_by")).append(" and not to its source.</p>\n");
      }
    }
    for (JsonNode i : r.get("inputs")) {
      if (i.has("original_name")) {
        b.append("<p class=\"q\">").append(text(i, "file")).append(" was made from ").append(text(i, "original_name"))
            .append(" with the mapping ").append(text(i, "mapping_version")).append(".</p>\n");
      }
    }
    return b.append("</body></html>\n").toString();
  }

  /** Names the files where a field is there and empty. One that is not there at all was never asked for. */
  private static void unstated(StringBuilder b, JsonNode inputs, String field, String meaning) {
    List<String> files = new ArrayList<>();
    for (JsonNode i : inputs) {
      if (i.has(field) && i.get(field).isNull()) {
        files.add(text(i, "file"));
      }
    }
    if (!files.isEmpty()) {
      b.append("<p class=\"q\">").append(meaning).append(": ").append(String.join(", ", files)).append(".</p>\n");
    }
  }

  /** Only reports of a method with an FX policy have any of this. */
  private static void rates(StringBuilder b, JsonNode report) {
    for (JsonNode c : report.path("carried_rates")) {
      b.append("<p class=\"note\"><strong>Older exchange rate.</strong> The session of ").append(text(c, "session"))
          .append(" uses the ").append(text(c, "currency")).append(" rate of ").append(text(c, "fixed_on")).append(", ")
          .append(c.get("age_days").asInt()).append(c.get("age_days").asInt() == 1 ? " day" : " days").append(" old, because nothing was fixed on ").append(text(c, "session")).append(".</p>\n");
    }
    for (JsonNode l : report.path("late_rates")) {
      b.append("<p class=\"note\"><strong>Late exchange rate.</strong> The ").append(text(l, "currency"))
          .append(" rate for ").append(text(l, "session")).append(" was published ")
          .append(Timing.words(Duration.parse(l.get("published_after").asText()), "the fixing")).append(".</p>\n");
    }
    for (JsonNode c : report.path("fx_policy_changes")) {
      b.append("<p class=\"note\"><strong>FX policy changed.</strong> ").append(words(c.get("setting").asText()))
          .append(" was ").append(text(c, "before")).append(" at the opening and is ").append(text(c, "after"))
          .append(" at the close. Part of the currency effect can come from that.</p>\n");
    }
    if (report.path("currency_effects").size() > 0) {
      section(b, "Effect of each currency");
      report.get("currency_effects").forEach(e -> row(b, text(e, "currency") + " at the opening, effect in "
          + text(e, "base_currency"), money(e, "effect")));
    }
    if (report.path("cash").size() > 0) {
      section(b, "Cash at the close, in its own currency");
      report.get("cash").forEach(c -> row(b, text(c, "currency") + (c.get("overdraft").isNull() ? ""
          : ", may be overdrawn by " + money(c, "overdraft")), money(c, "expected")));
    }
  }

  private static String beforeClose(JsonNode gap, String session) {
    return Timing.words(Duration.parse(gap.get(session).asText()).negated(), "the close");
  }

  /** What the registered sources say, or else what the sender declared. */
  private static String level(JsonNode evidence, JsonNode strengths, String check) {
    JsonNode then = strengths.path(check).path("when_calculated");
    String declared = switch (evidence.path(check).asText()) {
      case "DECLARED" -> "Agrees. Independence is declared by the sender and not confirmed";
      case "SHARED_SOURCE" -> "Agrees, but shares its source with the prices or rates";
      default -> then.path("level").asText().equals("UNKNOWN") ? "Independence is unknown" : "Nothing to compare with";
    };
    String text = then.isMissingNode() ? declared : words(then, declared);
    JsonNode later = strengths.path(check).path("when_published");
    return later.isMissingNode() ? text
        : text + ". When published: " + words(later, "Independence is not confirmed");
  }

  private static String words(JsonNode strength, String unknown) {
    String reason = ". " + text(strength, "reason");
    return switch (strength.get("level").asText()) {
      case "INDEPENDENT" -> "Independent" + reason;
      case "SHARED_SOURCE" -> "Shares a source, so agreeing proves little" + reason;
      case "SAME_PARTY" -> "Same party, so only a check of consistency" + reason;
      case "UNKNOWN" -> unknown + reason;
      default -> unknown;
    };
  }

  /** Ends the table before it, if any, and starts another. */
  private static void section(StringBuilder b, String title) {
    if (!title.equals("Value in GBP")) {
      b.append("</table>\n");
    }
    heading(b, title);
  }

  private static void heading(StringBuilder b, String title) {
    b.append("<h2>").append(escape(title)).append("</h2>\n<table>");
  }

  private static void row(StringBuilder b, String name, String amount) {
    b.append("<tr><th>").append(escape(name)).append("</th><td class=\"n\">").append(amount).append("</td></tr>\n");
  }

  /** The value has been escaped already. */
  private static void fact(StringBuilder b, String name, String value) {
    b.append("<tr><th>").append(escape(name)).append("</th><td>").append(value).append("</td></tr>\n");
  }

  private static void contributors(StringBuilder b, JsonNode list) {
    if (list.isEmpty()) {
      row(b, "None", "");
    }
    list.forEach(h -> row(b, h.get("symbol").isNull() ? h.get("instrument_id").asText()
        : h.get("symbol").asText() + " " + h.get("instrument_id").asText(), money(h, "gbp")));
  }

  private static String words(String code) {
    return Character.toUpperCase(code.charAt(0)) + code.substring(1).replace('_', ' ').toLowerCase(Locale.ROOT);
  }

  private static String money(JsonNode node, String field) {
    BigDecimal amount = new BigDecimal(node.get(field).asText());
    return String.format(Locale.ROOT, "%,.2f", amount).replace('-', '−');
  }

  private static String percent(JsonNode node, String field) {
    BigDecimal percent = new BigDecimal(node.get(field).asText()).movePointRight(2);
    return (percent.signum() == 0 ? BigDecimal.ZERO : percent.stripTrailingZeros()).toPlainString().replace('-', '−');
  }

  /** For reading. The JSON has every digit. */
  private static String rounded(JsonNode node, String field) {
    return new BigDecimal(node.get(field).asText()).movePointRight(2).setScale(2, RoundingMode.HALF_EVEN)
        .toPlainString();
  }

  private static String time(JsonNode node, String field) {
    String instant = node.get(field).asText();
    return instant.substring(0, 10) + " " + instant.substring(11, 16) + " UTC";
  }

  /** To the last digit, unlike time(). */
  private static String exact(JsonNode instant) {
    return instant.isNull() ? "Not available" : escape(instant.asText().replace('T', ' ').replace("Z", " UTC"));
  }

  private static @Nullable String text(@Nullable Object value) {
    return value == null ? null : value.toString();
  }

  private static String text(JsonNode node, String field) {
    return escape(node.get(field).asText());
  }

  /** Names, IDs and comments come from files and people, so none of them may become markup. */
  private static String escape(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  private static String styleHash() {
    try {
      return Base64.getEncoder().encodeToString(
          MessageDigest.getInstance("SHA-256").digest(STYLE.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
