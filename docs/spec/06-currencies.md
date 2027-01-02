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

**Built** in the calculation, as a draft of method 3. Files can still hold dollars only.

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
| M1 | Cash is held per currency and account. Each balance is replayed and compared separately |
| M2 | A surplus in one currency never offsets a shortfall in another |
| M3 | A quote is normalised once, when the canonical set is written. The original value and unit are kept |
| M4 | A price more than 50 times or less than 1/50 of the previous close, without a split, is refused as a probable unit error |
| M5 | A conversion has two amounts and an optional fee. The rate is derived from them, never the reverse |
| M6 | Without both amounts, a cross-currency settlement is refused |
| M7 | Rates of one valuation come from one fixing, with crosses through the policy's base |
| M8 | A corrected rate creates a new revision of every session that used it |
| M9 | A report in another currency translates base figures at the closing rate and says so. It is not a second P&L |
| M10 | The £0.01 tolerance becomes one minor unit of the base currency |

M4 is a coarse safety net against prices in pence read as pounds, not a data quality model.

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
2. GBP and GBX listings beside USD.
3. Several cash balances and conversions.
4. EUR, as a third currency that proves nothing was hardcoded.
5. Other base currencies.

The existing USD to GBP example stays a permanent regression test at every step.
