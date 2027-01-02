package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.domain.CloseResult;
import atlas.domain.ClosingBook;
import atlas.domain.Currency;
import atlas.domain.InvalidInputException;
import atlas.domain.OpeningCheck;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.Trace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Several cash balances and conversions. The set is the worked example of docs/spec/03-methodology.md, in which a dollar
 * is worth £0.80 at the opening and £0.81 at the close.
 */
class CashBalancesTest extends BatchSetTestBase {
  private static final Method THREE = Methods.DRAFT.choose(3);
  private static final String HEADER =
      "event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount,currency,other_currency,other_amount\n";
  private static final String DEPOSIT = "in,2025-01-03T09:00:00-05:00,1,FLOW,,,,,500,GBP,,\n";
  private static final String CONVERSION = "fx,2025-01-03T09:30:00-05:00,2,CONVERSION,,,,2,-1610,GBP,USD,2000\n";
  private static final String PURCHASE = "buy,2025-01-03T10:00:00-05:00,3,TRADE,US,5,197,1,,USD,,\n";

  @BeforeEach
  void workedExample() throws IOException {
    pinFxPolicy();
    supply("instruments.csv", "instrument_id,symbol,venue,currency,price_unit,valid_from,valid_to\n"
        + "UK,UKS,XLON,GBP,GBX,2020-01-01,\nUS,USS,XNAS,USD,USD,2020-01-01,\n", 2);
    supply("opening-positions.csv", "as_of,instrument_id,units\n2025-01-02,UK,1000\n2025-01-02,US,10\n", 2);
    supply("control-positions.csv", "as_of,instrument_id,units\n2025-01-03,UK,1000\n2025-01-03,US,15\n", 2);
    supply("opening-cash.csv", cash("2025-01-02", "GBP,5000", "USD,2000"), 2);
    supply("control-cash.csv", cash("2025-01-03", "GBP,3888", "USD,3014"), 2);
    prices("prices-opening.csv", "2025-01-02", "GBX,250", "USD,200");
    prices("prices-closing.csv", "2025-01-03", "GBX,255", "USD,198");
    replace("fx-opening.csv", "1.0321", "1");
    replace("fx-opening.csv", "0.83118", "0.80");
    replace("fx-closing.csv", "1.0299", "1");
    replace("fx-closing.csv", "0.82993", "0.81");
    activity(DEPOSIT, CONVERSION, PURCHASE);
  }

  @Test
  void theWorkedExampleAgreesLineByLine() throws IOException {
    JsonNode report = report();
    assertEquals(List.of("READY_FOR_REVIEW", "CLEAR"), List.of(report.get("status").asText(), report.get("risk_status").asText()));
    assertEquals(List.of("10700.00", "11285.04", "500.00", "85.04"), Stream.of("opening_gbp", "closing_gbp", "flow_gbp",
        "pnl_gbp").map(k -> report.get(k).asText()).toList());
    JsonNode drivers = report.get("drivers_gbp");
    assertEquals(List.of("33.80", "4.05", "0.00", "-2.81", "0.00", "0.00", "40.00", "10.00"), Stream.of("market", "execution",
        "income", "fees", "interest", "taxes", "currency", "conversion").map(k -> drivers.get(k).asText()).toList());
    assertEquals("0.00", report.get("arithmetic_check_gbp").asText());
    assertEquals("[{\"currency\":\"USD\",\"opening\":\"2000\",\"expected\":\"3014\",\"overdraft\":null},"
        + "{\"currency\":\"GBP\",\"opening\":\"5000\",\"expected\":\"3888\",\"overdraft\":null}]", report.get("cash").toString());
    assertEquals(List.of("22.60", "21.32"), List.of(report.get("holdings").get("UK").get("weight_pct").asText(),
        report.get("holdings").get("US").get("weight_pct").asText()));
    // (3,888 + 2,550 × 0.8) + (3,014 + 2,970 × 0.8) × 0.81 × 0.95
    assertEquals("10075.60", report.get("stressed_gbp").asText());
    CloseResult result = THREE.calculate(accepted());
    assertEquals(0, result.stressedGbp().compareTo(result.closingBook().stress(result.policy().shocks()).stressedGbp()));
  }

