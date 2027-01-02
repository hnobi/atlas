package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;

/** ECB-style reference rates for one date, both quoted per euro. */
public record FxFix(BigDecimal usdPerEur, BigDecimal gbpPerEur) implements FxTable {
  public FxFix {
    require(usdPerEur.signum() > 0 && gbpPerEur.signum() > 0, "FX rate is missing or nonpositive");
  }

  /** The euro cancels: (GBP per EUR) / (USD per EUR) = GBP per USD. */
  public BigDecimal gbpPerUsd() {
    return Decimals.divide(gbpPerEur, usdPerEur);
  }

  @Override
  public Currency base() {
    return Currency.GBP;
  }

  @Override
  public BigDecimal toBase(Currency currency) {
    return switch (currency.code()) {
      case "GBP" -> BigDecimal.ONE;
      case "EUR" -> gbpPerEur;
      case "USD" -> gbpPerUsd();
      default -> throw new InvalidInputException("No rate for " + currency);
    };
  }
}
