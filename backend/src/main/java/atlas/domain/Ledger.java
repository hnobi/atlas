package atlas.domain;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The closing book the journal says we should have, in one currency and units. Fees are a cost, so a charge is
 * positive. Conversion is what was received for other currencies less what was given for them.
 */
public record Ledger(
    BigDecimal cash, Map<String, BigDecimal> units, BigDecimal netFlow, BigDecimal income, BigDecimal fees,
    BigDecimal interest, BigDecimal taxes, BigDecimal conversion) {
  public Ledger {
    // Map.copyOf would lose input order, and report order must be deterministic.
    units = Collections.unmodifiableMap(new LinkedHashMap<>(units));
  }
}
