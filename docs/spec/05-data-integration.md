# Financial data integration

## Facts and evidence

| Category | Examples | Used for |
|---|---|---|
| Internal records | Opening book, trades, flows, income, fees, mandate | The ledger |
| Market data | Prices, rates, calendars, corporate actions, reference data | Valuation |
| Control records | Custodian positions and cash, external valuation | Comparison only, never an input |

## Sources

| Attribute | Notes |
|---|---|
| Name, operator, system, upstream sources | For [independence](02-business-rules.md#independence) |
| Approved roles | A source cannot supply a role it was not approved for |
| Delivery | Upload, folder, API |
| Accounting basis | Trade date or settled |
| Time behaviour | Whether export and publication times are supplied, and the zone of its local times |
| Deadline and priority | Priority only suggests. A person or the policy decides, and the run records it |
| Licence | Internal use, display, redistribution, expiry. Without display rights, values are hidden in the demo and exports |
| Credential reference | The name of a secret, never its value |
| State | Active, paused, retired |

## Intake

```mermaid
flowchart LR
    U[Upload] --> K
    F[Scheduled folder] --> K
    P[Provider API] --> K
    J[manifest.json set] --> V
    K[Raw file<br/>bytes, digest, receipt] --> D{Known format?}
    D -->|one match| M[Apply mapping]
    D -->|none or several| Q[Person chooses]
    Q --> M
    M --> W[Session workspace]
    O[(Price and FX store)] --> W
    C[(Previous close)] --> W
    W --> G{Every role filled?}
    G -->|no| L[List what is missing]
    G -->|yes| X[Canonical files and manifest]
    X --> V[Existing validator]
    V --> I[Import]
```

A **session workspace** collects the inputs of one book and closing session. It is a draft and may change. Confirming it creates an ordinary, immutable import. Files are uploaded one at a time, which also keeps each request below Cloud Run's 32 MiB limit. **Built**, also for files in another layout that have an active mapping.

### Opening book

For every session after the first, Atlas already has the previous close. The workspace offers it as the opening book, marked `CARRIED` with the run it came from. This is not a check: comparing a value with itself proves nothing. A supplied opening book is still compared as today and marked `VERIFIED`. The first session needs an opening statement.

Carrying is not built. The reports of methods 1 and 2 would call a carried book `VERIFIED`, so it needs a new method. Until then every session needs an opening book from its source.

## Mapping

A mapping is data, not code. A version never changes once registered. **Built**, see [the decision](../adr/0023-mappings.md) and [how to use it](../06-running.md#files-in-another-layout).

```json
{
  "mapping_id": "example-activity",
  "version": "3",
  "source": "Example broker",
  "role": "ACTIVITY",
  "format": {"delimiter": ",", "encoding": "UTF-8", "header_row": 1, "decimal": ".", "grouping": ",",
    "footer": {"column": "Trade ID", "values": ["Total"]}},
  "detect": ["Trade ID", "Side", "Quantity"],
  "columns": {
    "event_id": {"from": "Trade ID"},
    "occurred_at": {"from": "Executed", "pattern": "dd/MM/yyyy HH:mm:ss", "zone": "Europe/London"},
    "sequence": {"row_order": "AS_LISTED"}
  },
  "rows": [
    {"when": {"column": "Side", "values": ["Buy", "Sell"]}, "columns": {
      "type": {"constant": "TRADE"},
      "instrument_id": {"from": "ISIN"},
      "units": {"from": "Quantity", "sign_from": "Side", "positive": ["Buy"], "negative": ["Sell"]},
      "price": {"from": "Price"},
      "fee": {"from": "Commission"},
      "amount": {"constant": ""}}}
  ]
}
```

The names above are invented to show the shape. No broker's columns are assumed anywhere in this specification. Two complete layouts, also invented, are in `example/layouts`.

| Operation | How |
|---|---|
| Rename | `from` |
| Constant | `constant`, for text and numbers. Never for a date, which has to come from the export |
| Date and time | `pattern`, with a `zone` or with the offset in the export. `from` may name several columns, such as a date and a time |
| Number | Decimal sign and grouping of the whole file |
| Sign | `sign_from` another column, or `sign: NEGATIVE` for an amount that is always a cost |
| Lookup | `values`, which has to cover every value that occurs |
| Instrument | `identifier` with `ISIN`, `TICKER`, `FIGI` or `SOURCE_CODE`. A ticker also needs `venue`, a constant or a column. See the [instrument master](07-instruments.md) |
| One row to several events | Several entries in `rows` with the same `when`. `unless_zero` makes one only if there is an amount, and `suffix` keeps the event IDs apart |
| Missing event ID | `derived`, from the content of the row and how often it occurred before. The ID says that it is derived |
| Missing sequence | `row_order`, if the people who agree to the mapping know that the export is in the order of events |

There are no expressions and no regular expressions from users. The unit scale from the instrument master comes with the [instrument master](07-instruments.md).

| Rule | Behaviour |
|---|---|
| Local time in a clock-change gap or overlap | Refused at that row. A source with UTC offsets avoids it |
| Unknown event type | Row rejected and named. The set cannot be checked or confirmed |
| Unknown instrument | If the mapping looks it up: row rejected, and the name waits for a person. Otherwise refused by the validator, with the row of the export |
| Column that no mapping uses | Listed in the preview, so a fee column is not overlooked. Also if it only serves to recognise the export |
| Rounding | Never silent. More than 12 decimals is refused |
| Duplicate file | Same digest: the earlier receipt is shown |
| Duplicate event in one file | Refused. Keeping one of two equal events from overlapping exports is **not built**, because a session takes one file per role |
| Currency amounts | Never converted by a mapping. Conversion is a calculation |
| Second currency | A mapping of activity has all three of `currency`, `other_currency` and `other_amount`, or none. Older mappings have none and stay valid |
| Export without a date for its balances | Cannot be mapped. The date would be a claim by whoever uploads it |
| Same export for ledger and control | Refused |

A mapping becomes usable for a source only after an authorised, redacted sample has been examined and its fields, time zone, basis, signs and fee treatment are written down. Two people take part: one edits, another activates and says where those notes are. No mapping for a real source exists.

**Lineage.** Every canonical row keeps its raw file, row and mapping version, so a figure can be followed from report to canonical row to the line of the original export.

## Generated manifest

Manifest version 2 separates who knows what. **Built**, without control totals. The FX policy is there for method 3, but a session collected in the browser does not name one yet. Only Atlas writes it. Version 1 stays accepted from outside.

| Observed by Atlas | Declared by the source | Decided in Atlas |
|---|---|---|
| Original name, digest, rows read, receipt time, mapping used | Export time and ID, row count, control totals, coverage | Book, sessions, cutoff, policy, calendar, FX policy, mapping version, chosen source per role |

An absent declaration is stored as absent. Atlas never copies its own row count into the declared field, because the comparison would then always pass. Coverage that no source states is confirmed by the operations user by name. Without an export time, the time of receipt is the latest the export can have been, and the reviewer sees that it is missing.

## Market data store

Prices and rates are append-only observations with an effective session and four times: observed, available, recorded and, if later corrected, the observation that replaces it. The ECB states no time of availability, so its rates have none, and the recorded time is the earliest that can be proven. A set selects the latest observation **available by its cutoff** from the source the policy names, and pins its ID.

A price downloaded today for last year was not known to Atlas last year. It carries today's recorded time, so a run with an old cutoff shows a long delay (rule T10).

## Adapters

The first one is **built**: `RateSource` with the class `EcbSource`. What to ask for and when is decided outside it, and it needs no credentials. An interface for all kinds of sources waits for the second adapter.

An adapter only downloads bytes. A provider's answer is stored before anyone interprets it. Files of an organisation are read with a mapping. The answer of the ECB is the same for everybody, so a class reads it. Addresses are fixed per adapter and cannot be configured, which prevents requests to internal systems.

| Candidate | Provides | Findings | Decision |
|---|---|---|---|
| ECB | EUR reference rates | Public API without a key, free reuse with attribution, no rates on TARGET closing days | **First adapter. Built**, see [decision 0024](../adr/0024-ecb-rates.md) |
| Interactive Brokers Flex | Activity, positions, cash, actions in a user-defined template | Two-step download with token and query ID. The user's template decides the columns | File first, API later |
| Trading 212 | Orders, dividends, interest, transactions as CSV | Beta API, Invest and Stocks ISA accounts only, CSV columns not documented | Example of a file source. Needs a real file |
| EODHD | Raw and adjusted closes, many exchanges | Personal plans from £19.99 a month. Business use needs a commercial licence, with $499 a month seen for internal use | Strong candidate. Confirm pence quoting and terms in writing |
| Tiingo | Closes, US focus | $50 a month for internal business use, no display to others | Candidate for US-only books |
| Custodian statement | Control positions and cash | Formats differ per bank | Mapping per file, no generic promise |

Sources and dates are in [the research notes](17-research.md). No price provider is chosen until its coverage is tested on the pilot's instruments and its licence is agreed. Until then prices arrive as files, which need no vendor.

One broker's export used for both the ledger and its control is `SAME_PARTY` evidence at best, and the same raw file sent for both is refused.
