package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StressTest {
  /** Worked by hand: 100 of cash and 200 of equity at 0.5 GBP per USD. */
  @ParameterizedTest
  @CsvSource({
      "0, 0, 0, 0, 150",
      "-0.2, 0, -20, 0, 130",
      "0, 0.1, 0, 15, 165",
      "-0.2, -0.05, -20, -6.5, 123.5",
      "-1, 0, -100, 0, 50",
  })
  void theTwoEffectsExplainTheWholeChange(
      BigDecimal equity, BigDecimal usd, BigDecimal equityEffect, BigDecimal currencyEffect, BigDecimal stressed) {
    StressResult r = Stress.explain(
        new BigDecimal("100"), new BigDecimal("200"), new BigDecimal("0.5"), new Shocks(equity, usd));
    assertEquals(0, new BigDecimal("150").compareTo(r.baselineGbp()));
    assertEquals(0, equityEffect.compareTo(r.equityEffectGbp()));
    assertEquals(0, currencyEffect.compareTo(r.currencyEffectGbp()));
    assertEquals(0, stressed.compareTo(r.stressedGbp()));
  }
}
