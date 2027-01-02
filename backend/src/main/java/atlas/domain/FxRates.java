package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Rates as their source quotes them: how many units of each currency one unit of the quote base buys. The ECB quotes
 * for one euro. Any other pair is formed through the quote base.
 */
public record FxRates(LocalDate session, Currency base, Currency quoteBase, Map<String, BigDecimal> perQuoteBase)
    implements FxTable {
  public FxRates {
    perQuoteBase = Collections.unmodifiableMap(new TreeMap<>(perQuoteBase));
    require(perQuoteBase.values().stream().allMatch(r -> r.signum() > 0), "FX rate is missing or nonpositive");
    require(!perQuoteBase.containsKey(quoteBase.code()), "The quote base has no rate of its own");
  }

  @Override
  public BigDecimal toBase(Currency currency) {
    return currency.equals(base) ? BigDecimal.ONE : Decimals.divide(rate(base), rate(currency));
  }

  private BigDecimal rate(Currency currency) {
    BigDecimal rate = currency.equals(quoteBase) ? BigDecimal.ONE : perQuoteBase.get(currency.code());
    require(rate != null, "No " + currency + " rate for " + session + ", and the book has an amount that needs it");
    return rate;
  }
}
