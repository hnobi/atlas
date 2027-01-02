package atlas.domain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** The decimal policy: add, subtract and multiply exactly, divide to 42 digits, round only to display. */
public final class Decimals {
  private static final MathContext DIVISION = new MathContext(42, RoundingMode.HALF_EVEN);

  private Decimals() {}

  public static BigDecimal divide(BigDecimal numerator, BigDecimal denominator) {
    return numerator.divide(denominator, DIVISION);
  }

  /** Two decimal places, HALF_EVEN. Compare results only where the contract says so, never with a limit. */
  static BigDecimal reported(BigDecimal value) {
    return value.setScale(2, RoundingMode.HALF_EVEN);
  }

  public static String display(BigDecimal value) {
    return reported(value).toPlainString();
  }
}
