package atlas.domain;

import java.math.BigDecimal;

/**
 * One closing holding in its own currency and, unrounded, in the base currency. What it contributed is market +
 * execution + income - fees + taxes, before any effect of the currency.
 */
public record Holding(
    String instrumentId, BigDecimal units, Money value, Money contribution, BigDecimal baseValue, BigDecimal baseContribution) {}
