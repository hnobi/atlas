package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.domain.CloseResult;
import atlas.domain.InvalidInputException;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.Trace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.ValueSource;

/** F5. Fees, taxes and interest are costs or income in method 2, and never contributions. */
class CashEntriesTest extends BatchSetTestBase {
  private static final Method ONE = Methods.RELEASED.choose(1);
  private static final Method TWO = Methods.RELEASED.choose(2);
  private static final String LARGE = "large_flow";

  /** The answers were worked out by model-validation/cash_entries.py. Without figures the entries are refused. */
  @ParameterizedTest
  @CsvFileSource(resources = "/cash-entries.csv", numLinesToSkip = 1)
  void agreesWithTheSecondImplementation(String entries, String pnl, String flow, String closing, String market,
      String execution, String income, String fees, String currency, String interest, String taxes, String holding,
      String large) throws IOException {
    book(entries == null ? "" : entries);
    if (pnl == null) {
      assertRefused();
      return;
    }
    JsonNode r = report();
    assertEquals("READY_FOR_REVIEW", r.get("status").asText(), r.toString());
    assertEquals(List.of(pnl, flow, closing), texts(r, "pnl_gbp", "flow_gbp", "closing_gbp"));
    assertEquals(List.of(market, execution, income, fees, currency, interest, taxes), texts(r.get("drivers_gbp"),
        "market", "execution", "income", "fees", "currency", "interest", "taxes"));
    assertEquals("0.00", r.get("arithmetic_check_gbp").asText());
    assertEquals(holding, r.get("holdings").get(AAPL).get("local_drivers_gbp").asText());
    assertEquals(large == null ? "" : large, StreamSupport.stream(r.get("large_flows").spliterator(), false)
        .map(f -> f.get("event_id").asText() + ":" + f.get("opening_pct").asText()).collect(Collectors.joining(" ")));
    explained(r);
  }

  /** The lines behind each driver are the same money again, and so are the steps of the cash balance. */
  private void explained(JsonNode report) {
    ValidationResult set = validated(TWO);
    Trace trace = new Trace(set, TWO.calculate(set));
    Trace.Bridge bridge = trace.bridge(); // Refuses if the lines do not add up to their driver.
    for (Trace.Driver d : bridge.drivers()) {
      assertEquals(report.get("drivers_gbp").get(d.name().toLowerCase()).asText(), d.gbp(), d.name());
    }
    BigDecimal shown = bridge.drivers().stream().map(d -> new BigDecimal(d.gbp())).reduce(BigDecimal.ZERO, BigDecimal::add);
    assertEquals(new BigDecimal(bridge.pnlGbp()), shown.add(new BigDecimal(bridge.roundingGbp())));
    assertEquals(trace.cash().expected(), trace.cashSteps().getLast().balance());
  }

  @Test
  void aFeeIsFollowedToItsRow() throws IOException {
    book("custody:FEE::-5.00 adr:FEE:" + AAPL + ":-2.00 wht:TAX:" + AAPL + ":-1.50 credit:INTEREST::0.75");
    ValidationResult set = validated(TWO);
    Trace trace = new Trace(set, TWO.calculate(set));
    assertEquals(List.of("MARKET", "EXECUTION", "INCOME", "INTEREST", "FEES", "TAXES", "CURRENCY"),
        trace.bridge().drivers().stream().map(Trace.Driver::name).toList());
    assertEquals(List.of(new Trace.Line("custody", "-5.00", "-5.00", "-4.03", List.of(new Trace.Source("activity.csv", 3, 4)), "-5.00", "USD"),
        new Trace.Line("adr " + AAPL, "-2.00", "-2.00", "-1.61", List.of(new Trace.Source("activity.csv", 4, 5)), "-2.00", "USD"),
        new Trace.Line("fill-1 " + AAPL, "−1", "-1", "-0.81", List.of(new Trace.Source("activity.csv", 2, 3)), "-1", "USD")),
        trace.lines("FEES"));
    assertEquals(List.of("wht " + AAPL), trace.lines("TAXES").stream().map(Trace.Line::label).toList());
    assertEquals(List.of("credit"), trace.lines("INTEREST").stream().map(Trace.Line::label).toList());
    assertEquals(List.of("FLOW", "TRADE", "FEE", "FEE", "TAX", "INTEREST"),
        trace.cashSteps().stream().map(Trace.CashStep::type).toList());
    Trace.InstrumentTrace held = trace.instrumentTrace(AAPL).orElseThrow();
    assertEquals(List.of("TRADE", "FEE", "TAX"), held.steps().stream().map(Trace.UnitStep::type).toList());
    assertEquals("110", held.steps().getLast().unitsAfter());
    assertEquals("-39.90", held.localPnlUsd()); // Market −49.00, execution 13.60, fees −3.00, tax −1.50.
  }

