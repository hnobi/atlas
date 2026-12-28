## 12. Implementation backlog

Build vertical slices. Each ticket ends with a runnable demonstration, an automated regression and an updated progress entry. Keep unfinished adapters disabled.

| Ticket | Work | Demonstration |
|---|---|---|
| A1 | Java 21 domain, Maven Wrapper and journal replay | Multiple holdings, fractional buys, sales, flows, income, fees and invalid events |
| A2 | Valuation, FX and daily explanation | Historical fixture and independent simple arithmetic examples agree |
| A3 | Reconciliation, concentration, scenario and JSON CLI | Demonstrate a clean case, a breach, a blocked case and invalid input |
| B1 | Source contracts, CSV previews, strict validation, calendar and source provenance | Reject mixed basis and an unsupported action with exact row references |
| B2 | One source mapping and external valuation comparison | Replay five authorised sessions and identify differences with an independent statement |
| C1 | Migrations, versioned manifests and calculation worker | Re-run after correction and prove the old result unchanged |
| C2 | HTTP contract, job recovery, access control and request receipts | Race two submissions, terminate a worker and replay without duplicate results |
| D1 | React routing, book selection, import and review queue | Complete an import and see blocked books first |
| D2 | Bridge, holdings, source drill-down, breaks and stress controls | Trace a cash discrepancy, test a shock and compare runs |
| D3 | Approval and publication | Two sessions approve a breach with comments and reject stale revisions |
| E1 | Scheduled jobs, alerting, backup and recovery | Simulate late data, restore a database and replay a manifest |
| E2 | Shadow pilot | Record ten sessions, operator feedback and decision to proceed or change scope |

Start UI design against recorded contracts during A. Connect the product UI after C. An unavailable client sample leaves B2 and the real-data gate open. Continue independent engineering work using declared test fixtures without reporting a successful pilot.

### Architecture decisions

| Decision | Why | Evidence that warrants reconsideration |
|---|---|---|
| Modular Java application and PostgreSQL | One transaction boundary for approvals and records | Profiling isolates a component with distinct resource requirements |
| Dated snapshots and append-only revisions | Make historical decisions reproducible | Add checkpoints when replay exceeds measured operating budget |
| Direct job claims | Bounded daily workload and recoverable leases | Independent consumers require a durable event stream with their own replay positions |
| Local Compose and one managed runtime | Simple reproducible setup | Multiple independently scaled workloads and measured scheduling or recovery needs |
| Manual authorised files before a feed | Establish source semantics and validation | Confirmed usage rights, reliable coverage, operator demand and cost budget |

Kafka and Kubernetes are optional decisions. Neither is required for acceptance. Document the workload, alternatives and measured improvement before introducing infrastructure.

## 13. Testing and operations

**Local target.** Supply one command to start PostgreSQL, an OIDC development tenant, application and frontend using Compose. The development profile binds to loopback and loads only explicitly selected sample data. The hosted profile must reject development credentials and sample-source fallbacks. Keep secrets in a managed secret store. Install migrations through a versioned release job.

**Continuous integration.** Run unit and property tests, independent reference checks, Flyway upgrade tests, PostgreSQL integration tests with Testcontainers, HTTP contract checks, TypeScript checks, component tests and browser journeys. Build an immutable release image. Require compatible schema changes across a rollout. Exercise rollback with a database copy and verify old manifests still resolve.

**Invariants.** Adding an entirely cash-funded external flow cannot change local investment profit. Splitting a same-price trade into fills with the same total fee preserves final holdings and valuation. A zero shock leaves the baseline unchanged. Identical manifests yield identical financial output. The portfolio sum equals the holding contributions plus the cash and FX terms. Different users must not be able to bypass the second-person control through a direct HTTP call.

**Monitoring.** Emit job latency, queue age, missing files, rejected rows, unresolved breaks, unexplained residual, lease recoveries and failed publications. Log opaque trace and run IDs. Never use raw holdings, tokens or personal data as labels. Agree the processing deadline, recovery objectives, escalation owner and retention schedule with the pilot team. Capture a baseline before setting latency objectives.

| Incident | Immediate action | Recovery proof |
|---|---|---|
| Vendor file absent | Keep session incomplete, notify operations | Re-ingest authorised file, verify both dates and rerun |
| Wrong close or FX fix | Quarantine batch, flag affected dates and suspend draft approvals | Correct version, recompute dependants and compare old and new runs |
| Worker exits mid-run | Check lease expiry, token and retry count | Exactly one complete result and no partial visibility |
| Publication interrupted | Check artifact digest and database receipt | Retry same key and obtain the same publication |
| Unauthorised exposure suspected | Revoke affected access and follow incident procedure | Verify grant changes, audit access and test isolation |
| Storage loss | Stop writes and restore database plus protected source objects in isolation | Validate checksums and replay a known manifest before resuming |

### Product extensions

**Intraday.** After daily reconciliation works, start with the approved close and replay a timestamped feed. Mark each result provisional with an as-of time, price ages and sequence gaps. Recover from gaps with a snapshot before continuing. Reconcile the final intraday view against the daily close. Pilot a read-only feed before offering live updates. No feasibility claim is made for a particular vendor.

**Risk research.** Add flow-adjusted historical performance before volatility or drawdown. Pin the benchmark, calendar and missing-data rules. Historical VaR and expected shortfall require a declared horizon, confidence, window, loss sign, quantile definition and backtest. Compare results with an independent implementation. A deterministic shock is not a probability estimate.

**Pre-trade analysis.** If requested by a pilot, simulate proposed fills on a copy of the selected book. Show changes in cash, exposure, breaches and scenario loss. No trade submission. Defer multi-asset valuation until there is an explicit instrument model and test suite for each class.
