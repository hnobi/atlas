package atlas.domain;

import java.math.BigDecimal;

/** A price as it was quoted. toPrice() is the only way to money, so the unit cannot be forgotten. */
public record Quote(BigDecimal value, QuotationUnit unit) {
  public Money toPrice() {
    return new Money(value.multiply(unit.perUnit()), unit.currency());
  }
}