  /** Method 2 always states both, so nobody has to guess what a missing line means. */
  @Test
  void theReportOfMethodTwoAlwaysNamesThem() throws IOException {
    JsonNode r = report();
    assertEquals(List.of("0.00", "0.00"), texts(r.get("drivers_gbp"), "interest", "taxes"));
    assertEquals("0.10", r.get(LARGE).asText());
    assertTrue(r.get("large_flows").isEmpty());
    ValidationResult set = validated(TWO);
    assertEquals(List.of("MARKET", "EXECUTION", "INCOME", "FEES", "CURRENCY"),
        new Trace(set, TWO.calculate(set)).bridge().drivers().stream().map(Trace.Driver::name).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"FEE", "TAX", "INTEREST"})
  void methodOneStillRefusesThem(String type) throws IOException {
    book("e:" + type + "::-5.00");
    Problem refused = onlyProblem(ONE);
    assertEquals("Only FLOW, TRADE and INCOME are supported", refused.message());
    assertEquals(List.of(), validated(TWO).problems());
  }

  @Test
  void anUnknownTypeIsRefusedAndNeverAFlow() throws IOException {
    book("e:LEVY::-5.00");
    Problem p = onlyProblem(TWO);
    assertEquals(List.of("UNSUPPORTED_VALUE", "activity.csv", 3, "type",
        "Only FLOW, TRADE, INCOME, FEE, TAX and INTEREST are supported"),
        List.of(p.code().name(), p.file(), p.row(), p.column(), p.message()));
  }

  @Test
  void eachFieldThatDoesNotBelongIsRefused() throws IOException {
    book("e:FEE::-5.00");
    replace("activity.csv", "FEE,,,,,-5.00", "FEE,,1,2,3,-5.00");
    assertEquals(List.of("units", "price", "fee"), validated(TWO).problems().stream().map(Problem::column).toList());
    copyAgain();
    book("e:INTEREST:" + AAPL + ":5.00");
    assertEquals("instrument_id", onlyProblem(TWO).column());
  }

  @ParameterizedTest
  @ValueSource(strings = {"FEE", "TAX", "INTEREST"})
  void anAmountOfZeroIsRefusedAtItsRow(String type) throws IOException {
    book("e:" + type + "::0.00");
    Problem p = onlyProblem(TWO);
    assertEquals(List.of("INVALID_VALUE", 3, "amount"), List.of(p.code().name(), p.row(), p.column()));
  }

  /** The source states the sign. A wrong one shows as twice the amount in cash. */
  @Test
  void aFeeWithTheWrongSignIsACashBreak() throws IOException {
    book("e:FEE::-5.00");
    replace("activity.csv", "-5.00", "5.00");
    JsonNode r = report();
    assertEquals("BLOCKED", r.get("status").asText());
    assertEquals(List.of("8584.00", "8574.00"), texts(r.get("exceptions").get(0), "expected", "reported"));
  }

  @Test
  void aFeeOutsideTheSessionIsListedAndNotCounted() throws IOException {
    book("e:FEE::-5.00");
    replace("activity.csv", "e,2025-01-03T11:00", "e,2025-01-03T17:00");
    replace("control-cash.csv", "8574.00", "8579.00");
    JsonNode r = report();
    assertEquals("-11.91", r.get("pnl_gbp").asText());
    assertEquals(List.of("3", "AFTER_CLOSING_CLOSE"),
        texts(r.get("inputs").get("excluded_events").get(0), "row", "reason"));
  }

