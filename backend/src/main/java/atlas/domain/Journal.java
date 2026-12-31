package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rolls an opening book forward through its events, in the order given. */
public final class Journal {
  private Journal() {}

  /**
   * Applies events with exact arithmetic. Cash and every holding must be nonnegative at the start
   * and after each event, not only at the end.
   */
  public static Ledger replay(BigDecimal openingCash, Map<String, BigDecimal> openingUnits, List<Event> events) {
    require(openingCash.signum() >= 0, "Opening cash is negative");
    openingUnits.forEach((id, u) -> require(u.signum() >= 0, "Opening position is negative: " + id));

    Map<String, BigDecimal> units = new LinkedHashMap<>(openingUnits);
    BigDecimal cash = openingCash;
    BigDecimal netFlow = BigDecimal.ZERO;
    BigDecimal income = BigDecimal.ZERO;
    BigDecimal fees = BigDecimal.ZERO;
    BigDecimal interest = BigDecimal.ZERO;
    BigDecimal taxes = BigDecimal.ZERO;
    Set<String> seen = new HashSet<>();

    for (Event event : events) {
      require(seen.add(event.id()), "Duplicate event id: " + event.id());
      switch (event) {
        case Event.Flow f -> {
          cash = cash.add(f.amount());
          netFlow = netFlow.add(f.amount());
        }
        case Event.Trade t -> {
          requireKnown(units, t.instrumentId(), t.id());
          BigDecimal held = units.get(t.instrumentId()).add(t.units());
          require(held.signum() >= 0, "Event " + t.id() + " sells more than is held");
          units.put(t.instrumentId(), held);
          cash = cash.subtract(t.units().multiply(t.price())).subtract(t.fee());
          fees = fees.add(t.fee());
        }
        case Event.Income i -> {
          requireKnown(units, i.instrumentId(), i.id());
          cash = cash.add(i.amount());
          income = income.add(i.amount());
        }
        case Event.CashEntry e -> {
          if (e.instrumentId() != null) {
            requireKnown(units, e.instrumentId(), e.id());
          }
          cash = cash.add(e.amount());
          switch (e.kind()) {
            case FEE -> fees = fees.subtract(e.amount());
            case INTEREST -> interest = interest.add(e.amount());
            case TAX -> taxes = taxes.add(e.amount());
          }
        }
      }
      require(cash.signum() >= 0, "Event " + event.id() + " leaves cash negative");
    }
    return new Ledger(cash, units, netFlow, income, fees, interest, taxes);
  }

  private static void requireKnown(Map<String, BigDecimal> units, String instrumentId, String eventId) {
    require(units.containsKey(instrumentId),
        "Event " + eventId + " refers to unknown instrument " + instrumentId);
  }
}
