# 0001. Calculate exactly and round only for display

Status: accepted

## Context

Rounding each P&L driver to pence and adding them up can miss the rounded total by a penny. In the included example it does. A limit can also be broken by less than two decimals show.

## Decision

Amounts are `BigDecimal` values read from text. Adding, subtracting and multiplying are exact. Division keeps 42 digits. Figures are rounded to two places, half to even, only when they are shown. Limits are compared before rounding.

## Consequences

- The penny is shown as its own line, "Display rounding", and is not mistaken for an unexplained difference.
- Amounts travel as strings in JSON, and the browser never recalculates them.
- It is slower than floating point. At 10,000 holdings the calculation has not been the bottleneck.

## Alternative considered

Binary floating point with a tolerance. It would need a defended tolerance for every comparison.
