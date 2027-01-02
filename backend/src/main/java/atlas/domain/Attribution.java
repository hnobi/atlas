package atlas.domain;

import java.math.BigDecimal;

public record Attribution(
    BigDecimal economicPnl,
    BigDecimal market,
    BigDecimal execution,
    BigDecimal income,
    BigDecimal fees,
    BigDecimal interest,
    BigDecimal taxes,
    BigDecimal currency,
    BigDecimal conversion) {

  public BigDecimal residual() {
    return economicPnl.subtract(market).subtract(execution).subtract(income).subtract(fees)
        .subtract(interest).subtract(taxes).subtract(currency).subtract(conversion);
  }
}
