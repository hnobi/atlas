# Financial instrument master

A source may call a share by its ISIN, its ticker or its own code. If Atlas took each name as it is, one share could be counted as two holdings, which understates its weight.

**Built:** instruments with listings and dated names, proposed by one person and confirmed by another, and their lookup in a [mapping](05-data-integration.md#mapping). **Not built:** issuers as entities of their own, classifications, corporate actions, trading calendars and trading dates of a listing.

## Model

```mermaid
erDiagram
    ISSUER ||--o{ INSTRUMENT : issues
    INSTRUMENT ||--o{ LISTING : "trades as"
    INSTRUMENT ||--o{ INSTRUMENT_IDENTIFIER : "known by"
    LISTING ||--o{ LISTING_IDENTIFIER : "known by"
    INSTRUMENT ||--o{ CLASSIFICATION : "classified as"
    INSTRUMENT ||--o{ CORPORATE_ACTION : "affected by"
    LISTING ||--o{ PRICE_OBSERVATION : priced
```

| Entity | Main fields |
|---|---|
| Instrument | Atlas ID, name, asset class (equity, ETF, cash), issuer, country |
| Listing | Exchange (MIC), currency, quotation unit, trading calendar, primary or not, first and last trading date |
| Identifier | Scheme (ISIN, ticker with MIC, FIGI, provider code), value, source, valid from and to |
| Classification | Scheme, sector, industry, source, valid from and to |

A name has its first and last day. A change adds a version of the whole instrument, and the latest confirmed one applies. The reasons are in [decision 0025](../adr/0025-instruments.md).

## Rules

| Rule | Text |
|---|---|
| N1 | A position is held in an instrument. A price belongs to a listing |
| N2 | An ISIN identifies the security, not the exchange or currency. It alone never selects a price |
| N3 | An identifier resolves on a date. Two matches are an error for a person, never a guess |
| N4 | An unknown identifier rejects its row and is listed with its raw text. A scheduled book gets an incident. Nothing is created automatically |
| N5 | One person proposes a new or changed instrument, and another confirms it |
| N6 | Each set pins the instrument versions it used |
| N7 | Sets of methods 1 and 2 keep their own instrument file |
| N8 | A position has the name of its day. An event may also have a name of a later day, up to the session |
| N9 | A price is taken from the primary listing, in its currency or its price unit |

Sector and country schemes may be licensed. A firm's own classification can be loaded as a file. Atlas ships none.

## Corporate actions

| Action | Support | Dates needed |
|---|---|---|
| Cash dividend, with withholding | Stage G | Ex, record, pay |
| Split, reverse split, cash for fractions | Stage G | Effective |
| Ticker or name change | Stage G | Effective |
| Delisting without proceeds | Holding stays at its last price, marked stale. A person decides | Last trading |
| Merger, spin-off, rights, tender, scrip, return of capital | **Unsupported.** Blocks the affected book | |

- An action has a stable ID, a source and versions. A corrected action follows the correction rules.
- Two dividends of one instrument on one date are allowed if their IDs differ. Method 1 refuses the second.
- The expected effect is calculated by Atlas and compared with what the ledger and custodian booked. A difference is an exception.
- Prices in Atlas are always raw. Adjusted series are made from raw prices and actions when a return history needs them, and are never stored as prices.
