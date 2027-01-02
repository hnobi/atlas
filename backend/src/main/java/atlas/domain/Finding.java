package atlas.domain;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Something a person must look at. Only a weight breach leaves the data trustworthy. */
public sealed interface Finding {

  /** True if the figures cannot be relied on until this is resolved. */
  default boolean blocks() {
    return true;
  }

  /** A null side means that side has no such balance. */
  record Cash(Currency currency, @Nullable BigDecimal expected, @Nullable BigDecimal reported) implements Finding {}

  /** A null side means that side has no row, which differs from a stated zero. */
  record Units(String instrumentId, BigDecimal expected, BigDecimal reported) implements Finding {}

  /**
   * The opening book differs from the previous verified close. The id is null for cash and FX, and
   * the currency for everything but cash.
   */
  record Opening(Item item, @Nullable String instrumentId, @Nullable Currency currency, BigDecimal previousClose,
      BigDecimal opening) implements Finding {
    public Opening(Item item, @Nullable String instrumentId, BigDecimal previousClose, BigDecimal opening) {
      this(item, instrumentId, null, previousClose, opening);
    }

    public enum Item { CASH, UNITS, PRICE, USD_PER_EUR, GBP_PER_EUR }
  }

  /** An instrument changed its currency between two closes, so its price cannot be compared. */
  record OpeningCurrency(String instrumentId, Currency previousClose, Currency opening) implements Finding {}

  /** There is no usable previous close to open from. */
  record PreviousClose(Reason reason) implements Finding {
    public enum Reason { NOT_VERIFIED, SESSION_GAP }
  }

  record Residual(BigDecimal amountGbp) implements Finding {}

  /** An external party reports a different figure, although units and cash may agree. */
  record Valuation(Measure measure, BigDecimal atlasGbp, BigDecimal externalGbp) implements Finding {
    public enum Measure { BOOK_VALUE, NET_FLOW, PNL }

    public BigDecimal differenceGbp() {
      return atlasGbp.subtract(externalGbp);
    }
  }

  record Weight(String instrumentId, BigDecimal limit, BigDecimal actual) implements Finding {
    @Override
    public boolean blocks() {
      return false;
    }
  }
}
