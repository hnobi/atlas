package atlas.domain;

import java.math.BigDecimal;

/** The unrounded result of a run in the base currency of its book. */
public record BaseFigures(
    Currency currency, BigDecimal opening, BigDecimal closing, BigDecimal flow, Attribution attribution) {}
