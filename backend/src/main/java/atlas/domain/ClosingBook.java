package atlas.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the next session needs from this one. Cash is in dollars, and each price in the currency of its instrument.
 * Verified means the data was not blocked.
 */
public record ClosingBook(
    LocalDate session,
    boolean verified,
    BigDecimal cash,
    Map<String, BigDecimal> units,
    Map<String, BigDecimal> prices,
    Map<String, Currency> currencies,
    FxFix fx) {
  public ClosingBook {
    units = Collections.unmodifiableMap(new LinkedHashMap<>(units));
    prices = Map.copyOf(prices);
    currencies = Map.copyOf(currencies);
  }

  public StressResult stress(Shocks shocks) {
    Map<Currency, BigDecimal> equity = new LinkedHashMap<>(Map.of(Currency.USD, BigDecimal.ZERO));
    units.forEach((id, held) -> equity.merge(currencies.get(id), held.multiply(prices.get(id)), BigDecimal::add));
    return Stress.explain(equity.entrySet().stream().map(e -> new Stress.Part(e.getKey(),
        e.getKey().equals(Currency.USD) ? cash : BigDecimal.ZERO, e.getValue())).toList(), fx, shocks);
  }
}