  // --- The threshold of the mandate ---

  @Test
  void aBookSetsItsOwnThreshold() throws IOException {
    editPolicy(p -> p.put(LARGE, "0.02"));
    JsonNode r = report();
    assertEquals("0.02", r.get(LARGE).asText());
    assertEquals("{\"event_id\":\"flow-1\",\"amount_usd\":\"1000\",\"opening_pct\":\"2.91\"}",
        r.get("large_flows").get(0).toString());
    // It informs. The breach of the weight limit is the only finding, as before.
    assertEquals(List.of("READY_FOR_REVIEW", "BREACH"), texts(r, "status", "risk_status"));
    assertEquals(1, r.get("exceptions").size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-0.1", "1.01", "ten"})
  void anImpossibleThresholdIsRefused(String value) throws IOException {
    editPolicy(p -> p.put(LARGE, value));
    assertThrows(InvalidInputException.class, () -> validated(TWO));
  }

  @Test
  void methodOneKnowsNoThreshold() throws IOException {
    JsonNode before = close().json();
    assertFalse(before.has(LARGE) || before.has("large_flows") || before.get("drivers_gbp").has("taxes"));
    editPolicy(p -> p.put(LARGE, "0.02"));
    assertEquals("INVALID", close().json().get("status").asText());
    assertThrows(InvalidInputException.class, () -> validated(ONE));
  }

  /** Everything both methods report is the same for a set that both accept. */
  @ParameterizedTest
  @ValueSource(strings = {"batches", "batches-cash-break", "batches-next-day", "batches-valuation-break"})
  void theExamplesKeepTheirFigures(String example) throws IOException {
    SourceFile manifest = SourceFile.read(EXAMPLES.resolve(example).resolve("manifest.json"));
    InputFiles files = InputFiles.in(EXAMPLES.resolve(example));
    CloseResult one = ONE.calculate(ONE.validate(manifest, files, true));
    CloseResult two = TWO.calculate(TWO.validate(manifest, files, true));
    assertEquals(one, two);
  }

  private void assertRefused() {
    ValidationResult set = validated(TWO);
    if (set.accepted()) {
      assertThrows(InvalidInputException.class, () -> TWO.calculate(set));
    }
  }

  /** Adds entries as id:type:instrument:amount after the fill, and a statement that agrees with them. */
  private void book(String entries) throws IOException {
    List<String> lines = new ArrayList<>(Files.readAllLines(dir.resolve("activity.csv")));
    BigDecimal cash = new BigDecimal("8579.00");
    for (String entry : entries.isEmpty() ? new String[0] : entries.split(" ")) {
      String[] e = entry.split(":");
      lines.add(String.join(",", e[0], "2025-01-03T11:00:00-05:00", String.valueOf(lines.size()), e[1], e[2], "", "", "", e[3]));
      cash = cash.add(new BigDecimal(e[3]));
    }
    supply("activity.csv", String.join("\n", lines) + "\n", lines.size() - 1);
    supply("control-cash.csv", "as_of,currency,amount,basis\n2025-01-03,USD," + cash.toPlainString() + ",TRADE_DATE\n", 1);
  }

  private ValidationResult validated(Method method) {
    return method.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), true);
  }

  private Problem onlyProblem(Method method) {
    List<Problem> problems = validated(method).problems();
    assertEquals(1, problems.size(), problems.toString());
    return problems.getFirst();
  }

  private JsonNode report() {
    ValidationResult set = validated(TWO);
    return new BatchSession(TWO, SourceFile.read(dir.resolve("manifest.json")), set, TWO.calculate(set), null).report();
  }

  private static List<String> texts(JsonNode node, String... fields) {
    return List.of(fields).stream().map(f -> node.get(f).asText()).toList();
  }
}
