# Multi-currency domain

Formulas and a worked example are in the [methodology](03-methodology.md#several-currencies). This document defines the types and rules.

## Seven different things

| Role | Belongs to | Example |
|---|---|---|
| Instrument currency | Listing | GBP |
| Quotation unit | Listing | GBX, 1/100 of GBP |
| Trade currency | Trade | USD |
| Settlement currency | Trade | GBP, if the broker converts |
| Cash account currency | Balance | EUR |
| Base currency | Book. Limits and P&L are measured in it | GBP |
| Reporting currency | Report. A translation of base figures | EUR |

GBX is a unit and never a currency. There is no GBX balance and no GBX exchange rate.

## Types

**Built** in the calculation, as a draft of method 3. Shares can be in dollars or pounds, quoted in pounds or pence. Cash can be in both, with conversions between them.

```java
record Currency(String code) {}                            // from a registered list
record QuotationUnit(String code, Currency currency, BigDecimal perUnit) {}  // GBX, GBP, 0.01
record Money(BigDecimal amount, Currency currency) {}      // adding two currencies is an error
record Quote(BigDecimal value, QuotationUnit unit) {}      // toPrice() is the only way to Money
interface FxTable { Currency base(); BigDecimal toBase(Currency c); }  // one coherent fixing, exactly 1 for the base
```

`FxFix`, whose two fields are USD and GBP per euro, is one implementation of `FxTable`, and `FxRates` the one for any number of currencies. A field name with `Usd` or `Gbp` stays only in method 1.

Adding a currency means registering it with its minor unit and an FX source. No calculation code changes. Displayed decimals follow the minor unit, while calculations keep every digit.

## Rules

| Rule | Text |
|---|---|
| M1 | Cash is held per currency and account. Each balance is replayed and compared separately. A book has one balance per currency so far, because the files name no account |
| M2 | A surplus in one currency never offsets a shortfall in another |
| M3 | A quote is turned into money once, when an accepted set becomes the input of the calculation. The file keeps the original value and unit, and the report shows both |
| M4 | A price more than 50 times or less than 1/50 of the previous close, without an announced action, is refused as a probable unit error (`PRICE_JUMP`). Exactly 50 times is accepted. A trade is refused if its price is that far from both closes |
| M5 | A conversion has two amounts and an optional fee. The rate is derived from them, never the reverse |
| M6 | Without both amounts, a cross-currency settlement is refused |
| M7 | Rates of one valuation come from one fixing, with crosses through the policy's base |
| M8 | A corrected rate creates a new revision of every session that used it |
| M9 | A report in another currency translates base figures at the closing rate and says so. It is not a second P&L |
| M10 | The £0.01 tolerance becomes one minor unit of the base currency |

M4 is a coarse safety net against prices in pence read as pounds, not a data quality model. It compares two closes, so a price that is wrong on both days passes. It also refuses a share that really lost 98% in a day, and there is no way around that.

## Pounds and pence

**Built** as a draft of method 3.

| File | Column | Meaning |
|---|---|---|
| Instruments | `currency` | `USD` or `GBP`. Pence is not a currency |
| Instruments | `price_unit` | How its exchange quotes it: `USD`, `GBP` or `GBX` |
| Prices | `currency` | What the number in this row counts: `USD`, `GBP` or `GBX` |

The price row decides, because it stands beside the number. So 250 `GBX` and 2.50 `GBP` are the same price, also for one share on two days. The unit must belong to the currency of the instrument.

| Situation | Treatment |
|---|---|
| The price is in another currency than the instrument | Refused |
| The instrument changes its currency between the two closes | Refused |
| The previous run closed it in another currency | The opening book differs, and the run is blocked |
| Trade, income, fee or tax on a share in pounds | In pounds. It may be paid in dollars, if the file states both amounts |
| Price of a trade in pence | Refused. Activity counts in currencies and not in units of a quote |

**Worked example.** To the [worked close](../01-product.md#4-worked-close-with-historical-observations) come 200 London shares that go from 250 to 260 pence.

| | Dollars only | With the London shares |
|---|---|---|
| Opening | £27,691.24 | £28,191.24 |
| Market | −£39.49 | −£19.49 |
| Currency | +£17.42 | +£17.42 |
| P&L | −£11.91 | +£8.09 |
| Closing | £28,485.16 | £29,005.16 |
| Weight of the US share | 75.73% | 74.37% |

The book is measured in pounds, so the London shares have no currency effect, and the shock to the dollar leaves them alone. The shock to share prices reaches all shares.

## Cash and conversions

**Built** as a draft of method 3.

| Column of activity | Meaning |
|---|---|
| `currency` | Currency of the price, fee and amount in the row. It is the currency of the instrument, if there is one |
| `other_currency`, `other_amount` | The other side of a conversion, or what a trade or payment was settled in. The sign is the effect on that balance |

| Event | Example | USD | GBP |
|---|---|---|---|
| Conversion, fee 2 in GBP | `amount` −1,610 GBP, `other_amount` 2,000 USD | +2,000 | −1,612 |
| Purchase for 986 USD, paid in pounds | `other_amount` −800 GBP | 0 | −800 |
| Dividend of 10 USD, received in pounds | `other_amount` 8 GBP | 0 | +8 |

A trade or payment in another currency is the event itself and a conversion with the same ID. What the broker's rate cost is then in the conversion line and not hidden in the result of the trade.

| Situation | Treatment |
|---|---|
| One of the two amounts or currencies is missing | Refused. Atlas does not work it out from a rate |
| Both sides have the same sign, or the same currency | Refused |
| Flow or interest with another currency | Refused. A deposit that was converted is a flow and a conversion |
| A balance falls below zero, if only for a minute | Refused, unless the policy has an `overdraft` for that currency and it suffices |
| We have a balance and the statement does not | A break, even at zero |
| The statement has one and we do not | A break, unless it states zero |
| One currency agrees and another does not | A break in that currency. Nothing is added up across currencies |

The [worked example](03-methodology.md#several-currencies) with its conversion and its P&L of £85.04 is a test in Java and in Python.

**Limits.** No rate of a conversion is checked, so a wrong amount that both the ledger and the statement contain passes. The conversion line compares with the closing rate. It therefore contains the move of the day and not only the margin of the bank. Conversions take effect when they are agreed and not when they settle.

## Calendars

A book has one valuation calendar, which decides its sessions. Each listing has its own trading calendar, and the FX policy its own fixing calendar.

| Situation on a book session | Treatment |
|---|---|
| Listing's exchange is closed | Its last close is used, marked `CARRIED` with its date |
| Exchange open, price missing | `MISSING_PRICE`. Never carried |
| No fixing that day | The FX policy decides: refuse or carry |
| Exchange closes later than the valuation time | Its close of that date is used if available by the cutoff |

This replaces the present rule that every price is observed on the session date.

## Exposure

Cash and securities both carry currency exposure. A book with sterling reporting and dollar cash has dollar risk without owning a share. Limits can name either total or securities-only exposure, and must say which.

## Order of support

1. Types and tests, with method 1 unchanged.
2. GBP and GBX listings beside USD. **Built** as a draft.
3. Several cash balances and conversions. **Built** as a draft.
4. EUR, as a third currency that proves nothing was hardcoded.
5. Other base currencies.

The existing USD to GBP example stays a permanent regression test at every step.
