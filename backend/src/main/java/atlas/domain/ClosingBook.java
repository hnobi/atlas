package atlas.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the next session needs from this one. Each price is in the currency of its instrument.
 * Verified means the data was not blocked.
 */
public record ClosingBook(
    LocalDate session,
    boolean verified,
    Map<Currency, BigDecimal> cash,
    Map<String, BigDecimal> units,
    Map<String, BigDecimal> prices,
    Map<String, Currency> currencies,
    FxFix fx) {
  public ClosingBook {
    cash = Currency.ordered(cash);
    units = Collections.unmodifiableMap(new LinkedHashMap<>(units));
    prices = Map.copyOf(prices);
    currencies = Map.copyOf(currencies);
  }

  public StressResult stress(Shocks shocks) {
    Map<Currency, BigDecimal> equity = new LinkedHashMap<>();
    cash.keySet().forEach(c -> equity.put(c, BigDecimal.ZERO));
    units.forEach((id, held) -> equity.merge(currencies.get(id), held.multiply(prices.get(id)), BigDecimal::add));
    return Stress.explain(equity.entrySet().stream().map(e -> new Stress.Part(e.getKey(),
        cash.getOrDefault(e.getKey(), BigDecimal.ZERO), e.getValue())).toList(), fx, shocks);
  }
}
