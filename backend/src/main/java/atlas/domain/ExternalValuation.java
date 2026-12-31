package atlas.domain;

import java.math.BigDecimal;

/** Closing figures in GBP computed by someone else, on compatible policies. Sharing a source weakens them. */
public record ExternalValuation(BigDecimal bookValue, BigDecimal netFlow, BigDecimal pnl, boolean sharesASource) {
  public ExternalValuation(BigDecimal bookValue, BigDecimal netFlow, BigDecimal pnl) {
    this(bookValue, netFlow, pnl, false);
  }
}
