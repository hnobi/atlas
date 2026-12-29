package atlas.domain;

import java.math.BigDecimal;

/** Closing figures in GBP computed by someone else, on compatible policies. */
public record ExternalValuation(BigDecimal bookValue, BigDecimal netFlow, BigDecimal pnl) {}
