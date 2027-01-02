package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.Map;

/** A currency from the registered list. Pence is no currency but a unit of a price, see QuotationUnit. */
public record Currency(String code) {
  /** Each with its decimals. A new one needs a line here and a source for its rates, and no other change. */
  private static final Map<String, Integer> DECIMALS = Map.of("EUR", 2, "GBP", 2, "USD", 2);

  public static final Currency EUR = new Currency("EUR");
  public static final Currency GBP = new Currency("GBP");
  public static final Currency USD = new Currency("USD");

  public Currency {
    require(DECIMALS.containsKey(code), "Only these currencies are registered: "
        + String.join(", ", DECIMALS.keySet().stream().sorted().toList()));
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
