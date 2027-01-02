# Database and migrations

PostgreSQL 17 and Flyway stay. The present design is sound: composite keys that include the organisation, append-only triggers, unconstrained `numeric`, and one place for each state.

## New tables

```mermaid
erDiagram
    ORGANISATION ||--o{ BOOK : has
    ORGANISATION ||--o{ SOURCE : registers
    SOURCE ||--o{ SOURCE_VERSION : "declared as"
    SOURCE ||--o{ MAPPING_VERSION : "read with"
    SOURCE ||--o{ RAW_FILE : delivered
    RAW_FILE ||--o{ RAW_FILE_USE : "mapped into"
    BOOK ||--o{ WORKSPACE : drafts
    WORKSPACE ||--o{ RAW_FILE_USE : collects
    WORKSPACE |o--o| MANIFEST : "confirmed as"
    MANIFEST ||--o{ RUN : calculated
    RUN ||--|| RUN_RESULT : has
    RUN_RESULT ||--o{ CASH_RESULT : "per currency"
    RUN_RESULT ||--o{ HOLDING_RESULT : "per instrument"
    RUN_RESULT ||--o| RUN_MEASURE : "unrounded totals"
    SOURCE ||--o{ OBSERVATION : supplies
```

| Table | Purpose | Changes |
|---|---|---|
| `run.method` | Method of the run. Existing rows are 1. **Built** (V10) | Column |
| `book_method` | From which session on a book uses a newer method. **Built** (V11) | Append-only |
| `run_measure` | Unrounded opening, closing, flow, P&L and drivers in base currency, for every new run. **Built** (V18) | Append-only |
| `cash_result`, `fx_result` | Closing cash and quoted rates per currency, for methods from 3 on. **Built** (V18) | Append-only |
| `source`, `source_version`, `source_confirmation` | Registered sources, their declarations and who confirmed them. **Built** (V12) | Append-only |
| `run_independence` | What each check of a run rested on. **Built** (V12) | Append-only |
| `raw_file` | Digest, original name, size, receipt. Bytes are in `source_file`. **Built** (V13) | Append-only |
| `mapping_version`, `mapping_activation` | Mapping JSON with its author, and who activated it on what evidence. **Built** (V15) | Append-only |
| `workspace`, `raw_file_use` | Drafts, with what the source states about each file. **Built** (V13, V14) | Mutable until confirmed. Nothing is deleted, a file is marked as taken out |
| `lineage` | For each export its mapping, its canonical file and the original row of each canonical row. A file can have several readings, and the latest counts. **Built** (V15, V17) | Append-only |
| `rate_collection` | From which day an organisation collects rates. The latest row applies. **Built** (V16) | Append-only |
| `job.kind` | `CALCULATION` or `RATES`. A download has days instead of a run. **Built** (V16) | Column |
| `fx_download` | Each answer with its address and times. Bytes are in `source_file`. **Built** (V16) | Append-only |
| `fx_observation` | Every version of every rate, and the row of the answer it came from. **Built** (V16) | Append-only |
| `price_observation` | Prices with all times | Append-only |
| `instrument`, `instrument_version`, `listing`, `identifier`, `instrument_confirmation` | Instruments with dated names, and who confirmed them. **Built** (V17) | Append-only |
| `lineage_instrument`, `lineage_unresolved` | Which versions a reading of an export used, and which names it did not find. **Built** (V17) | Append-only |
| `classification`, `corporate_action` | Reference data | Append-only versions |
| `fx_policy`, `benchmark` | In `book_reference` as further kinds. FX policy **built** (V18) | Append-only |
| `person` | Subject, display name, last seen | Mutable |
| `admin_event` | Every change of grants, sources and settings | Append-only |

Money columns in new tables carry a currency column. `closing_cash_usd`, `closing_price_usd` and the two euro rates stay for method 1. Method 3 leaves them null, names the base currency in `run_result.base_currency` and writes the new tables. A check constraint allows one or the other. Since V19 `holding_result` has `closing_price` with its `currency` for method 3, and `closing_price_usd` only for methods 1 and 2. Since V20 `run_measure` also takes `CONVERSION`, and `cash_result` has one row for each balance.

`run_result` keeps only rounded report text plus closing inputs, so a performance series cannot be built from it exactly. `run_measure` fills that gap. Runs from before V18 have no rows. They can be filled by recalculation, which is **not built**, which first proves that the stored report is reproduced.

## Indexes to prove

| Query | Index |
|---|---|
| Latest price by cutoff | `(listing_id, session, available_at desc)` |
| Runs affected by an observation | `(observation_id)` on the set's pins |
| Series of a book | `(book_id, closing_session)` on current runs |

Each is accepted with a query plan on generated data and not before.

## Migration rules

1. Migrations only go forward and are never edited after release.
2. Expand, then contract. A release works with the schema before and after its own migration, so the previous container can still run.
3. Stored inputs, results and reports are never rewritten.
4. Each migration is tested on a database created by the previous release that holds runs. `atlas verify` must be SOUND afterwards.
5. A backfill is a command that can be stopped and repeated, not SQL inside a migration.
6. A failed migration is repaired by a new one, or by restoring the backup taken just before it.

## Roles

| Role | May |
|---|---|
| The owner of the database | Own the schema and migrate. Used only by the release job. Any name |
| `atlas_app` | Select and insert everywhere. Update only single columns of `job`, `book`, `book_grant`, `incident` and `schedule_check`, later also of `workspace` and `person`. No delete, truncate or DDL |
| `atlas_reader` | Select for support, granted for a limited time |

The triggers refuse changes to history, but the owner can remove them. A hosted server therefore refuses to start with the owner's account. **Built**, see [the decision](../adr/0017-rights-after-every-migration.md).

## Size

Original files are stored once per digest, inside the database, and count towards backup time. Measure growth in the pilot. Move bytes to object storage only if restore time misses its objective. The digest check stays the same.

Retention has to be agreed with the owner of the data before any real record is loaded. Append-only tables cannot delete, so an agreed removal needs its own audited procedure.
