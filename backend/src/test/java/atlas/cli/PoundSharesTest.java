package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.ClosingBook;
import atlas.domain.Currency;
import atlas.domain.InvalidInputException;
import atlas.domain.OpeningCheck;
import atlas.domain.Shocks;
import atlas.domain.StressResult;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.Trace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A London share beside the dollars of the example. Only tests can reach method 3 until it is released. */
class PoundSharesTest extends BatchSetTestBase {
  private static final Method THREE = Methods.DRAFT.choose(3);
  private static final String SHARE = "GB-SHARE";

  @BeforeEach
  void pin() throws IOException {
    pinFxPolicy();
  }

  /**
   * 200 shares go from £2.50 to £2.60. To the worked close they add £500 at the opening and £20 of market, and nothing
   * to the currency effect, because the book is measured in pounds.
   */
  @ParameterizedTest
  @CsvSource({"250, GBX, 260, GBX", "2.50, GBP, 2.60, GBP", "250, GBX, 2.60, GBP", "2.5, GBP, 260.00, GBX"})
  void penceAndPoundsGiveTheSame(String before, String beforeUnit, String now, String nowUnit) throws IOException {
    share("GBX", before, beforeUnit, now, nowUnit);
    JsonNode report = report();
    assertEquals(List.of("28191.24", "29005.16", "805.84", "8.09"), List.of(report.get("opening_gbp").asText(),
        report.get("closing_gbp").asText(), report.get("flow_gbp").asText(), report.get("pnl_gbp").asText()));
    assertEquals(List.of("-19.49", "17.42", "0.00"), List.of(report.get("drivers_gbp").get("market").asText(),
        report.get("drivers_gbp").get("currency").asText(), report.get("arithmetic_check_gbp").asText()));
    JsonNode held = report.get("holdings").get(SHARE);
    assertEquals(List.of("200", "1.79", "20.00", "GBP", now, nowUnit), List.of(held.get("units").asText(),
        held.get("weight_pct").asText(), held.get("local_drivers_gbp").asText(), held.get("currency").asText(),
        held.get("quoted_price").asText(), held.get("price_unit").asText()));
    assertEquals(0, new BigDecimal("2.6").compareTo(new BigDecimal(held.get("closing_price").asText())));
    assertEquals("74.37", report.get("holdings").get(AAPL).get("weight_pct").asText());
    assertEquals(1, report.get("currency_effects").size());
  }

  /** The shock to the dollar leaves a London share alone. That to share prices does not. */
  @Test
  void onlyDollarsAreExposedToTheDollar() throws IOException {
    CloseResult dollars = THREE.calculate(accepted());
    BigDecimal shock = BigDecimal.ONE.add(dollars.policy().shocks().equity());
    share("GBX", "250", "GBX", "260", "GBX");
    CloseResult both = THREE.calculate(accepted());
    assertEquals(0, both.stressedGbp().subtract(dollars.stressedGbp()).compareTo(new BigDecimal("520").multiply(shock)));
    Shocks shocks = new Shocks(new BigDecimal("-0.5"), new BigDecimal("0.1"));
    StressResult scenario = both.closingBook().stress(shocks);
    assertEquals(0, scenario.stressedGbp().compareTo(both.calculation().stressed(shocks)));
    assertEquals(0, scenario.stressedGbp().subtract(dollars.closingBook().stress(shocks).stressedGbp())
        .compareTo(new BigDecimal("260")));
    assertEquals(0, scenario.currencyEffectGbp().compareTo(dollars.closingBook().stress(shocks).currencyEffectGbp()));
  }

  /** Without the other currency in the total, each share would look larger than it is. */
  @Test
  void limitsUseTheWholeBook() throws IOException {
    share("GBP", "250", "GBP", "250", "GBP");
    JsonNode report = report();
    assertEquals("27.49", report.get("holdings").get(AAPL).get("weight_pct").asText());
    assertEquals("63.71", report.get("holdings").get(SHARE).get("weight_pct").asText());
    editPolicy(p -> p.put("max_weight", "0.6"));
    JsonNode breach = report().get("exceptions").get(0);
    assertEquals(List.of("WEIGHT", SHARE), List.of(breach.get("kind").asText(), breach.get("id").asText()));
  }

  // --- A price in the wrong unit ---

  @Test
  void penceMarkedAsPoundsAreRefusedOnTheSecondDay() throws IOException {
    share("GBX", "250", "GBX", "260", "GBP");
    Problem problem = onlyProblem();
    assertEquals(List.of(Code.PRICE_JUMP, "prices-closing.csv", "raw_close"),
        List.of(problem.code(), problem.file(), problem.column()));
    assertEquals("More than 50 times above or below the previous close. Check whether the price is in pounds or pence",
        problem.message());
  }

