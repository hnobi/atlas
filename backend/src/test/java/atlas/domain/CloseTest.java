package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A3. Independent checks, concentration and stress on small hand-computed books. */
class CloseTest {
  private static final FxFix PARITY = new FxFix(d("1"), d("1"));

  private static BigDecimal d(String s) {
    return new BigDecimal(s);
  }

  private static Instrument flat(String id, String units, String price) {
    return new Instrument(id, d(units), d(price), d(price));
  }

  private static Policy policy(String limit, String equityShock, String usdShock) {
    return new Policy(d(limit), new Shocks(d(equityShock), d(usdShock)));
  }

  private static Book book(String cash, Instrument... held) {
    return new Book("test", LocalDate.of(2025, 1, 2), LocalDate.of(2025, 1, 3),
        d(cash), List.of(held), PARITY, PARITY, List.of());
  }

  private static CloseResult close(Book book, Control control, Policy policy) {
    return Close.run(book, control, policy, null);
  }

  private static void assertNumber(String expected, BigDecimal actual) {
    assertEquals(0, d(expected).compareTo(actual), () -> "expected " + expected + " but was " + actual);
  }

  @Test
  void exactlyAtTheLimitIsClear() {
    CloseResult r = close(book("25", flat("A", "75", "1")), new Control(d("25"), Map.of("A", d("75"))),
        policy("0.75", "0", "0"));
    assertEquals(DataStatus.READY_FOR_REVIEW, r.dataStatus());
    assertEquals(RiskStatus.CLEAR, r.riskStatus());
    assertTrue(r.findings().isEmpty());
  }

  @Test
  void aHairAboveTheLimitIsABreachEvenWhenItDisplaysTheSame() {
    CloseResult r = close(book("24.999", flat("A", "75.001", "1")),
        new Control(d("24.999"), Map.of("A", d("75.001"))), policy("0.75", "0", "0"));
    assertEquals(DataStatus.READY_FOR_REVIEW, r.dataStatus());
    assertEquals(RiskStatus.BREACH, r.riskStatus());
    Finding.Weight w = assertInstanceOf(Finding.Weight.class, r.findings().getFirst());
    assertEquals("75.00", Decimals.display(w.actual().movePointRight(2)));
  }

  /** Total is 4e30 - 1e-24, so the weight exceeds 0.75 by less than a 42-digit quotient can hold. */
  @Test
  void theLimitTestDoesNotDependOnARoundedQuotient() {
    Instrument a = flat("A", "3000000000000000", "1000000000000000");
    Instrument b = flat("B", "999999999999999.999999999999", "1000000000000000.000000000001");
    CloseResult r = close(book("0", a, b),
        new Control(d("0"), Map.of("A", a.openingUnits(), "B", b.openingUnits())), policy("0.75", "0", "0"));
    assertEquals(RiskStatus.BREACH, r.riskStatus());
  }

  @Test
  void aDataBreakAndARiskBreachAreBothReported() {
    CloseResult r = close(book("10", flat("A", "90", "1")), new Control(d("9.99"), Map.of("A", d("89"))),
        policy("0.75", "0", "0"));
    assertEquals(DataStatus.BLOCKED, r.dataStatus());
    assertEquals(RiskStatus.PROVISIONAL, r.riskStatus());
    assertEquals(3, r.findings().size());
    assertInstanceOf(Finding.Cash.class, r.findings().get(0));
    assertInstanceOf(Finding.Units.class, r.findings().get(1));
    assertInstanceOf(Finding.Weight.class, r.findings().get(2));
  }

  @Test
  void trailingZerosAreNotADifference() {
    CloseResult r = close(book("10.00", flat("A", "1.50", "1")), new Control(d("10"), Map.of("A", d("1.5"))),
        policy("1", "0", "0"));
    assertEquals(DataStatus.READY_FOR_REVIEW, r.dataStatus());
  }

  @Test
  void rowsMissingFromEitherSideStayVisible() {
    Map<String, BigDecimal> expected = new LinkedHashMap<>();
    expected.put("A", d("5"));
    expected.put("ZERO", d("0"));
    List<Finding> found = Reconciliation.reconcile(
        new Ledger(d("1"), expected, d("0"), d("0"), d("0"), d("0"), d("0")), new Control(d("1"), Map.of("B", d("7"))));
    assertEquals(List.of(
        new Finding.Units("A", d("5"), null),
        new Finding.Units("ZERO", d("0"), null), // Missing is not the same as a stated zero.
        new Finding.Units("B", null, d("7"))), found);
  }

  @Test
  void onlyAResidualAboveOnePennyBlocks() {
    assertTrue(Reconciliation.unexplained(explaining("100", "99.99")).isEmpty());
    assertTrue(Reconciliation.unexplained(explaining("100", "100.01")).isEmpty());
    assertTrue(Reconciliation.unexplained(explaining("100", "99.989999")).isPresent());
    assertTrue(Reconciliation.unexplained(explaining("100", "100.010001")).isPresent());
  }

  private static BaseFigures explaining(String pnl, String market) {
    return new BaseFigures(Currency.GBP, d("1"), d("1"), d("0"),
        new Attribution(d(pnl), d(market), d("0"), d("0"), d("0"), d("0"), d("0"), d("0")));
  }

  @Test
  void stressShocksEquityThenCurrency() {
    Valuation v = Valuation.calculate(book("40", flat("A", "6", "10")));
    // (40 + 60 x 0.8) x 0.95 = 83.6
    assertNumber("83.6", Stress.apply(v, new Shocks(d("-0.2"), d("-0.05"))));
    assertNumber("40", Stress.apply(v, new Shocks(d("-1"), d("0"))));
    assertNumber("100", Stress.apply(v, new Shocks(d("0"), d("0"))));
  }

  @Test
  void cashIsExposedToCurrencyOnly() {
    Valuation v = Valuation.calculate(book("100"));
    assertNumber("95", Stress.apply(v, new Shocks(d("-0.2"), d("-0.05"))));
  }

  @Test
  void refusesInvalidPolicyAndControl() {
    assertThrows(InvalidInputException.class, () -> policy("0", "0", "0"));
    assertThrows(InvalidInputException.class, () -> policy("1.01", "0", "0"));
    assertThrows(InvalidInputException.class, () -> policy("0.5", "-1.01", "0"));
    assertThrows(InvalidInputException.class, () -> policy("0.5", "0", "-1"));
    assertThrows(InvalidInputException.class, () -> new Control(d("1"), Map.of("A", d("-1"))));
  }
}
