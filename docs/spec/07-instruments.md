# Financial instrument master

Today each set brings its own instrument file, and `instrument_id` is whatever the sender writes. That works for one source. With two, the same share can arrive as an ISIN and as a ticker and be counted as two holdings, which understates its weight.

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

Every row has effective dates and a recorded time. A change adds a row.

## Rules

| Rule | Text |
|---|---|
| N1 | A position is held in an instrument. A price belongs to a listing |
| N2 | An ISIN identifies the security, not the exchange or currency. It alone never selects a price |
| N3 | An identifier resolves on a date. Two matches are an error for a person, never a guess |
| N4 | An unknown identifier opens an incident with the raw text. Nothing is created automatically |
| N5 | One person proposes a new or changed instrument, and another confirms it |
| N6 | Each set pins the instrument versions it used |
| N7 | Method 1 sets keep their own instrument file |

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
