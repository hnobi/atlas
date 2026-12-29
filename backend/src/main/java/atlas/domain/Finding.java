package atlas.domain;

import java.math.BigDecimal;

/** Something a person must look at. Only a weight breach leaves the data trustworthy. */
public sealed interface Finding {

  /** True if the figures cannot be relied on until this is resolved. */
  default boolean blocks() {
    return true;
  }

  record Cash(BigDecimal expected, BigDecimal reported) implements Finding {}

  /** A null side means that side has no row, which differs from a stated zero. */
  record Units(String instrumentId, BigDecimal expected, BigDecimal reported) implements Finding {}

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
