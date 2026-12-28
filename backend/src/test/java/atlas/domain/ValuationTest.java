package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A2. Expected values are hand arithmetic or the worked close in docs/01-product.md section 4. */
class ValuationTest {
  private static final FxFix PARITY = new FxFix(d("1"), d("1"));

  private static BigDecimal d(String s) {
    return new BigDecimal(s);
  }

  private static Instrument held(String id, String units, String open, String close) {
    return new Instrument(id, d(units), d(open), d(close));
  }

  private static Event trade(String id, String asset, String units, String price, String fee) {
    return new Event.Trade(id, asset, d(units), d(price), d(fee));
  }

  private static Valuation value(String cash, FxFix open, FxFix close, List<Instrument> held, Event... events) {
    return Valuation.calculate(new Book("test", LocalDate.of(2025, 1, 2), LocalDate.of(2025, 1, 3),
        d(cash), held, open, close, List.of(events)));
  }

  private static void assertNumber(String expected, BigDecimal actual) {
    assertEquals(0, d(expected).compareTo(actual), () -> "expected " + expected + " but was " + actual);
  }

  private static void assertDisplays(String expected, BigDecimal actual) {
    assertEquals(expected, Decimals.display(actual));
  }

  @Test
  void historicalCloseMatchesTheWrittenContract() {
    Valuation v = value("10000", new FxFix(d("1.0321"), d("0.83118")), new FxFix(d("1.0299"), d("0.82993")),
        List.of(held("AAPL", "100", "243.85", "243.36")),
        new Event.Flow("f", d("1000")), trade("t", "AAPL", "10", "242", "1"));
    assertNumber("34385", v.openingUsd());
    assertNumber("35348.60", v.closingUsd());
    assertNumber("-36.40", v.localPnlUsd());
    assertDisplays("27691.24", v.openingGbp());
    assertDisplays("28485.16", v.closingGbp());
    assertDisplays("805.84", v.flowGbp());
    Attribution a = v.attribution();
    assertDisplays("-11.91", a.economicPnl());
    assertDisplays("-39.49", a.market());
    assertDisplays("10.96", a.execution());
    assertDisplays("0.00", a.income());
    assertDisplays("-0.81", a.fees());
    assertDisplays("17.42", a.currency());
  }

  /** Opening 100 + 10 x 10 = 200. Closing cash 96 and 15 x 12 = 180, so 276. USD to GBP 0.8 then 0.5. */
  @Test
  void everyDriverAgreesWithHandArithmetic() {
    Valuation v = value("100", new FxFix(d("1.25"), d("1")), new FxFix(d("2"), d("1")),
        List.of(held("A", "10", "10", "12")),
        new Event.Flow("f", d("50")), trade("t", "A", "5", "11", "1"), new Event.Income("i", "A", d("2")));
    assertNumber("276", v.closingUsd());
    assertNumber("26", v.localPnlUsd());
    Attribution a = v.attribution();
    assertNumber("-47", a.economicPnl()); // 138 - 160 - 25
    assertNumber("10", a.market()); // 10 x 2 x 0.5
    assertNumber("2.5", a.execution()); // 5 x 1 x 0.5
    assertNumber("1", a.income());
    assertNumber("-0.5", a.fees());
    assertNumber("-60", a.currency()); // 200 x -0.3
    assertNumber("0", a.residual());
  }

  @Test
  void sellingAboveTheCloseIsAPositiveExecutionEffect() {
    Valuation v = value("0", PARITY, PARITY, List.of(held("A", "2", "110", "110")), trade("t", "A", "-1", "120", "0"));
    assertNumber("10", v.attribution().execution());
    assertNumber("10", v.attribution().economicPnl());
  }

  @Test
  void withdrawalLowersValueWithoutALoss() {
    Valuation v = value("200", PARITY, PARITY, List.of(), new Event.Flow("f", d("-50")));
    assertNumber("150", v.closingGbp());
    assertNumber("0", v.attribution().economicPnl());
  }

  @Test
  void depositDoesNotChangeLocalProfit() {
    List<Instrument> held = List.of(held("A", "3", "10", "11"));
    Valuation without = value("50", PARITY, new FxFix(d("2"), d("1")), held);
    Valuation with = value("50", PARITY, new FxFix(d("2"), d("1")), held, new Event.Flow("f", d("777")));
    assertNumber("3", without.localPnlUsd());
    assertNumber("3", with.localPnlUsd());
    assertNumber(without.attribution().economicPnl().toPlainString(), with.attribution().economicPnl());
  }

  @Test
  void closingAPositionKeepsItsExecutionEffect() {
    Valuation v = value("0", PARITY, PARITY, List.of(held("A", "4", "10", "12")), trade("t", "A", "-4", "11", "1"));
    HoldingValue h = v.holdings().getFirst();
    assertNumber("0", h.units());
    assertNumber("0", h.valueUsd());
    assertNumber("-4", v.attribution().execution()); // -4 x (12 - 11)
    assertNumber("3", h.localPnlUsd()); // market 8, execution -4, fee -1
  }

  @Test
  void cashOnlyBookMovesOnlyWithCurrency() {
    Valuation v = value("100", new FxFix(d("1.25"), d("1")), new FxFix(d("2"), d("1")), List.of());
    assertNumber("-30", v.attribution().economicPnl());
    assertNumber("-30", v.attribution().currency());
  }

  @Test
  void holdingContributionsPlusCurrencyExplainThePortfolio() {
    Valuation v = value("5000", new FxFix(d("1.0321"), d("0.83118")), new FxFix(d("1.0299"), d("0.82993")),
        List.of(held("A", "10.5", "101.37", "99.123456"), held("B", "7", "33.3", "35.01")),
        trade("1", "A", "-3.25", "100.01", "0.35"), trade("2", "B", "12", "34.44", "1.10"),
        new Event.Income("3", "B", d("4.21")), new Event.Flow("4", d("-250.75")));
    BigDecimal local = v.holdings().stream().map(HoldingValue::localPnlUsd).reduce(BigDecimal.ZERO, BigDecimal::add);
    assertNumber(v.localPnlUsd().toPlainString(), local);
    assertNumber(v.attribution().economicPnl().toPlainString(),
        local.multiply(v.closingFx()).add(v.attribution().currency()));
    assertNumber("0", v.attribution().residual());
  }

  @Test
  void refusesUnusableInputs() {
    assertThrows(InvalidInputException.class, () -> held("A", "1", "0", "1"));
    assertThrows(InvalidInputException.class, () -> held("A", "1", "1", "-1"));
    assertThrows(InvalidInputException.class, () -> new FxFix(d("0"), d("1")));
    assertThrows(InvalidInputException.class, () -> new FxFix(d("1"), d("0")));
    Instrument a = held("A", "1", "1", "1");
    assertThrows(InvalidInputException.class, () -> value("1", PARITY, PARITY, List.of(a, a)));
    assertThrows(InvalidInputException.class, () -> value("0", PARITY, PARITY, List.of()));
    LocalDate day = LocalDate.of(2025, 1, 3);
    assertThrows(InvalidInputException.class,
        () -> new Book("test", day, day, d("1"), List.of(), PARITY, PARITY, List.of()));
  }

  @Test
  void displayRoundsHalfEvenAndNeverShowsNegativeZero() {
    assertDisplays("0.12", d("0.125"));
    assertDisplays("0.14", d("0.135"));
    assertDisplays("0.00", d("-0.004"));
  }
}
