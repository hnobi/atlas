# System architecture

One deployable Java application with one PostgreSQL database stays right for this workload: a few runs per book per day, with approvals that need one transaction. The extensions below are new packages behind existing boundaries.

## Context

```mermaid
flowchart LR
    B[Broker and custodian files] --> A((Atlas))
    M[Price and FX providers] --> A
    I[Identity provider] --- A
    A --> R[Published reports]
    A --> N[Alert receiver]
    O[Operations] --> A
    AN[Analyst] --> A
    RV[Reviewer] --> A
    PM[Portfolio manager] --> A
    AD[Administrator] --> A
```

## Components

```mermaid
flowchart TB
    subgraph web[Browser app]
      UI[React workspace]
    end
    subgraph app[Atlas]
      HTTP[adapters.http]
      APP[application<br/>runs, reviews, schedules]
      INT[integration<br/>intake, mapping, assembly]
      SRC[adapters.sources<br/>ECB, price provider, broker]
      ING[ingestion<br/>canonical validation]
      DOM[domain<br/>calculation]
      ANA[analytics<br/>performance, risk]
      REP[report]
      DB[adapters<br/>PostgreSQL]
    end
    UI --> HTTP --> APP
    APP --> INT --> ING
    SRC --> INT
    APP --> ING --> DOM
    APP --> ANA
    APP --> REP
    APP --> DB
    DB --> P[(PostgreSQL)]
```

| Package | State | Rule |
|---|---|---|
| `domain`, `ingestion`, `report`, `application`, `adapters`, `cli` | Built | Keep |
| `integration` | New | Turns raw files into a canonical set. Knows nothing about calculation |
| `adapters.sources` | New | One class per provider, behind one interface |
| `analytics` | New | Pure functions over stored sessions and price history. No framework, clock or database |

**The canonical set stays the only thing the calculator reads.** Adapters and mappings produce canonical files and a manifest, which pass the same validator as today. A new source therefore cannot weaken a check, and existing manifest imports keep working. See [ADR 0009](../adr/0009-canonical-set.md).

## Methods

**Built.** A run records the method that judged and calculated it. Recalculating uses that method, not the newest one. Without this, a stricter rule would make an accepted old run invalid, and a new report field would make every old run "not reproducible", which stops its explanation and publication. See [ADR 0008](../adr/0008-methods.md).

## From raw file to published report

```mermaid
sequenceDiagram
    actor O as Operations
    participant A as Atlas
    participant D as PostgreSQL
    actor N as Analyst
    actor R as Reviewer
    O->>A: Upload a broker export
    A->>D: Store original bytes and receipt time
    A->>A: Detect format, apply mapping version
    A-->>O: Preview, rejected rows, missing inputs
    A->>D: Prices and rates known by the cutoff
    O->>A: Confirm the session
    A->>A: Write canonical files and manifest, validate
    A->>D: Store set, mapping lineage and import
    N->>A: Calculate
    A->>D: Run and job in one transaction
    A->>A: Worker calculates with the run's method
    N->>A: Submit
    R->>A: Approve this exact version
    R->>A: Publish
```

## Correction and replay

```mermaid
flowchart TD
    C[Corrected file, price or rate] --> S[New observation, old one kept]
    S --> F{Which current runs used it?}
    F --> H[Mark them: correction waiting]
    H --> M[New set, new cutoff]
    M --> R2[Revision n+1 supersedes n]
    R2 --> L[Later sessions held]
    L --> Q[Recalculated oldest first]
    R2 --> P[Published report of n kept, marked superseded]
    V[atlas verify] --> X[Each run recalculated with its own method]
```

## Background work

The worker and schedule stay in the server process, with leases in PostgreSQL. Several processes are already safe: `FOR UPDATE SKIP LOCKED`, fencing tokens and per-book locks prevent double results. Provider downloads become jobs in the same table with a `kind`, so retries, leases and alerts are shared.

| Provider failure | Behaviour |
|---|---|
| Timeout, 5xx, 429 | Retry with growing waits, honouring `Retry-After`, until the book's deadline |
| 4xx | No retry. Incident |
| Five failures in a row | Pause for 15 minutes, visible on the source page. No library needed |
| Still missing at the deadline | `MISSING_INPUT` incident. Nothing is substituted |

## What would change this design

| Change | Evidence needed |
|---|---|
| Worker in its own process | Calculations measurably slow down pages, or the web tier must scale to zero |
| Object storage for originals | Database size or restore time exceeds the agreed objective |
| Columnar store | A measured analytic query that PostgreSQL cannot serve after indexing |
| Broker or stream | Several independent consumers with their own replay positions |
| Redis | None foreseen. Sessions can live in PostgreSQL |
