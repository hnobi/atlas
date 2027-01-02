# 0011. Calculate per currency with one coherent rate table

Status: accepted. Built as a draft of method 3. Conversions are in [0028](0028-conversions-with-two-amounts.md). Rules for the rates are in [0026](0026-fx-policy.md)

## Context

Method 1 names USD and GBP in fields, columns, checks and pages. European and UK books hold pounds, pence-quoted shares and euros.

## Decision

Values are kept per currency and translated once, with one table of rates from one fixing. Pence is a unit of a quote, converted once on entry. A conversion between currencies is an event with two amounts and its own effect in the P&L. Method 1 stays as it is, and the new calculation must give its figures for its inputs.

## Consequences

- Adding a currency adds data and not code.
- Trades settled in another currency need no special case.
- The conversion effect is a new line that users have to learn.
- About 30 Java files and six pages change. This is the largest refactoring in the plan.

## Alternatives considered

- **Convert everything to the base currency on entry.** Simple, but loses local results and cash checks per currency.
- **One book per currency.** Works today without code, but conversions look like deposits and withdrawals, and limits cannot be judged across the portfolio.

## Reconsider when

Derivatives or forwards arrive, whose exposure is not their value.