  @ParameterizedTest
  @CsvSource({"1, 50, false", "1, 50.01, true", "50, 1, false", "50.01, 1, true", "3, 150, false", "150.01, 3, true"})
  void fiftyTimesIsStillAccepted(String before, String now, boolean refused) throws IOException {
    share("GBP", before, "GBP", now, "GBP");
    assertEquals(refused ? List.of(Code.PRICE_JUMP) : List.of(), codes());
  }

  @Test
  void theRuleHoldsForDollarsOfThisMethodOnly() throws IOException {
    replace("prices-closing.csv", "243.36", "24336");
    assertEquals(List.of(Code.PRICE_JUMP), codes());
    editManifest(m -> m.remove("fx_policy"));
    assertEquals(List.of(), set(Methods.DRAFT.choose(2)).problems());
  }

  /** A split of 100 for 1 explains the price. It is not modelled, so the announcement refuses the book by itself. */
  @Test
  void anAnnouncedSplitIsNotCalledAWrongUnit() throws IOException {
    share("GBX", "25000", "GBX", "250", "GBX");
    assertEquals(List.of(Code.PRICE_JUMP), codes());
    append("actions.csv", "2025-01-03," + SHARE + ",SPLIT,notices");
    assertEquals(List.of(Code.UNSUPPORTED_ACTION), codes());
  }

  // --- What does not fit ---

  @ParameterizedTest
  @CsvSource({"GBX, GBX, currency", "EUR, EUR, currency", "GBP, USD, price_unit", "USD, GBX, price_unit", "GBP, GBp, price_unit"})
  void anInstrumentHasACurrencyAndAUnitOfIt(String currency, String unit, String column) throws IOException {
    append("instruments.csv", "X,X,XLON," + currency + "," + unit + ",2020-01-01,");
    assertEquals(column, onlyProblem().column());
  }

  @Test
  void aPriceMustBeInTheCurrencyOfItsInstrument() throws IOException {
    share("GBX", "250", "GBX", "260", "USD");
    assertEquals("This price is in USD, and the instrument in GBP", onlyProblem().message());
    copyAgain();
    pinFxPolicy();
    share("GBX", "250", "GBX", "260", "EUR");
    assertEquals("Only USD, GBP and GBX for pence are supported", onlyProblem().message());
  }

  @Test
  void anInstrumentKeepsItsCurrencyBetweenTwoCloses() throws IOException {
    share("GBX", "250", "GBX", "2.60", "USD");
    replace("instruments.csv", SHARE + ",UKS,XLON,GBP,GBX,2020-01-01,\n",
        SHARE + ",UKS,XLON,GBP,GBX,2020-01-01,2025-01-02\n" + SHARE + ",UKS,XNAS,USD,USD,2025-01-03,\n");
    assertEquals("Instrument " + SHARE + " changes from GBP to USD between the two closes, which is not modelled",
        onlyProblem().message());
  }

