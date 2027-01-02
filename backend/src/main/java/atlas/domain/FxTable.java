package atlas.domain;

import java.math.BigDecimal;

/** The rates of one fixing. */
public interface FxTable {
  Currency base();

  /** What one unit is worth in the base currency. Exactly 1 for the base itself. Refuses a currency without a rate. */
  BigDecimal toBase(Currency currency);
}
