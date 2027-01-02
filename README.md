# Atlas

[![Checks](https://github.com/hnobi/atlas/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/hnobi/atlas/actions/workflows/checks.yml)

**End-of-day portfolio valuation, P&L explanation and reconciliation, where every figure can be traced to its source row and replayed.**

Atlas rebuilds a portfolio's closing book from its opening positions and the day's activity, then compares it with an independently supplied statement. It explains what moved the value, checks concentration and stress, and lets a report out only after a second person approves that exact calculation.

Java 21 · Spring Boot · PostgreSQL 17 · React 19 and TypeScript · Docker

> **Status:** a complete working build, tested on fabricated data. It has not been used with real client records, piloted or independently reviewed. See [Limitations](#limitations).

![A cash difference is traced to its rows, the source is corrected and the two revisions are compared](docs/images/demo.gif)

## The problem

A portfolio can rise in value and still lose money. In the included example the book goes from £27,691.24 to £28,485.16, but £805.84 of that is a deposit. The investment result is a **loss of £11.91**.

Atlas is built around that kind of question:

- **Can the figures be trusted?** Any difference in units or cash from the independent statement blocks review and publication.
- **What moved the value?** P&L is split into market, execution, income, fees and currency. A difference of more than £0.01 that nothing explains blocks the report.
- **Is the risk acceptable?** This is kept separate from trust. Correct figures can still break a limit, and a breach stays visible after approval.
- **Can it be proved later?** Inputs and results are never changed. A correction makes a new revision, and any old run can be recalculated from its stored files.

## Try it

You need only Docker. This builds everything and loads one sample book:

```sh
docker compose -f infra/compose.yaml --profile sample up --build
```

Open <http://localhost:8080> and sign in with one of these names. The development sign-in asks for no password, and only your machine can reach it.

| Name | Role | Can |
|---|---|---|
| `olga` | Operations | Import files |
| `ana` | Analyst | Calculate, investigate and submit |
| `rita` | Reviewer | Approve or reject, and publish |
| `mo` | Portfolio manager | Read published reports only |

To follow a missing dollar, import every file in `example/batches-cash-break` as `olga`, then calculate and open it as `ana`. The [full walkthrough](docs/06-running.md#investigating-a-run) continues to correction, approval and publication.

```sh
docker compose -f infra/compose.yaml --profile sample down -v   # stops it and deletes the sample data
```

## What it looks like

**What moved the value, down to the source rows.**

![Value and P&L of a run, with a driver opened down to its source rows](docs/images/value-and-pnl.png)

**A one-dollar difference, traced to the entries behind it.** Nothing can be edited here: a correction is a new set of files.

![Cash exception showing each entry, its running balance and its source row](docs/images/cash-break.png)

**An approval refused because the book changed while the reviewer was reading.**

![Review page explaining that the decision was not recorded because the run was replaced](docs/images/stale-approval.png)

## How it works

```mermaid
flowchart LR
    F[CSV files and manifest] --> V[Validate<br/>checksums, times, completeness]
    V -->|refused, with row and line| F
    V --> S[(PostgreSQL<br/>immutable inputs and results)]
    S --> W[Worker<br/>leased jobs]
    W --> C[Calculate and reconcile]
    C --> S
    S --> A[HTTP API]
    A --> U[React workspace]
    A --> P[Published report]
```

It is one deployable application with one database. The calculation is plain Java with no framework or database code:

| Package | Holds |
|---|---|
| `domain` | Ledger, valuation, attribution, concentration, stress and reconciliation |
| `ingestion` | File contracts, strict parsing and validation |
| `report` | Reports, and the trace from a figure to its rows |
| `application` | Runs, reviews, publication and schedules |
| `adapters` | PostgreSQL, HTTP, sign-in and alerts |
| `cli` | The command line |

### Decisions worth discussing

| Decision | Why |
|---|---|
| `BigDecimal` throughout, rounded only for display | Rounded parts can miss the total by a penny. That penny is shown as its own line |
| Data status and risk status are separate | "Wrong" and "risky" need different people and different actions |
| Rules are registered apart from the data | Whoever supplies the files must not choose the limit they are checked against |
| Corrections append a revision | A published report must stay reproducible after the facts change |
| Leased jobs with fencing tokens in PostgreSQL | A killed worker leaves nothing half-written, and no message broker is needed for a daily workload |
| No Kafka or Kubernetes | Nothing measured so far needs them |

The [decision records](docs/adr/README.md) give the reasons, the costs and the alternatives. [More on the design](docs/04-engineering.md), including the data model, concurrency and access rules.

## The calculation

`V` is book value in USD, `x` is GBP per USD, `F` is net external flows, `q` is opening units, `d` is traded units, `P` is the close and `T` is the trade price. 0 is the opening session and 1 the closing one.

| Figure | Formula | Example |
|---|---|---|
| Economic P&L | V₁x₁ − V₀x₀ − F·x₁ | −£11.91 |
| Market | Σ q(P₁ − P₀) · x₁ | −£39.49 |
| Execution | Σ d(P₁ − T) · x₁ | +£10.96 |
| Income | Net income · x₁ | £0.00 |
| Fees | −Fees · x₁ | −£0.81 |
| Currency | V₀(x₁ − x₀) | +£17.42 |

The [calculation contract](docs/01-product.md#4-worked-close-with-historical-observations) works this example through by hand. Its prices and exchange rates are [published historical values](Sources.md). The positions, trades and limits are invented.

[`model-validation/close.py`](model-validation/close.py) is a second implementation in Python. Java and Python agree on 300 generated books, 259 generated CSV sets and 40 chains of five linked sessions, including the ones that must be refused.

## Testing

| Suite | Tests | Covers |
|---|---|---|
| Java unit | 1804 | Calculation, file validation and the command line |
| PostgreSQL and HTTP | 270 | Real database and server, with the restricted account: races, killed workers, access, replay, backup and restore, sign-in behind an HTTPS proxy |
| React components | 79 | Page behaviour and failures |
| Browser journeys | 16 | The packaged application in Chrome, with accessibility checks |
| Python reference | 29 | The second implementation |
| Release image | 6 | Which known vulnerabilities stop a build. GitHub also builds, starts and scans the image, and refuses breaking API changes |
| Google Cloud files | 7 | What would be created, without an account or cost |
| Releases | 11 | Good and broken releases on a pretended Google Cloud. No visitor may see a broken one |

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)      # macOS; elsewhere point it at a JDK 21
(cd frontend && npm ci && npm test && npm run build)
(cd backend && ./mvnw clean verify)                   # needs Docker
python3 model-validation/tests/crosscheck_java.py     # Java against Python
python3 model-validation/tests/crosscheck_java.py 300 2   # the same for calculation method 2
(cd frontend && npm run e2e)                          # needs Docker and Chrome
```

To replay two linked sessions from files, without a server. Put `--method 2` after `replay` for [calculation method 2](docs/06-running.md#calculation-methods):

```sh
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar replay example/batches/manifest.json example/batches-next-day/manifest.json
```

### When things go wrong

These are tested, not only described:

| Failure | What happens |
|---|---|
| Worker killed in the middle of a calculation | The lease expires and the job is finished exactly once |
| Two people submit at the same time | One run is accepted, and the other person is told |
| A file is late, broken or too large | An incident opens, and later sessions wait |
| A session is corrected after publication | The old report is kept unchanged and marked superseded |
| The database is lost | A backup is restored, and every run is recalculated and compared |

## Performance

One generated book with 10,000 holdings and 60,007 input rows, on an Apple M2 Pro with a 1 GB Java heap. These are median times from one computer, so treat them as a guide.

| Step | Time |
|---|---|
| Import and validate | 0.31 s |
| Calculate and store | 0.58 s |
| Open the P&L bridge | 0.34 s |
| Open the bridge, four people at once | 0.48 s |

The first measurement took 8.4 s for the bridge. The cause was a repeated search for each holding's source rows, and an index fixed it. The [benchmark](docs/06-running.md#benchmark) checks every closing value against a separate calculation while it measures.

## Limitations

- All evidence comes from fabricated files. Files in other layouts can be read with a [mapping](docs/06-running.md#files-in-another-layout), but no mapping for a real source exists.
- Different names of one share lead to [one instrument](docs/06-running.md#instruments), but two people have to enter it. No provider of reference data is connected.
- Reference rates of the European Central Bank can be [downloaded](docs/06-running.md#exchange-rates) and compared. Reports do not use them yet.
- It covers one long-only US equity portfolio, reported in sterling, at end of day.
- An old price relabelled with today's date passes unless an independent valuation is supplied.
- Stress is one deterministic shock, not a probability estimate.
- It runs on one machine for development. Hosting would need HTTPS, a real identity provider and a restricted database role.

## Documentation

| Document | Contents |
|---|---|
| [Product and calculation](docs/01-product.md) | Scope, workflow and the calculation contract |
| [Data contracts](docs/02-data.md) | Input files, sources and independent checks |
| [Workspace](docs/03-workspace.md) | Screens and interaction rules |
| [Engineering](docs/04-engineering.md) | Data model, concurrency, access and API examples |
| [Delivery and operations](docs/05-delivery.md) | Architecture decisions, testing and incidents |
| [Decision records](docs/adr/README.md) | Seven choices, with what each one costs |
| [Running and operating](docs/06-running.md) | Every command, with walkthroughs |
| [Hosting a test](docs/07-hosting.md) | A small environment on Google Cloud, described and not yet created |
| [OpenAPI description](frontend/api/openapi.json) | The HTTP API. A test fails if the server differs from it |
| [Sources](Sources.md) | Where the prices, rates and ideas come from |

## Licence

[MIT](LICENSE)