  /** Cash is in dollars. Taking pounds from it would invent an exchange rate. */
  @ParameterizedTest
  @ValueSource(strings = {"TRADE,GB-SHARE,10,2.5,1,", "TAX,GB-SHARE,,,,-5", "FEE,GB-SHARE,,,,-5"})
  void nothingInPoundsIsPaidFromDollars(String event) throws IOException {
    share("GBX", "250", "GBX", "260", "GBX");
    append("activity.csv", "uk,2025-01-03T11:00:00-05:00,9," + event);
    replace("control-positions.csv", SHARE + ",200", SHARE + ",210");
    Problem problem = onlyProblem();
    assertEquals(List.of(Code.UNSUPPORTED_VALUE, "activity.csv", "instrument_id"),
        List.of(problem.code(), problem.file(), problem.column()));
    assertEquals(event.split(",")[0] + " of an instrument in GBP. Cash is in USD only, and a payment in another currency "
        + "is not supported yet", problem.message());
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void olderMethodsStillKnowDollarsOnly(int method) throws IOException {
    share("GBX", "250", "GBX", "260", "GBX");
    editManifest(m -> m.remove("fx_policy"));
    List<Problem> problems = set(Methods.DRAFT.choose(method)).problems();
    assertEquals(4, problems.size());
    assertTrue(problems.stream().allMatch(p -> p.code() == Code.UNSUPPORTED_VALUE && p.message().equals("Only USD is supported")));
  }

  @Test
  void theCalculationOfOlderMethodsTakesNoPounds() throws IOException {
    share("GBX", "250", "GBX", "260", "GBX");
    CloseResult result = THREE.calculate(accepted());
    assertThrows(InvalidInputException.class, () -> Close.run(result.book(), null, result.policy(), null));
  }

  // --- The next day and the explanation ---

  @Test
  void theNextSessionComparesPricesAsMoney() throws IOException {
    share("GBX", "250", "GBX", "260", "GBX");
    CloseResult today = THREE.calculate(accepted());
    ClosingBook same = before(today, "2.500", Currency.GBP);
    assertEquals(List.of(), OpeningCheck.link(today, same).findings());
    assertEquals("[Opening[item=PRICE, instrumentId=GB-SHARE, previousClose=250, opening=2.50]]",
        OpeningCheck.link(today, before(today, "250", Currency.GBP)).findings().toString());
    CloseResult other = OpeningCheck.link(today, before(today, "2.50", Currency.USD));
    assertEquals("[OpeningCurrency[instrumentId=GB-SHARE, previousClose=USD, opening=GBP]]", other.findings().toString());
    assertEquals(List.of("BREAK", "BLOCKED"), List.of(other.openingStatus().name(), other.dataStatus().name()));
  }

  @Test
  void theTraceShowsThePriceAsQuotedAndAsMoney() throws IOException {
    share("GBX", "250", "GBX", "260", "GBX");
    ValidationResult set = accepted();
    Trace trace = new Trace(set, THREE.calculate(set));
    Trace.InstrumentTrace held = trace.instrumentTrace(SHARE).orElseThrow();
    assertEquals(List.of("260", "GBX", "2.60", "GBP"), List.of(held.closingPrice().price(), held.closingPrice().unit(),
        held.closingPrice().scaledPrice(), held.closingPrice().currency()));
    assertEquals(List.of("520.00", "GBP", "520.00", "645.29"),
        List.of(held.value(), held.currency(), held.valueGbp(), held.valueUsd()));
    Trace.Line line = trace.lines("MARKET").stream().filter(l -> l.label().equals(SHARE)).findFirst().orElseThrow();
    assertEquals(List.of("200 × (2.60 − 2.50)", "20.00", "GBP", "20.00"),
        List.of(line.calculation(), line.local(), line.currency(), line.gbp()));
    assertNull(line.usd());
    Trace.Bridge bridge = trace.bridge();
    Map<String, Trace.Driver> drivers = new HashMap<>();
    bridge.drivers().forEach(d -> drivers.put(d.name(), d));
    assertNull(drivers.get("MARKET").usd());
    assertEquals("10.96", drivers.get("EXECUTION").gbp());
    assertEquals(List.of("28191.24", "29005.16", "0.00"), List.of(bridge.openingGbp(), bridge.closingGbp(), bridge.residualGbp()));
    assertEquals(List.of("35005.86", "35993.89"), List.of(bridge.openingUsd(), bridge.closingUsd()));
    Trace.Holding row = trace.holdings().get(1);
    assertEquals(List.of(SHARE, "GBP", "2.60", "520.00", "3.23"),
        List.of(row.instrumentId(), row.currency(), row.price(), row.value(), row.priceUsd()));
    assertEquals(trace.risk().stressedGbp(), report().get("stressed_gbp").asText());
  }

  // --- Helpers ---

  /** 200 shares at both closes, which the custodian confirms. */
  private void share(String unit, String before, String beforeUnit, String now, String nowUnit) throws IOException {
    append("instruments.csv", SHARE + ",UKS,XLON,GBP," + unit + ",2020-01-01,");
    append("opening-positions.csv", "2025-01-02," + SHARE + ",200");
    append("control-positions.csv", "2025-01-03," + SHARE + ",200");
    append("prices-opening.csv", SHARE + ",2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00," + beforeUnit
        + "," + before + ",px-1");
    append("prices-closing.csv", SHARE + ",2025-01-03,2025-01-03T16:00:00-05:00,2025-01-03T18:00:00-05:00," + nowUnit
        + "," + now + ",px-2");
  }

  /** What the session before would have left, with this price of the share. */
  private static ClosingBook before(CloseResult today, String price, Currency currency) {
    return new ClosingBook(LocalDate.parse("2025-01-02"), true, today.book().openingCash(),
        Map.of(AAPL, new BigDecimal("100"), SHARE, new BigDecimal("200")),
        Map.of(AAPL, new BigDecimal("243.85"), SHARE, new BigDecimal(price)),
        Map.of(AAPL, Currency.USD, SHARE, currency), today.book().openingFx());
  }

  private ValidationResult set(Method method) {
    return method.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), true);
  }

  private ValidationResult accepted() {
    ValidationResult set = set(THREE);
    assertEquals(List.of(), set.problems());
    return set;
  }

  private List<Code> codes() {
    return set(THREE).problems().stream().map(Problem::code).toList();
  }

  private Problem onlyProblem() {
    List<Problem> problems = set(THREE).problems();
    assertEquals(1, problems.size(), problems.toString());
    return problems.getFirst();
  }

  private JsonNode report() {
    ValidationResult set = accepted();
    return new BatchSession(THREE, SourceFile.read(dir.resolve("manifest.json")), set, THREE.calculate(set), null).report();
  }
}
