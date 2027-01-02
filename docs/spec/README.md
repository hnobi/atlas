# Atlas specification: next phase

Atlas calculates a portfolio's value, explains what moved it and verifies it against independent records. This folder specifies how it grows from one USD equity book reported in sterling to real source files, several currencies, performance and risk analytics, and a hosted service.

**Status: proposed.** Nothing here is built unless it says so. Built so far: calculation methods.

## Which document is right

| Question | Authority |
|---|---|
| How does Atlas behave today? | [`docs/01-product.md`](../01-product.md) to [`06-running.md`](../06-running.md). The calculation contract in section 4 decides every figure of method 1 |
| How should it behave next? | This folder |
| Why was something chosen? | [Decision records](../adr/README.md) |

When a ticket is finished, its behaviour moves into documents 01 to 06 in the same change. This folder then links there instead of repeating it.

## Contents

| Document | Covers |
|---|---|
| [Requirements](01-requirements.md) | Users, scope, outcomes, boundaries |
| [Business rules](02-business-rules.md) | Time, FX fixings, independence, events, statuses, corrections |
| [Calculation methodology](03-methodology.md) | Every formula, with worked numbers and limits |
| [Architecture](04-architecture.md) | Context, components, sequences |
| [Data integration](05-data-integration.md) | Sources, adapters, mapping, manifests |
| [Currencies](06-currencies.md) | Currency roles, GBX, several cash balances |
| [Instrument master](07-instruments.md) | Identifiers, listings, corporate actions |
| [Database](08-database.md) | Tables, migrations, roles |
| [API](09-api.md) | Conventions, endpoints, documentation |
| [Frontend](10-frontend.md) | Navigation, screens, grids, charts |
| [Security](11-security.md) | Sign-in, roles, isolation, retention |
| [Deployment](12-deployment.md) | Google Cloud, environments, pipeline, cost |
| [Operations](13-operations.md) | Signals, alerts, incidents, recovery |
| [Testing](14-testing.md) | Suites and independent validation |
| [Performance](15-performance.md) | What is measured, and how |
| [Definition of done](16-definition-of-done.md) | For a ticket, a stage and a release |
| [Research](17-research.md) | What comparable platforms and providers publish, with dates |
| [FX policy](18-fx-policy.md) | Which exchange rate counts under method 3, with worked examples. Draft of method 3 |

## Words used throughout

| Word | Meaning |
|---|---|
| Book | One portfolio of one organisation |
| Session | A trading date of the book's calendar, ending at the exchange's close |
| Set | Every input of one run, listed in a manifest |
| Run | One calculation of one set. It never changes |
| Control | A record from outside the ledger, compared with it and never fed into it |
| Method | A numbered version of the rules, the calculation and the report layout |
| Cutoff | The moment after which a run may not know anything |
