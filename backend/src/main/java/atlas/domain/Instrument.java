package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;

/** An opening position and its raw USD closes on both dates. */
public record Instrument(String id, BigDecimal openingUnits, BigDecimal openingPrice, BigDecimal closingPrice) {
  public Instrument {
    requireText(id, "Instrument id");
    require(openingUnits.signum() >= 0, "Opening position is negative: " + id);
    require(openingPrice.signum() > 0 && closingPrice.signum() > 0,
        "Price is missing or nonpositive: " + id);
  }
}
