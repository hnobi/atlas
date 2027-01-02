package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;

/** An opening position and its raw closes on both dates, for one share in the currency and never in pence. */
public record Instrument(
    String id, Currency currency, BigDecimal openingUnits, BigDecimal openingPrice, BigDecimal closingPrice) {
  public Instrument {
    requireText(id, "Instrument id");
    require(openingUnits.signum() >= 0, "Opening position is negative: " + id);
    require(openingPrice.signum() > 0 && closingPrice.signum() > 0,
        "Price is missing or nonpositive: " + id);
  }

  /** In dollars, which is all that methods 1 and 2 know. */
  public Instrument(String id, BigDecimal openingUnits, BigDecimal openingPrice, BigDecimal closingPrice) {
    this(id, Currency.USD, openingUnits, openingPrice, closingPrice);
  }
}
