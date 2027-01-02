package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;

/** An amount in one currency. Two currencies can only be added after an exchange rate has been applied. */
public record Money(BigDecimal amount, Currency currency) {
  public Money plus(Money other) {
    require(currency.equals(other.currency), "Cannot add " + other.currency + " to " + currency);
    return new Money(amount.add(other.amount), currency);
  }

  /** In the base currency of the table. Nothing is worth nothing, so zero needs no rate. */
  public Money in(FxTable rates) {
    return new Money(amount.signum() == 0 ? BigDecimal.ZERO : amount.multiply(rates.toBase(currency)), rates.base());
  }
}
