package atlas.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Single-name exposure as a share of closing book value, cash included. */
public final class Concentration {
  private Concentration() {}

  /** For reporting. The limit test does not use this quotient. */
  public static BigDecimal weight(Holding holding, Calculation calculation) {
    return Decimals.divide(holding.baseValue(), calculation.figures().closing());
  }

  public static List<Finding> breaches(Calculation calculation, BigDecimal maxWeight) {
    // value > limit x total is the same test as value / total > limit, without rounding a division.
    BigDecimal largestAllowed = maxWeight.multiply(calculation.figures().closing());
    List<Finding> breaches = new ArrayList<>();
    for (Holding h : calculation.translatedHoldings()) {
      if (h.baseValue().compareTo(largestAllowed) > 0) {
        breaches.add(new Finding.Weight(h.instrumentId(), maxWeight, weight(h, calculation)));
      }
    }
    return List.copyOf(breaches);
  }
}
