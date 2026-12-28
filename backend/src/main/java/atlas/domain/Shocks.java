package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;

/** Decimal fractions: -0.20 means equities fall 20%. The second is the change in GBP per USD. */
public record Shocks(BigDecimal equity, BigDecimal usdInGbp) {
  private static final BigDecimal TOTAL_LOSS = BigDecimal.ONE.negate();

  public Shocks {
    require(equity.compareTo(TOTAL_LOSS) >= 0, "Equity shock is below -100%");
    require(usdInGbp.compareTo(TOTAL_LOSS) > 0, "USD shock leaves a nonpositive FX rate");
  }
}
