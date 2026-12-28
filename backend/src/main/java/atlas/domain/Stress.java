package atlas.domain;

import java.math.BigDecimal;

/** A deterministic what-if. It says nothing about how likely the shock is. */
public final class Stress {
  private Stress() {}

  /** Book value in GBP after both shocks. Cash is exposed to the currency only. */
  public static BigDecimal apply(Valuation baseline, Shocks shocks) {
    BigDecimal cash = baseline.ledger().cash();
    BigDecimal equity = baseline.closingUsd().subtract(cash);
    return cash.add(equity.multiply(BigDecimal.ONE.add(shocks.equity())))
        .multiply(baseline.closingFx())
        .multiply(BigDecimal.ONE.add(shocks.usdInGbp()));
  }
}
