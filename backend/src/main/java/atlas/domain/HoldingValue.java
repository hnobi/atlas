package atlas.domain;

import java.math.BigDecimal;

/** One closing holding and what it contributed locally: market + execution + income - fees + taxes. */
public record HoldingValue(String instrumentId, BigDecimal units, BigDecimal valueUsd, BigDecimal localPnlUsd) {}
