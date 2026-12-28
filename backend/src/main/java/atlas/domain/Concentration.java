package atlas.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Single-name exposure as a share of closing book value, cash included. */
public final class Concentration {
  private Concentration() {}

  /** For reporting. The limit test does not use this quotient. */
  public static BigDecimal weight(HoldingValue holding, Valuation valuation) {
    return Decimals.divide(holding.valueUsd(), valuation.closingUsd());
  }

  public static List<Finding> breaches(Valuation valuation, BigDecimal maxWeight) {
    // value > limit x total is the same test as value / total > limit, without rounding a division.
    BigDecimal largestAllowed = maxWeight.multiply(valuation.closingUsd());
    List<Finding> breaches = new ArrayList<>();
    for (HoldingValue h : valuation.holdings()) {
      if (h.valueUsd().compareTo(largestAllowed) > 0) {
        breaches.add(new Finding.Weight(h.instrumentId(), maxWeight, weight(h, valuation)));
      }
    }
    return List.copyOf(breaches);
  }
}