  /** The same conversion written from the dollar side, with its fee as an event of its own. */
  @Test
  void eitherSideOfAConversionMayComeFirst() throws IOException {
    String first = report().toString();
    activity(DEPOSIT, "fx,2025-01-03T09:30:00-05:00,2,CONVERSION,,,,,2000,USD,GBP,-1610\n",
        "fee,2025-01-03T09:31:00-05:00,2,FEE,,,,,-2,GBP,,\n", PURCHASE);
    JsonNode report = report();
    JsonNode before = JSON.readTree(first);
    for (String same : List.of("closing_gbp", "pnl_gbp", "drivers_gbp", "cash", "stressed_gbp", "holdings")) {
      assertEquals(before.get(same), report.get(same), same);
    }
  }

  /** £10 more and $12.35 less are worth about the same. Both are wrong. */
  @Test
  void aSurplusInOneCurrencyNeverHidesAShortfallInAnother() throws IOException {
    supply("control-cash.csv", cash("2025-01-03", "GBP,3898", "USD,3001.65"), 2);
    JsonNode report = report();
    assertEquals("BLOCKED", report.get("status").asText());
    assertEquals("[{\"kind\":\"CASH\",\"currency\":\"USD\",\"expected\":\"3014\",\"reported\":\"3001.65\"},"
        + "{\"kind\":\"CASH\",\"currency\":\"GBP\",\"expected\":\"3888\",\"reported\":\"3898\"}]", report.get("exceptions").toString());
  }

  /** A balance that the statement leaves out is not confirmed, even at zero. A stated zero asks for nothing. */
  @Test
  void aMissingBalanceIsNotZero() throws IOException {
    supply("control-cash.csv", cash("2025-01-03", "GBP,3888"), 1);
    assertEquals("[{\"kind\":\"CASH\",\"currency\":\"USD\",\"expected\":\"3014\",\"reported\":null}]",
        report().get("exceptions").toString());
    assertEquals(List.of("USD", "GBP"), trace().cash().balances().stream().map(Trace.CashBalance::currency).toList());
    assertNull(trace().cash().balances().getFirst().difference());
    assertEquals("3014", trace().cash().difference());

    // All dollars are spent, and the statement no longer mentions them.
    activity(DEPOSIT, "fx,2025-01-03T09:30:00-05:00,2,CONVERSION,,,,2,1610,GBP,USD,-2000\n");
    replace("control-positions.csv", "US,15", "US,10");
    supply("control-cash.csv", cash("2025-01-03", "GBP,7108"), 1);
    assertEquals(1, report().get("exceptions").size());
    supply("control-cash.csv", cash("2025-01-03", "GBP,7108", "USD,0.00"), 2);
    assertEquals(0, report().get("exceptions").size());

    // No pounds at all, and the bank says so.
    supply("opening-cash.csv", cash("2025-01-02", "USD,2000"), 1);
    supply("activity.csv", HEADER, 0);
    supply("control-cash.csv", cash("2025-01-03", "USD,2000", "GBP,0"), 2);
    assertEquals(0, report().get("exceptions").size());
    supply("control-cash.csv", cash("2025-01-03", "USD,2000", "GBP,0.01"), 2);
    assertEquals("[{\"kind\":\"CASH\",\"currency\":\"GBP\",\"expected\":null,\"reported\":\"0.01\"}]",
        report().get("exceptions").toString());
  }

  // --- Paid in another currency ---

  /** The broker takes £800 for shares that cost $986. At the close that is 986 × 0.81 − 800 = −£1.34. */
  @Test
  void aTradePaidInAnotherCurrencyIsATradeAndAConversion() throws IOException {
    activity("buy,2025-01-03T10:00:00-05:00,3,TRADE,US,5,197,1,,USD,GBP,-800\n");
    supply("control-cash.csv", cash("2025-01-03", "GBP,4200", "USD,2000"), 2);
    JsonNode report = report();
    assertEquals(0, report.get("exceptions").size(), report.get("exceptions").toString());
    assertEquals(List.of("4.05", "-0.81", "-1.34"), Stream.of("execution", "fees", "conversion")
        .map(k -> report.get("drivers_gbp").get(k).asText()).toList());
    assertEquals(List.of("SETTLEMENT USD 986 2986", "TRADE USD -986 2000", "SETTLEMENT GBP -800 4200"), steps());
    assertEquals(List.of("buy GBP -800 -800.00", "buy USD 986 798.66"), lines("CONVERSION"));
  }

