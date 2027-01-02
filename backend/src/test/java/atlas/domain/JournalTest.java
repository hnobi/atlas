package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A1. Every expected number here was worked out by hand. */
class JournalTest {
  private static BigDecimal d(String s) {
    return new BigDecimal(s);
  }

  private static Event flow(String id, String amount) {
    return new Event.Flow(id, d(amount));
  }

  private static Event trade(String id, String asset, String units, String price, String fee) {
    return new Event.Trade(id, asset, d(units), d(price), d(fee));
  }

  private static Event income(String id, String asset, String amount) {
    return new Event.Income(id, asset, d(amount));
  }

  private static void assertNumber(String expected, BigDecimal actual) {
    assertEquals(0, d(expected).compareTo(actual), () -> "expected " + expected + " but was " + actual);
  }

  private static void assertInvalid(String cash, Map<String, BigDecimal> units, Event... events) {
    assertThrows(InvalidInputException.class, () -> Journal.replay(d(cash), units, List.of(events)));
  }

  @Test
  void workedExampleRollsForward() {
    Ledger l = Journal.replay(d("10000.00"), Map.of("AAPL", d("100")),
        List.of(flow("f", "1000"), trade("t", "AAPL", "10", "242", "1")));
    assertNumber("8579", l.cash());
    assertNumber("110", l.units().get("AAPL"));
    assertNumber("1000", l.netFlow());
    assertNumber("1", l.fees());
    assertNumber("0", l.income());
  }

  @Test
  void fractionalBuyCostsFortyAndAQuarter() {
    Ledger l = Journal.replay(d("100"), Map.of("A", d("0")), List.of(trade("t", "A", "0.5", "80", "0.25")));
    assertNumber("59.75", l.cash());
    assertNumber("0.5", l.units().get("A"));
  }

  @Test
  void severalHoldingsWithSaleIncomeWithdrawalAndFees() {
    Map<String, BigDecimal> opening = new LinkedHashMap<>();
    opening.put("B", d("5"));
    opening.put("A", d("10"));
    // 100 + 2*50-1 = 199, + 7 = 206, - 60 = 146, - (3*20+0.5) = 85.5
    Ledger l = Journal.replay(d("100"), opening, List.of(
        trade("t1", "A", "-2", "50", "1"), income("i", "B", "7"),
        flow("f", "-60"), trade("t2", "B", "3", "20", "0.5")));
    assertNumber("85.5", l.cash());
    assertNumber("8", l.units().get("A"));
    assertNumber("8", l.units().get("B"));
    assertNumber("-60", l.netFlow());
    assertNumber("7", l.income());
    assertNumber("1.5", l.fees());
    assertEquals(List.of("B", "A"), List.copyOf(l.units().keySet()), "input order is preserved");
  }

  @Test
  void closingAPositionLeavesZeroNotAMissingRow() {
    Ledger l = Journal.replay(d("0"), Map.of("A", d("4")), List.of(trade("t", "A", "-4", "10", "0")));
    assertTrue(l.units().containsKey("A"));
    assertNumber("0", l.units().get("A"));
    assertNumber("40", l.cash());
  }

  @Test
  void orderMattersBecauseCashMustCoverEachEvent() {
    Event deposit = flow("f", "100");
    Event buy = trade("t", "A", "1", "100", "0");
    assertNumber("0", Journal.replay(d("0"), Map.of("A", d("0")), List.of(deposit, buy)).cash());
    assertInvalid("0", Map.of("A", d("0")), buy, deposit);
  }

  @Test
  void splittingAFillWithTheSameTotalFeeChangesNothing() {
    Map<String, BigDecimal> units = Map.of("A", d("1"));
    Ledger one = Journal.replay(d("1000"), units, List.of(trade("t", "A", "10", "42", "1")));
    Ledger two = Journal.replay(d("1000"), units,
        List.of(trade("t1", "A", "4", "42", "0.25"), trade("t2", "A", "6", "42", "0.75")));
    assertNumber(one.cash().toPlainString(), two.cash());
    assertNumber(one.units().get("A").toPlainString(), two.units().get("A"));
    assertNumber(one.fees().toPlainString(), two.fees());
  }

  @Test
  void rejectsInvalidJournals() {
    Map<String, BigDecimal> units = Map.of("A", d("10"));
    assertInvalid("100", units, flow("x", "1"), flow("x", "1")); // duplicate id
    assertInvalid("100", units, trade("t", "A", "-11", "5", "0")); // oversell
    assertInvalid("100", units, trade("t", "Z", "1", "5", "0")); // unknown instrument
    assertInvalid("100", units, income("i", "Z", "5")); // unknown instrument
    assertInvalid("100", units, flow("f", "-100.01")); // overdrawn
    assertInvalid("-1", units); // negative opening cash
    assertInvalid("100", Map.of("A", d("-1"))); // short opening position
  }

  @Test
  void eventsRefuseMalformedValues() {
    assertThrows(InvalidInputException.class, () -> trade("t", "A", "0", "5", "0"));
    assertThrows(InvalidInputException.class, () -> trade("t", "A", "1", "0", "0"));
    assertThrows(InvalidInputException.class, () -> trade("t", "A", "1", "-5", "0"));
    assertThrows(InvalidInputException.class, () -> trade("t", "A", "1", "5", "-0.01"));
    assertThrows(InvalidInputException.class, () -> income("i", "A", "0"));
    assertThrows(InvalidInputException.class, () -> income("i", "A", "-5"));
    assertThrows(InvalidInputException.class, () -> flow(" ", "5"));
  }

  @Test
  void resultCannotBeAlteredThroughTheCallersCollections() {
    Map<String, BigDecimal> units = new LinkedHashMap<>(Map.of("A", d("1")));
    List<Event> events = new ArrayList<>();
    Ledger l = Journal.replay(d("1"), units, events);
    units.put("A", d("99"));
    assertNumber("1", l.units().get("A"));
    assertThrows(UnsupportedOperationException.class, () -> l.units().put("A", d("2")));
  }

  /** The limit itself is allowed. Going below it is not, at the opening or after an event. */
  @Test
  void anOverdraftHoldsFromTheOpeningOn() {
    BigDecimal limit = new BigDecimal("500");
    Event.Flow out = new Event.Flow("out", new BigDecimal("-0.01"));
    assertEquals(new BigDecimal("-500"), Journal.replay(new BigDecimal("-500"), Map.of(), List.of(), limit).cash());
    assertEquals("Opening cash is below the overdraft of 500", assertThrows(InvalidInputException.class,
        () -> Journal.replay(new BigDecimal("-500.01"), Map.of(), List.of(), limit)).getMessage());
    assertThrows(InvalidInputException.class, () -> Journal.replay(new BigDecimal("-500"), Map.of(), List.of(out), limit));
  }
}
