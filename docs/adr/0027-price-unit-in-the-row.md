# 27. Let the price row say what its number counts

Status: accepted. Built as a draft of method 3

## Context

London quotes most shares in pence and some in pounds. A price of 250 is then £2.50 or £250. The file of instruments says how an exchange quotes a share, but price files come from other sources, and some of them convert.

## Decision

**The `currency` column of a price row names the unit:** `USD`, `GBP` or `GBX`. The price unit of the instrument describes the listing and decides nothing.

**A price becomes money in one place,** when an accepted set is turned into the input of the calculation. The file stays as it was sent. The report shows the quoted price, its unit and the converted price.

**A price 50 times above or below the previous close is refused.** An announced corporate action explains it.

**Later sessions compare money.** 260 pence on Friday and £2.60 on Monday are the same opening price.

## Consequences

- Two sources can quote one share differently.
- A wrong unit in the first session is not noticed, and neither is one that is wrong on both days.
- A share that really falls by more than 98% in a day stops the close. No setting lets it through.

## Alternatives considered

- **Take the unit from the instrument.** One wrong line there would be wrong for every price, and a source that converts could not be used.
- **Refuse a unit that differs from the listing.** It would catch some mistakes on the first day, but also refuse correct prices in pounds.
- **Guess the unit from the size of the number.** Both readings are possible for many shares.
- **Convert the file when it arrives.** The stored file would no longer be what the source sent.

## Reconsider when

A provider is connected whose documents state its units, or real books show that the limit of 50 stops true prices.
