# 28. Record a conversion with two amounts and no rate

Status: accepted. Built as a draft of method 3

## Context

An account exchanges pounds for dollars, or buys a dollar share and pays in pounds. Exports state such an event in different ways: two amounts, one amount with a rate, or two separate rows. A rate in an export is usually rounded, so an amount worked out from it misses the real one by some pence. Cash is compared without tolerance.

## Decision

**A conversion has two amounts.** An optional fee is in the currency of the first one. No rate is read, kept or used.

**A trade or payment settled in another currency is two things under one ID:** the event in its own currency, and a conversion of the money that it needed or brought.

**One balance for each currency,** replayed and compared alone. No figure adds up breaks of several currencies.

**If an amount is missing, the file is refused.**

**Three columns are added to the activity file, all or none.** Files with the nine old columns keep their meaning, which is dollars.

## Consequences

- The cost of a broker's rate has its own line in the P&L.
- Each side can be compared with a statement to the last digit.
- An export with one amount and a rate cannot be used. Its source has to add the second amount.
- A book cannot have two accounts in one currency yet.

## Alternatives considered

- **One amount and a rate.** The other amount would be an estimate that looks like a fact.
- **Two rows that are joined by an ID.** If one of them is missing, the file looks complete.
- **Two flows.** Costs of the exchange would disappear from the P&L, because flows are not part of it.
- **Translate the trade into the currency of the payment.** The price would no longer be the one that the exchange saw.

## Reconsider when

A real export states only one amount, or a book has several accounts in one currency.
