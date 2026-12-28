package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The closing statement from an independent source. It is compared with the ledger, never fed into it. */
public record Control(BigDecimal cash, Map<String, BigDecimal> units) {
  public Control {
    units = Collections.unmodifiableMap(new LinkedHashMap<>(units));
    units.forEach((id, u) -> require(u.signum() >= 0, "Reported position is negative: " + id));
  }
}
