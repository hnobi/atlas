package atlas.domain;

import java.math.BigDecimal;

/** The equity effect is taken at the baseline rate. The currency effect then falls on the shocked book. */
public record StressResult(BigDecimal baselineGbp, BigDecimal equityEffectGbp, BigDecimal currencyEffectGbp) {
  public BigDecimal changeGbp() {
    return equityEffectGbp.add(currencyEffectGbp);
  }

  public BigDecimal stressedGbp() {
    return baselineGbp.add(changeGbp());
  }
}
