package atlas.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** What the next session needs from this one. Verified means the data was not blocked. */
public record ClosingBook(
    LocalDate session,
    boolean verified,
    BigDecimal cash,
    Map<String, BigDecimal> units,
    Map<String, BigDecimal> prices,
    FxFix fx) {
  public ClosingBook {
    units = Collections.unmodifiableMap(new LinkedHashMap<>(units));
    prices = Map.copyOf(prices);
  }
}