  @Test
  void aSaleIsPaidOutBeforeItIsConverted() throws IOException {
    supply("opening-cash.csv", cash("2025-01-02", "GBP,5000"), 1);
    activity("sell,2025-01-03T10:00:00-05:00,3,TRADE,US,-5,197,1,,USD,GBP,790\n");
    replace("control-positions.csv", "US,15", "US,5");
    supply("control-cash.csv", cash("2025-01-03", "GBP,5790", "USD,0"), 2);
    JsonNode report = report();
    assertEquals(0, report.get("exceptions").size(), report.get("exceptions").toString());
    assertEquals(List.of("TRADE USD 984 984", "SETTLEMENT USD -984 0", "SETTLEMENT GBP 790 5790"), steps());
    assertEquals("-7.04", report.get("drivers_gbp").get("conversion").asText());
  }

  @Test
  void aDividendAndATaxCanArriveInAnotherCurrency() throws IOException {
    activity("div,2025-01-03T10:00:00-05:00,1,INCOME,US,,,,100,USD,GBP,80\n",
        "tax,2025-01-03T10:00:00-05:00,2,TAX,US,,,,-15,USD,GBP,-12\n");
    append("actions.csv", "2025-01-03,US,CASH_DIVIDEND,ca-1");
    replace("control-positions.csv", "US,15", "US,10");
    supply("control-cash.csv", cash("2025-01-03", "GBP,5068", "USD,2000"), 2);
    JsonNode report = report();
    assertEquals(0, report.get("exceptions").size(), report.get("exceptions").toString());
    assertEquals(List.of("81.00", "-12.15", "-0.85"), Stream.of("income", "taxes", "conversion")
        .map(k -> report.get("drivers_gbp").get(k).asText()).toList());
    assertEquals("52.65", report.get("holdings").get("US").get("local_drivers_gbp").asText());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "CONVERSION,,,,2,-1610,GBP,USD, | INVALID_VALUE | other_amount",
      "CONVERSION,,,,2,-1610,GBP,,2000 | INVALID_VALUE | other_currency",
      "CONVERSION,,,,2,,GBP,USD,2000 | INVALID_VALUE | amount",
      "CONVERSION,,,,2,-1610,GBP,USD,-2000 | INVALID_VALUE | other_amount",
      "CONVERSION,,,,2,0,GBP,USD,2000 | INVALID_VALUE | other_amount",
      "CONVERSION,,,,2,-1610,GBP,USD,0 | INVALID_VALUE | other_amount",
      "CONVERSION,,,,2,-1610,GBP,GBP,2000 | INVALID_VALUE | other_currency",
      "CONVERSION,,,,-2,-1610,GBP,USD,2000 | INVALID_VALUE | fee",
      "CONVERSION,,,,2,-1610,GBX,USD,2000 | UNSUPPORTED_VALUE | currency",
      "CONVERSION,,,,2,-1610,GBP,EUR,2000 | UNSUPPORTED_VALUE | other_currency",
      "CONVERSION,US,,,2,-1610,GBP,USD,2000 | UNEXPECTED_VALUE | instrument_id",
      "CONVERSION,,,1.24,2,-1610,GBP,USD,2000 | UNEXPECTED_VALUE | price",
      "TRADE,US,5,197,1,,USD,GBP, | INVALID_VALUE | other_amount",
      "TRADE,US,5,197,1,,USD,,-800 | INVALID_VALUE | other_currency",
      "TRADE,US,5,197,1,,USD,GBP,800 | INVALID_VALUE | other_amount",
      "TRADE,US,5,160,1,,GBP,, | INVALID_VALUE | currency",
      "TRADE,UK,5,255,1,,GBP,, | PRICE_JUMP | price",
      "FLOW,,,,,500,GBP,USD, | UNEXPECTED_VALUE | other_currency",
      "INTEREST,,,,,5,GBP,,6 | UNEXPECTED_VALUE | other_amount",
      "FLOW,,,,,500,,, | UNSUPPORTED_VALUE | currency"})
  void whatIsNotStatedIsRefused(String event, Code code, String column) throws IOException {
    activity("x,2025-01-03T09:30:00-05:00,2," + event + "\n");
    List<Problem> problems = set(THREE).problems();
    assertEquals(List.of(code + " " + column), problems.stream().map(p -> p.code() + " " + p.column()).toList(),
        problems.toString());
  }

  @Test
  void aMissingAmountIsAskedForAndNotWorkedOut() throws IOException {
    activity("fx,2025-01-03T09:30:00-05:00,2,CONVERSION,,,,2,-1610,GBP,USD,\n");
    assertEquals(List.of("A payment in another currency needs its currency and both amounts. Atlas does not work one out from "
        + "a rate"), set(THREE).problems().stream().map(p -> p.message()).toList());
  }

  @Test
  void activityWithoutACurrencyIsNotSharedOutAmongBalances() throws IOException {
    supply("activity.csv", "event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount\n"
        + "in,2025-01-03T09:00:00-05:00,1,FLOW,,,,,500\n", 1);
    List<Problem> problems = set(THREE).problems();
    assertEquals(List.of(Code.INVALID_HEADER), problems.stream().map(Problem::code).toList());
    assertTrue(problems.getFirst().message().contains("currency, other_currency, other_amount"));
    replace("activity.csv", "FLOW,,,,,500", "CONVERSION,,,,,500");
    assertTrue(set(THREE).problems().stream().anyMatch(p -> p.message().startsWith("A conversion needs the columns")));
  }

  // --- Below zero ---

  /** The purchase comes before its dollars. For thirty minutes the account is overdrawn by $486. */
  @Test
  void anOverdraftNeedsThePolicy() throws IOException {
    supply("opening-cash.csv", cash("2025-01-02", "GBP,5000", "USD,500"), 2);
    activity(DEPOSIT, PURCHASE, "fx,2025-01-03T10:30:00-05:00,4,CONVERSION,,,,2,-1610,GBP,USD,2000\n");
    supply("control-cash.csv", cash("2025-01-03", "GBP,3888", "USD,1514"), 2);
    assertEquals("Event buy leaves cash negative", refused());
    editPolicy(p -> p.putObject("overdraft").put("GBP", "100000"));
    assertEquals("Event buy leaves cash negative", refused());
    editPolicy(p -> p.putObject("overdraft").put("USD", "485.99"));
    assertEquals("Event buy leaves less cash in USD than the overdraft of 485.99", refused());
    editPolicy(p -> p.putObject("overdraft").put("USD", "486"));
    JsonNode report = report();
    assertEquals("READY_FOR_REVIEW", report.get("status").asText());
    assertEquals("486", report.get("cash").get(0).get("overdraft").asText());
  }

  @Test
  void aBookMayOpenAndCloseOverdrawn() throws IOException {
    supply("opening-cash.csv", cash("2025-01-02", "GBP,5000", "USD,-100"), 2);
    supply("activity.csv", HEADER, 0);
    replace("control-positions.csv", "US,15", "US,10");
    supply("control-cash.csv", cash("2025-01-03", "GBP,5000", "USD,-100"), 2);
    assertEquals(List.of(Code.INVALID_VALUE), set(THREE).problems().stream().map(Problem::code).toList());
    editPolicy(p -> p.putObject("overdraft").put("USD", "99.99"));
    assertTrue(set(THREE).problems().getFirst().message().startsWith("Below the overdraft of 99.99"));
    editPolicy(p -> p.putObject("overdraft").put("USD", "100"));
    // 5,000 + 2,550 + (−100 + 1,980) × 0.81
    assertEquals("9072.80", report().get("closing_gbp").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"USD\": \"0\"}", "{\"USD\": \"-5\"}", "{\"USD\": 5}", "{\"GBX\": \"5\"}", "\"5\"", "[]"})
  void anOverdraftIsAPositiveAmountPerCurrency(String overdraft) throws IOException {
    JsonNode value = JSON.readTree(overdraft);
    editPolicy(p -> p.set("overdraft", value));
    assertThrows(InvalidInputException.class, () -> set(THREE));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void olderMethodsKnowNoneOfThis(int method) throws IOException {
    editManifest(m -> m.remove("fx_policy"));
    List<Problem> problems = set(Methods.DRAFT.choose(method)).problems();
    assertTrue(problems.stream().anyMatch(p -> p.code() == Code.INVALID_HEADER && p.file().equals("activity.csv")));
    assertTrue(problems.stream().anyMatch(p -> p.file().equals("opening-cash.csv") && p.message().equals("Only USD is supported")));
    editPolicy(p -> p.putObject("overdraft").put("USD", "5"));
    assertThrows(InvalidInputException.class, () -> set(Methods.DRAFT.choose(method)));
  }

  // --- The next day and the explanation ---

  @Test
  void eachBalanceOpensWhereItClosed() throws IOException {
    CloseResult today = THREE.calculate(accepted());
    assertEquals(List.of(), OpeningCheck.link(today, before(today, Map.of("USD", "2000.00", "GBP", "5000"))).findings());
    CloseResult swapped = OpeningCheck.link(today, before(today, Map.of("USD", "5000", "GBP", "2000")));
    assertEquals(2, swapped.findings().size());
    JsonNode found = report(accepted(), OpeningCheck.link(today, before(today, Map.of("USD", "2000")))).get("exceptions");
    assertEquals("[{\"kind\":\"OPENING\",\"item\":\"CASH\",\"id\":null,\"currency\":\"GBP\",\"previous_close\":\"0\",\"opening\":\"5000\"}]",
        found.toString());
  }

  @Test
  void theTraceFollowsEachBalance() throws IOException {
    Trace trace = trace();
    assertEquals(List.of("FLOW GBP 500 5500", "CONVERSION GBP -1612 3888", "CONVERSION USD 2000 4000",
        "TRADE USD -986 3014"), steps());
    assertEquals("−1610 − 2", trace.cashSteps().get(1).calculation().replace("-", "−"));
    assertEquals(List.of("fx USD 2000 1620.00", "fx GBP -1610 -1610.00"), lines("CONVERSION"));
    assertEquals(List.of("fx GBP -2 -2.00", "buy US USD -1 -0.81"), trace.lines("FEES").stream().map(l -> l.label() + " "
        + l.currency() + " " + l.local() + " " + l.gbp()).toList());
    assertEquals(List.of("MARKET", "EXECUTION", "INCOME", "FEES", "CONVERSION", "CURRENCY"),
        trace.bridge().drivers().stream().map(Trace.Driver::name).toList());
    assertEquals(List.of("500.00", "617.28"), List.of(trace.bridge().netFlowGbp(), trace.bridge().netFlowUsd()));
    Trace.Cash cash = trace.cash();
    assertEquals(List.of("USD", "3014", "0"), List.of(cash.currency(), cash.expected(), cash.difference()));
    assertEquals("5000", cash.balances().get(1).opening().amount());
  }

  /** £500 is 4.67% of the opening. In dollars at the opening rate it is $625. */
  @Test
  void aLargeFlowKeepsItsCurrency() throws IOException {
    editPolicy(p -> p.put("large_flow", "0.04"));
    assertEquals("[{\"event_id\":\"in\",\"amount_usd\":\"625.00\",\"opening_pct\":\"4.67\",\"currency\":\"GBP\","
        + "\"amount\":\"500\"}]", report().get("large_flows").toString());
  }

  // --- Helpers ---

  private static String cash(String day, String... balances) {
    StringBuilder text = new StringBuilder("as_of,currency,amount,basis\n");
    for (String balance : balances) {
      text.append(day).append(',').append(balance).append(",TRADE_DATE\n");
    }
    return text.toString();
  }

  private void prices(String file, String day, String uk, String us) throws IOException {
    String times = "," + day + "," + day + "T16:00:00-05:00," + day + "T18:00:00-05:00,";
    supply(file, "instrument_id,session_date,observed_at,available_at,currency,raw_close,source_id\n"
        + "UK" + times + uk + ",px\nUS" + times + us + ",px\n", 2);
  }

  private void activity(String... events) throws IOException {
    supply("activity.csv", HEADER + String.join("", events), events.length);
  }

  private static ClosingBook before(CloseResult today, Map<String, String> cash) {
    Map<Currency, BigDecimal> balances = new java.util.HashMap<>();
    cash.forEach((currency, amount) -> balances.put(new Currency(currency), new BigDecimal(amount)));
    return new ClosingBook(today.book().start(), true, balances,
        Map.of("UK", new BigDecimal("1000"), "US", new BigDecimal("10")),
        Map.of("UK", new BigDecimal("2.5"), "US", new BigDecimal("200")),
        Map.of("UK", Currency.GBP, "US", Currency.USD), today.book().openingFx());
  }

  private List<String> steps() {
    return trace().cashSteps().stream().map(s -> s.type() + " " + s.currency() + " " + s.effect() + " " + s.balance()).toList();
  }

  private List<String> lines(String driver) {
    return trace().lines(driver).stream().map(l -> l.label() + " " + l.local() + " " + l.gbp()).toList();
  }

  private String refused() {
    ValidationResult set = accepted();
    return assertThrows(InvalidInputException.class, () -> THREE.calculate(set)).getMessage();
  }

  private Trace trace() {
    ValidationResult set = accepted();
    return new Trace(set, THREE.calculate(set));
  }

  private ValidationResult set(Method method) {
    return method.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), true);
  }

  private ValidationResult accepted() {
    ValidationResult set = set(THREE);
    assertEquals(List.of(), set.problems());
    return set;
  }

  private JsonNode report() {
    ValidationResult set = accepted();
    return report(set, THREE.calculate(set));
  }

  private ObjectNode report(ValidationResult set, CloseResult result) {
    return new BatchSession(THREE, SourceFile.read(dir.resolve("manifest.json")), set, result, null).report();
  }
}
