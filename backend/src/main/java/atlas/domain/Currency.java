package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

/** A currency from the registered list. Pence is no currency but a unit of a price, see QuotationUnit. */
public record Currency(String code) {
  /** Each with its decimals. A new one needs a line here and a source for its rates, and no other change. */
  private static final Map<String, Integer> DECIMALS = Map.of("EUR", 2, "GBP", 2, "USD", 2);

  public static final Currency EUR = new Currency("EUR");
  public static final Currency GBP = new Currency("GBP");
  public static final Currency USD = new Currency("USD");

  public static final Comparator<Currency> ORDER =
      Comparator.comparing((Currency c) -> !c.code.equals("USD")).thenComparing(Currency::code);

  public Currency {
    require(DECIMALS.containsKey(code), "Only these currencies are registered: "
        + String.join(", ", DECIMALS.keySet().stream().sorted().toList()));
  }

  /** The same amounts with dollars first and the others by name, so that every report has one order. */
  static Map<Currency, BigDecimal> ordered(Map<Currency, BigDecimal> amounts) {
    Map<Currency, BigDecimal> ordered = new TreeMap<>(ORDER);
    ordered.putAll(amounts);
    return Collections.unmodifiableMap(ordered);
  }

  /** The smallest amount that can be paid, such as 0.01. */
  public BigDecimal minorUnit() {
    return BigDecimal.ONE.movePointLeft(DECIMALS.get(code));
  }

  @Override
  public String toString() {
    return code;
  }
}
