# Atlas · Portfolio risk, valuation and reconciliation

**Product and engineering specification · 26 December 2026 · Proposed release 1**

Atlas helps investment teams calculate a portfolio’s value, explain its profit and loss and verify the results against independent records. A reviewer can trace each figure to a source, investigate differences and decide whether the report can be published.

- [1. Scope and acceptance criteria](#1-scope-and-acceptance-criteria)
- [2. Operating workflow](#2-operating-workflow)
- [3. Input data and validation](#3-input-data-and-validation)
- [4. Worked close with historical observations](#4-worked-close-with-historical-observations)
- [5. Analyst experience](#5-analyst-experience)
- [6. Implementation design](#6-implementation-design)
- [7. Build order and release criteria](#7-build-order-and-release-criteria)
- [8. Input contracts and independent verification](#8-input-contracts-and-independent-verification)
- [9. Frontend specification](#9-frontend-specification)
- [10. Service and storage design](#10-service-and-storage-design)
- [11. HTTP examples](#11-http-examples)
- [12. Implementation backlog](#12-implementation-backlog)
- [13. Testing and operations](#13-testing-and-operations)

## 1. Scope and acceptance criteria

**Calculate.** Reconstruct positions and value the portfolio in GBP as of a chosen session close. Support on-demand analysis and replay of historical sessions.

**Explain.** Attribute the change in value to investment results and net contributions. Trace each figure to a specific record and price observation.

**Verify.** Compare balances and valuations with independently supplied figures. Preserve the difference between a trustworthy result showing excessive risk and a result that cannot be trusted.

The product includes a React and TypeScript analyst workspace and a Java service. The same stored calculation powers the workspace, API and exported report. The first release supports end-of-day, historical replay and start-of-day review. The user selects a valuation date on the relevant exchange calendar. A Monday review might use Friday’s close. Holidays, late inputs and early closes must be visible. A previous complete result must retain its actual date.

The first release covers one long-only US equity portfolio reported in sterling. Each run covers two consecutive valuation dates. Operations supplies the records and corrects discrepancies. The analyst investigates exceptions and submits a report for independent review.

| Required outcome | Acceptance criterion |
|---|---|
| Verify the closing book | Reconstruct cash and holdings from opening balances and activity. Any mismatch with the independent closing statement blocks publication. |
| Explain the daily result | Separate external flows from P&L. Block publication if the unexplained difference exceeds £0.01. |
| Assess exposure | Show single-name limit breaches and the impact of a combined equity and currency shock. |
| Control publication | A second person approves the exact run and acknowledges outstanding breaches before publication. |
| Reproduce a report | Retain the original inputs, calculation rules and approval history when later corrections create a new run. |

## 2. Operating workflow

1. The analyst selects a book and two consecutive valuation dates. The system records who supplied the opening book, activity, closing control statement, security master, quotes and FX fixes.
2. It checks completeness, duplicate fills, identifiers, units, valuation dates and cash basis. A missing close creates a visible exception. No sample values are substituted.
3. It rolls the opening book forward and compares every instrument and the cash balance with an independently supplied statement. Unmatched instruments remain visible on both sides.
4. It explains changes in GBP value through price movement, execution relative to close, cash income, fees, FX and external flows. An unexplained difference above tolerance blocks review.
5. It flags single-name concentration and computes a joint stress. The user can drill from portfolio to instrument to source row.
6. An analyst submits a verified run. A different reviewer approves the exact run and acknowledges breaches with a comment. Publishing the report does not waive a breach. A later correction produces a superseding run, preserving the old one.

### Two different kinds of exception

| Event | Data state | Risk state | Permitted action |
|---|---|---|---|
| Missing price, duplicate fill or incompatible inputs | Invalid | Unavailable | Fix the source and rerun |
| Expected 110 shares, statement reports 109 | Blocked | Provisional | Investigate one-share difference, no publication |
| Exact reconciliation, weight 75.73% against 75% | Ready for review | Breach | Escalate and publish with explicit acknowledgement |
| Exact reconciliation and no excess | Ready for review | Clear | Normal review |

A clean internal accounting identity alone cannot detect a missing trade if the same incomplete ledger supplies both sides. Require independently originated closing data. A content hash can detect a repeated file but cannot prove its provenance.

## 3. Input data and validation

Target a team that already exports trade-date records and performs spreadsheet checks. Start with a portable file contract. The pilot must map an actual authorised export without hand-editing daily records. A vendor-specific mapping is only complete after inspection of a redacted header and representative rows. Never commit client files or paste private rows into AI tools.

| Source | Required content | Reject or flag |
|---|---|---|
| Opening book | Book, prior close date, instrument ID, units, USD cash | Inconsistent dates or duplicate keys |
| Activity | Unique execution ID, ordered timestamp, event type, instrument ID, signed units, raw price, fees or cash amount | Pending orders, duplicates, negative holdings or cash |
| Independent control | Closing units and cash on the same trade-date basis | Settled-only cash mixed with trade-date cash |
| Reference data | Stable ID, venue, symbol, quote unit, currency, effective dates | Ambiguous mapping or inconsistent price units |
| Price and FX files | Raw USD prices for both dates, ECB-style GBP and USD per EUR, source, observation time, availability time | Missing, stale, future or adjusted prices |
| Mandate | Version, allowable weight and shock sizes, effective date | Missing or invalid policy |

Accept fractional positions. One USD cash balance, USD-priced common stocks and explicitly booked net cash dividends. No short positions, derivatives, stock lending, complex actions, settlement accounting or arbitrary currency pairs. Require a corporate-action completeness check. Block splits, mergers, unmodelled entitlements and unsupported fees for the affected run. A cash-basis explanation can differ from accrual accounting. Never label the report official fund NAV.

## 4. Worked close with historical observations

For 2–3 January 2025, use observed AAPL closes of USD 243.85 and 243.36 and ECB reference rates of 1.0321 USD and 0.83118 GBP per EUR on 2 January, and 1.0299 USD and 0.82993 GBP per EUR on 3 January. The book and policy below are fictional. Treat all flows as translated at the ending reference rate. The FX effect falls on the opening net value. This convention assigns the price/FX interaction to the local drivers translated at ending FX.

| Item | Calculation |
|---|---|
| Opening | 100 shares and USD 10,000 cash = USD 34,385 |
| Activity | Deposit USD 1,000, buy 10 at USD 242 and pay USD 1 fee |
| Closing cash | 10,000 + 1,000 − 2,420 − 1 = USD 8,579 |
| Closing holdings | 110 × 243.36 = USD 26,769.60 |
| Closing book | USD 35,348.60 |
| Local P&L | 35,348.60 − 34,385 − 1,000 = −USD 36.40 |
| FX convention | GBP per USD = GBP per EUR divided by USD per EUR for each date |
| GBP P&L | Closing £28,485.16 less opening £27,691.24 and contribution £805.84, calculated before rounding = **−£11.91** |
| Concentration | 26,769.60 / 35,348.60 = 75.73%, above the illustrative 75% limit |
| Shock | Equity prices −20%, GBP value of USD −5%, cash exposed to FX only. Stressed book £22,962.24. Change **−£5,522.92** |

A rise in total value concealed a loss because capital came in. Rounded components can differ from the displayed result by a penny. Compute on unrounded inputs and disclose display rounding separately.

### Calculation contract

Let x0 and x1 denote GBP per USD, V0 and V1 the USD book values, F net external USD flows, q0 opening units, d signed trade units, P0 and P1 closes, and T execution price. Sum security and execution terms over their respective rows.

- Economic P&L = V1 × x1 − V0 × x0 − F × x1.
- Market effect = sum(q0 × (P1 − P0)) × x1.
- Execution effect = sum(d × (P1 − T)) × x1. This is a contribution relative to close, not a best-execution assessment.
- Income and fees = (net income − fees) × x1.
- FX effect = V0 × (x1 − x0), including opening USD cash.
- Residual = economic P&L less all four effects. Block if absolute residual exceeds £0.01. The reference script checks arithmetic to £0.000001. External reconciliation is a separate test.
- Concentration = closing holding value divided by positive closing book value. Compare unrounded weights. Exactly at the limit is clear.
- Stressed GBP = (cash + equity value × (1 + equity shock)) × x1 × (1 + USD shock). Report signed change against baseline. This deterministic shock carries no probability estimate.

## 5. Analyst experience

**Review queue.** Show date, book, missing inputs, unresolved breaks, breach counts, owner, last run time and approval state. Default to blocked books. Never let cached prior results masquerade as today’s numbers.

**Investigation.** Select a mismatch to compare opening quantity, signed fills, expected and observed closing quantity. Show filenames, row references, timestamps and journal IDs. Permit assignment and comments. Correct by submitting a new source version. No direct editing of calculated amounts.

**Risk pack.** Show date, currency, valuation policy, input times, NAV bridge, largest positive and negative contributors, limit excess in basis points, stressed exposure and reviewer history. Provide an immutable JSON report and printable HTML from the same stored result. Display provisional results prominently. Include unresolved risk breaches in exports.

## 6. Implementation design

Java 21 with Maven and JUnit, Spring Boot, PostgreSQL, Flyway and Testcontainers. React and TypeScript for the investigation screen. Use one deployable backend with plain Java calculation packages and one restartable job runner in the same codebase. Add infrastructure only after measurement.

```mermaid
flowchart TD
    A[Opening book and activity] --> B[Normalise and pin inputs]
    C[Marks and FX] --> B
    B --> D[Rebuild expected close]
    D --> E[Compare units and cash]
    F[Independent statement] --> E
    E --> G{Reconciled?}
    G -->|No| H[Investigate breaks]
    G -->|Yes| I[Explain P&L and assess risk]
    I --> J[Review and publish]
    H -->|New version| B
```

| Durable record | Required behaviour |
|---|---|
| Source batch and row | Content digest, source role, effective and received times, mapping version, row identity and protected payload reference |
| Run manifest | Book, two dates, ordered input versions, calendar, model and mandate versions. Unique key over canonical inputs within tenant |
| Calculation result | Immutable per-run holdings, cash reconciliation, P&L components, scenario results, breaches and residual |
| Exception | Type, observed and expected values, owner, status and append-only investigation history |
| Decision and publication | Actor, decision, run ID, timestamp, explanation and exported artifact digest. One publication per approved run |

### Reliability rules

- A retry for the same tenant, book and manifest returns the same run. Reusing a request key with different content returns 409. Never deduplicate isolated events across unrelated portfolios.
- Pin facts by both business date and recorded time. Keep a corrected mark as a new observation. Re-running the old manifest must reproduce the old numerical outputs.
- Claim jobs by expiring lease with a fencing token. Commit results only for the current token. Stage outputs privately and atomically expose a complete run. Kill the worker mid-calculation and verify recovery without duplicate publications.
- Check the book revision and transition state at approval in one transaction. Reject stale reviews. Keep prior published artifacts addressable under their original IDs with a supersession notice.
- Use BigDecimal from strings with explicit precision, final HALF_EVEN display and separate currency/quantity policies. Sort by effective timestamp and source sequence. Resolve trading calendars and distinct FX fix times explicitly.
- Authorise reads, mutations, exports and jobs by organisation and book. Use OIDC for the hosted pilot. Record submitter and reviewer separately. Encrypt sensitive storage, redact logs, test restore and define retention with the data owner before handling client data.

### API boundary

| Route under /v1/books/{bookId} | Result |
|---|---|
| POST /batches | Validate a role-specific source, return digest and row errors |
| POST /runs | Accept immutable manifest and idempotency key, return run ID |
| GET /runs/{id} | Status, reconciliation, drivers, exposures and exceptions |
| GET /runs/{id}/instruments/{key} | Lineage from summary to events and quotes |
| POST /runs/{id}/reviews | Submit, reject or approve with expected revision |
| POST /runs/{id}/publications | Export only the approved immutable result |

Return 422 for invalid input, 409 for stale decisions and 404 for inaccessible books. A valid calculation with a discrepancy returns a readable blocked report. Financial decimals travel as strings.

## 7. Build order and release criteria

| Stage | Deliver working behaviour | Proof before advancing |
|---|---|---|
| A. Local close | Java CLI reads a supplied book and writes deterministic report | Two independent calculations agree. A changed control quantity blocks and a limit breach stays visible |
| B. Real file pilot | Map one actual authorised export set to immutable inputs, including independent control and market data | Replay five consecutive sessions. Document every mismatch. No daily hand editing or fallback |
| C. Durable runs | PostgreSQL, versions, REST, leasing, correction replay | Two concurrent submissions, worker death, delayed correction and stale revision tests |
| D. Analyst workflow | React queue, drill-down, roles, approval and immutable export | Different users submit and approve. A blocked report cannot be published |
| E. Operational pilot | Scheduled imports, alerts, restore rehearsal and controls | Shadow ten business days beside an existing process with a named reviewer |

These are proposed gates, not reported results. Begin requesting an authorised sample during A. If no partner is available, use personal records offline and explicitly report the absence of institutional validation.

**Pilot scorecard.** Measure review minutes versus the existing process, unmatched cash and quantities, unexplained P&L, late files, duplicate reports, stale approvals and time to replay a correction. Target zero silently omitted records, zero duplicate publications and every unresolved break visible. Benchmark 100, 1,000 and 10,000 holdings with repeatable generated workloads. Record CPU, memory, timings, query plans and tail latency before optimising. Set a completion deadline with the pilot team.

**Engineering deliverables.** Produce a short design decision on dual-time data, a race-condition test, an incident report for a bad feed, a measured performance change and a recording of an analyst resolving a break. Explain trade-offs and limitations.

**Stop rule.** If an analyst cannot provide an independent closing record or does not use an exception review, revisit the workflow before building additional risk models. Defer Monte Carlo, VaR, benchmark attribution, broker trading, retail account aggregation and streaming infrastructure until the daily close is useful.

## 8. Input contracts and independent verification

### Source boundaries

Accept UTF-8 CSV with a header and RFC 4180 quoting. A batch belongs to one organisation, book, role and effective session. Dates use YYYY-MM-DD. Event times include a UTC offset. Require signed decimal strings using a point, up to 18 integral digits and 12 decimal places. Reject scientific notation, thousands separators, NaN, duplicate headers, unexpected columns and silent rounding. A mapping version translates source-specific fields into these columns.

| File role | Canonical columns |
|---|---|
| Instruments | instrument_id, symbol, venue, currency, price_unit, valid_from, valid_to |
| Positions, opening or control | as_of, instrument_id, units |
| Cash, opening or control | as_of, currency, amount, basis |
| Activity | event_id, occurred_at, sequence, type, instrument_id, units, price, fee, amount |
| Prices | instrument_id, session_date, observed_at, available_at, currency, raw_close, source_id |
| FX | session_date, observed_at, available_at, base_ccy, quote_ccy, rate, source_id |
| External valuation | session_date, book_value_gbp, net_flow_gbp, pnl_gbp, policy_id, source_id |
| Actions | session_date, instrument_id, action_type, source_id |

Each batch manifest includes file role, producing system, export identifier, timestamp, content checksum, row count, mapping version and coverage statement. A declared complete, empty activity file differs from a missing file. Require an explicit action-coverage attestation even on days with no actions. A dividend notice alone cannot create cash. Match the cash event and avoid duplicate entitlement recognition.

FLOW carries signed amount. INCOME carries a security and positive net amount. TRADE carries instrument, nonzero signed units, positive price and nonnegative fee. Other event fields stay empty. Positive units buy. Negative units sell. Reject unsupported types. Reject duplicate event IDs in one snapshot. Deduplicate identical batches at the request boundary. Corrected records require a new version and predecessor.

Resolve instruments by stable ID on the effective date. Require both endpoint prices for the reference format. Present a full outer comparison of expected and reported instrument IDs. Preserve missing rows separately from stated zero holdings. Compare quantities and cash exactly at the declared source precision. A different basis or unexplained rounding policy requires investigation.

### Daily operating cutoff

Compute opening and ending dates from the book calendar, using the exchange’s named time zone. Store the calendar version, close instants and independent FX fixing policy. Select events in (opening close, ending close] with a stable tie-breaker. Keep execution and receipt times separate. A later export may describe a valid earlier event. Select only facts received by the run’s knowledge cutoff. An observation’s effective date and publication time both matter. Never look ahead to a future quote.

The close can wait for a required file until the configured deadline. Then open a missing-input incident. A late arrival creates a new run. Do not display a stale complete badge. The prior verified closing book is the next opening balance. Any intervening gap or correction invalidates dependent drafts until recomputed. Preserve published reports.

### Independent valuation comparison

Select either a positions-only control profile or a full verification profile at onboarding. Profiles are versioned. In positions-only mode label external valuation and P&L checks UNVERIFIED. Never represent those as passing. In full mode require both external figures and compatible timing, flow, fee, income and rounding policies. A missing required reference or incompatible policy blocks publication under that profile.

Compare Atlas minus external using both values at agreed reporting precision. An absolute difference above £0.01 on either figure opens a blocking exception in the example policy. For the worked close, an external value of £28,480.16 produces a +£5.00 difference even though quantities agree. Investigate source timing, mark and FX differences before changing anything. An internal bridge with zero residual cannot detect a wrong price used throughout.

A second valuation source can supply both alternate marks and FX. On matched quantities, decompose Atlas minus control into price differences at Atlas FX plus control USD value times the FX difference. Compare the sum with the external gap. If only a total was supplied, show the difference and mark attribution as unavailable.

### Reproducible input fixture

The local JSON fixture represents a normalised, prevalidated two-date input. Its ordered event array determines order and its two price and rate entries correspond to start and end. The example uses the positions-only profile. Data freshness, calendars, coverage, independent origin and user identity are outside the Python calculator. The ingestion service must enforce them.

### Numerical test cases

| Case | Expected outcome |
|---|---|
| Buy 0.5 at USD 80 and pay 0.25 | Cash falls 40.25, units rise 0.5 |
| Sell 1 at USD 120 when closing price is 110 | Execution effect +10 USD before fee |
| Withdraw USD 50, otherwise flat market and currency | Value falls by 50 USD, economic P&L zero |
| Equity 75 and cash 25, policy 75% | Clear. Compare before formatting |
| Equity 75.001 and cash 24.999 | Breach despite 75.00% rounded display |
| Close entire position | Zero remaining exposure, execution effect retained |
| Change reported AAPL from 110 to 109 | +1 share difference, blocked and provisional |
| USD cash only, USD loses 5% in GBP | Stress loses 5%, no equity effect |
| Duplicate fill, oversell or zero price | Invalid. No publishable result |
| Correction recorded after original run | Original replay identical, revised run linked |

Use exact decimal addition and multiplication. Use 42 significant digits with HALF_EVEN for division in the reference path and round money to two decimals for display. Avoid comparing pre-rounded amounts to policy thresholds. For display, a separate rounding row may bridge the visible pennies. Never absorb unexplained P&L into fees.

## 9. Frontend specification

Build a desktop-first React and TypeScript application. One analyst should be able to answer “What changed, can I trust it, and who needs to act?” without exporting a spreadsheet. The standalone HTML prototype illustrates the result view using one historical example. It contains no account data and performs no approvals.

### Information architecture

| Route | Primary task | Result |
|---|---|---|
| /books | Choose an authorised book | Book selector and last successful session |
| /books/:id/imports | Upload, map and validate records | Batch receipt with accepted and rejected counts |
| /books/:id/runs | Filter by date, status, owner or breach | Review queue showing missing and blocked runs first |
| /books/:id/runs/:run | Inspect value, cash, net flows and P&L | Daily bridge, previous session and current data quality |
| /books/:id/runs/:run/holdings | Explain exposures | Sortable holdings, trade and mark detail drawer |
| /books/:id/runs/:run/breaks | Investigate discrepancies | Expected, observed, difference, owner and evidence |
| /books/:id/runs/:run/risk | Change assumptions | Baseline versus shocked result and contributions |
| /books/:id/runs/:run/review | Submit, approve, reject or export | Decision history and immutable report ID |
| /books/:id/history | Select two run revisions | Input, policy and output differences with timestamps |

### Interaction contracts

1. **Import.** Explicitly identify book, dates, basis and source role. Preview mapped rows with errors at cell level. Allow downloading a sanitised rejection file. Disable commit for invalid batches. Confirm uploaded row counts. A retry uses the same request key.
2. **Inspect.** Keep book, session date, time zone, run ID, knowledge cutoff and risk state visible. The page starts with opening value, net flows, economic P&L and closing value. A signed bar chart offers a table equivalent. Show USD amounts, GBP translations and source rows when a driver is selected.
3. **Investigate.** A break links to opening units, ordered fills and reported units. Show quote and FX timestamps alongside prices. Assign, comment or attach a corrected batch. After recalculation link to the new run and preserve the original.
4. **Stress.** Show percentage-point units beside inputs. Provide a reset. A request carries decimal fractions and the baseline run ID. Show the result for the submitted inputs only. Changing an input marks the last result stale. Scenarios cannot update official results.
5. **Review.** Show blocking reasons as text even when an action is disabled. Require an individual acknowledgement for every breach and a comment. A stale revision refreshes the decision screen and requires a new confirmation. A report can be shown as published only after a server receipt.
6. **History.** Present “as originally published” and “recalculated with corrected inputs” using explicit date and version labels. Provide a comparison table with the changed source row, author, reason, old value and new value.

### UI engineering

Use a typed HTTP client generated from the approved API contract. Use query keys scoped by organisation, book, run and revision. Keep filters in the URL, server data in a query cache and unsaved comments in component state. Clear private state on logout or tenant change. Avoid browser persistent storage for portfolio records. Cancel old requests on selection changes. Poll queued runs with backoff and stop on terminal states.

Render server-valued decimal strings with a decimal-safe formatter. The browser never recomputes authoritative numbers. Keep the bridge table accessible on narrow screens. Large tables use cursor pagination and stable sorting by value then instrument ID. Profile before adopting virtualisation. Expose keyboard sorting and visible focus, return focus after closing a drawer, announce status changes and include units in headers. Use signs and labels alongside colour.

| State | Response |
|---|---|
| Loading | Show the requested date and placeholders, never old values under the new date |
| No positions | Distinguish a confirmed all-cash book from missing inputs |
| Incomplete | Show missing roles and available actions. Leave unavailable totals blank |
| Blocked | Watermark provisional figures and disable publication |
| Breach | Show effective threshold, actual unrounded excess and review requirement |
| Session expired | Hide sensitive data, require sign-in and refetch permissions |
| Network timeout | Retain request ID and offer safe status lookup before retry |
| Superseded | Show replacement link and preserve original export |

### Frontend acceptance suite

Use component tests for signed amounts, comparison rows, keyboard navigation and stale data. Use browser automation for import through review with separate analyst and reviewer sessions. Assert that changing books during a delayed request cannot show the first book’s data. Test 390 px and 1440 px, keyboard-only operation and a printable report. Include screenshots of clear, breach, provisional and unavailable states. Validate every displayed driver against the API response.

## 10. Service and storage design

### Repository and ownership

| Directory to implement | Owns |
|---|---|
| backend/domain | Immutable book, event types, decimal policy, valuation, risk and reconciliation |
| backend/ingestion | Input adapters, mapping, source validation and version resolution |
| backend/application | Run orchestration, permissions, idempotency and reviews |
| backend/adapters | PostgreSQL, object storage, HTTP and job leases |
| frontend | React screens, generated client, accessibility and browser tests |
| infra | Local Compose, development identity configuration, migrations and restore scripts |

Keep these as package boundaries in one Maven application initially. Domain code cannot read clocks, files, Spring beans or a database. Provide explicit calendar, rate and valuation inputs. Expose calculate(book, policy), reconcile(expected, control) and stress(baseline, shocks) as pure operations. Execute large runs outside request transactions.

### Relational model

Use PostgreSQL and Flyway. Every business row has organisation_id. Use composite foreign keys preventing cross-tenant references. UUID resource IDs, timestamptz for instants, date for sessions, numeric(30,12) for source amounts and text decimal representations for full model output where needed. Model these tables before generating migrations.

| Table | Key data and constraints |
|---|---|
| book, book_grant | base_ccy, calendar_id, revision. Unique (book_id, subject_id, role) |
| instrument_version | instrument_id, valid_from/to, recorded_at, symbol, venue, scale, predecessor |
| source_batch | book_id, role, digest, mapping_version, received_at, source_ref, object_ref. Unique content within book, role, source and mapping |
| source_row | batch_id, row_number, external_id, effective_at, sequence, normalised_payload. Unique batch/row |
| mandate_version | book_id, effective_from, recorded_at, max_weight, tolerance, profile and policy JSON |
| run | book_id, date_pair, manifest_digest, revision, supersedes_id, job_state, data_state, risk_state, review_state. Unique book/manifest |
| run_input | run_id, role, batch_id, observation version references. Immutable after enqueue |
| job | run_id, attempts, lease_until, fencing_token, worker, available_at. One active job per run |
| run_result, holding_result | Immutable totals and per-instrument rows. Unique run and run/instrument respectively |
| exception, investigation_event | expected, reported, reason_code, assignment and append-only comments |
| review_event | run_id, actor, expected_revision, action, reason, breach_ids, decision_time |
| publication | Unique run_id, immutable object digest, artifact URI, approved_revision |
| request_receipt | actor, book_id, operation, idempotency_key, payload_digest, result_id. Unique within actor/book/operation/key |

Index runs by book, date descending and ID. Index unresolved exceptions by book, status and owner. Index quotes by instrument, effective date and recorded time descending. Index ready jobs by next attempt time. Capture query plans on representative data. Never use a timestamp alone as the ordering key.

### State and concurrency

| Dimension | States | Governing rule |
|---|---|---|
| Job | QUEUED, RUNNING, SUCCEEDED, FAILED | Only the latest lease can finalise a run |
| Data | INVALID, BLOCKED, READY_FOR_REVIEW | Invalid inputs produce no report. A blocked run can have provisional numbers |
| Risk | UNAVAILABLE, PROVISIONAL, CLEAR, BREACH | A breach does not imply bad inputs |
| Review | DRAFT, SUBMITTED, REJECTED, APPROVED, PUBLISHED | Approval and publication require current, complete inputs |

Lock the book revision briefly to accept a manifest. Canonicalise ordered IDs, units, model build, policy, calendar, dates and knowledge cutoff. Store a digest and the canonical body. Return the same receipt for identical retries. Reject a changed body under the same request key. Claim a queued job with a short transaction using FOR UPDATE SKIP LOCKED. Set an expiry and increment its fencing token. Compute outside the transaction. On commit verify the token and write result rows and states atomically. Transient failures retry with bounded backoff. Validation failures require corrected inputs.

Submit from DRAFT or REJECTED only with ready data. Reviewers can reject or approve SUBMITTED. The submitter cannot approve even if granted both roles. Check current book revision, required acknowledgements and expected run revision in the same transaction. If a source changes, retain prior decisions and mark the affected run superseded. A rejected run can be resubmitted with an explanation. Corrected facts always produce a new run.

Publication uses a stable object key per run and approved revision. Render from the immutable stored snapshot. Stage the artifact, commit its digest and pointer under a unique constraint, then expose it. Retry after a crash by verifying the digest. A cleanup job removes unreferenced staged artifacts after retention checks. The audit history records who viewed or exported sensitive reports.

### Access matrix

| Action | Operations | Analyst | Reviewer | Portfolio manager |
|---|---|---|---|---|
| Read authorised book and results | Yes | Yes | Yes | Published only |
| Import and correct | Yes | No | No | No |
| Run, investigate, simulate and submit | No | Yes | No | No |
| Approve, reject and publish | No | No | Yes | No |
| Download published report | Yes | Yes | Yes | Yes |

A separate access administrator manages grants without automatic access to data. Implement OIDC sign-in via Spring Security and a same-origin session. Keep tokens server-side. Enforce CSRF protection on mutations and check authorisation before returning cached or idempotent responses. Test forged book IDs, direct object requests, expired sessions and revoked permissions.

## 11. HTTP examples

Use JSON under /v1. Use multipart for files. All POST operations require Idempotency-Key and mutations of existing resources require If-Match with the current ETag. Return trace ID and stable error code. Decimal values use strings. Opaque IDs below illustrate request shapes.

### Create a run

POST /v1/books/b1/runs returns 202 with a status URL. The server verifies all source roles for the configured profile. The manifest ID points to immutable batch references.

```json
{"manifestId":"m17","openingDate":"2025-01-02","closingDate":"2025-01-03","knowledgeCutoff":"2025-01-04T08:00:00Z","bookRevision":8}
```

GET /v1/books/b1/runs/r17 returns a summary with links to details. A successful job can still have data exceptions.

```json
{"id":"r17","revision":3,"job":"SUCCEEDED","data":"READY_FOR_REVIEW","risk":"BREACH","review":"DRAFT","currency":"GBP","closingValue":"28485.16","pnl":"-11.91","externalValuation":"UNVERIFIED","exceptions":[{"id":"x1","kind":"WEIGHT","limit":"0.75","instrumentId":"US0378331005"}]}
```

### Scenario and review

POST /v1/books/b1/runs/r17/scenarios creates a hypothetical child result. Persist the baseline ID, shock parameters and model version. A −100% equity shock is valid. A nonpositive resulting FX rate is invalid.

```json
{"equityShock":"-0.20","usdInGbpShock":"-0.05"}
```

POST /v1/books/b1/runs/r17/reviews accepts SUBMIT, REJECT or APPROVE. Derive actor from the session.

```json
{"action":"APPROVE","acknowledgedBreachIds":["x1"],"comment":"Concentration excess escalated to the portfolio manager."}
```

Return 412 for failed If-Match and 409 for a current revision with an invalid transition. Use 401 for missing session, 403 for a denied operation on a visible resource and 404 for inaccessible books. An explicit source rule error returns 422.

```json
{"code":"BASIS_MISMATCH","batchId":"s22","row":8,"field":"basis","message":"Expected trade-date cash. Received settled cash.","traceId":"trace-91"}
```

Provide GET /v1/books, GET /v1/books/{id}/runs and run subresources /holdings, /exceptions, /drivers, /inputs and /history. Filter server-side and return items with nextCursor. Provide POST /exceptions/{exceptionId}/comments and /assignments under a run, preserving prior events. GET /publications/{id} under a run checks grants before serving the signed-off artifact. Generate OpenAPI and verify request and response examples in CI before building UI integrations.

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

## Pilot interview and evidence log

Speak with someone who actually reviews daily positions, for example an investment operations analyst, risk analyst or portfolio manager. Ask about the last discrepancy before showing a demo.

1. What arrived yesterday, from whom, in which format and by what deadline?
2. Which report is independently produced? Are its holdings trade-date or settled? Do prices include adjustments? Are dividends accrued or paid?
3. Walk through the last unexplained difference. Which spreadsheet columns or system records resolved it? Who could approve the correction?
4. What would prevent sending the report? What should remain visible even after approval?
5. Which manual check would save time if automated? Could the team run a local, read-only comparison against its existing process?

Obtain permission for a local trial. Start with sanitised headers and invented example rows. Keep real data in the owner's controlled environment. Never ask for brokerage credentials. Confirm market data entitlements separately. Use supported instruments only. If records do not align, record the limitation rather than inventing a mapping.

| Session | Input sources and basis | Existing review minutes | Atlas minutes | Breaks found / missed | P&L residual | Reviewer decision |
|---|---|---:|---:|---|---:|---|
| Pending | | | | | | |

Check completeness by input row counts, totals and unmatched IDs. Compare cash and shares exactly after agreed normalisation. Investigate any pricing or timing differences. Document user feedback, false positives and corrections. A pilot with no reviewer remains unvalidated.

## Public evidence and boundaries

These sources support a product direction. No claim is made about private systems, current vacancies, use of this design by a firm or verified customer demand.

| Evidence | Engineering implication for Atlas |
|---|---|
| [Bloomberg PORT](https://professional.bloomberg.com/products/bloomberg-terminal/portfolio-analytics/) describes portfolio exposure, attribution and stress analysis. | Let an analyst drill into security contributions and scenario changes. Daily accounting P&L explanation is narrower than benchmark performance attribution. |
| [J.P. Morgan Risk as a Service](https://www.jpmorgan.com/markets/risk-as-a-service) describes risk monitoring and P&L drivers. | Make changes explainable on a pinned book. This release uses end-of-day inputs. |
| [Goldman Sachs Marquee](https://www.goldmansachs.com/careers/blog/possibilities-marquee-a) connects institutional clients to market data and analytics. | Serve the same versioned result to API and desktop users. |
| [Morgan Stanley Prime Brokerage Matrix brochure](https://www.morganstanley.com/matrixinfo/assets/pdf/Morgan_Stanley_Prime_Brokerage_Matrix_Brochure.pdf) describes trade breaks, positions and what-if tools. | Include an exception investigation workflow. Historical product evidence only. |
| [JPMorgan Lead Software Engineer, Risk Tech](https://jpmc.fa.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1001/job/210814309) names Java, React and a platform serving risk managers. | Own the calculation contract and the analyst-facing workflow. |
| [Goldman Sachs London VP Software Engineering](https://higher.gs.com/roles/186815) covers design through testing, user acceptance and maintenance. | Deliver an operator runbook, recovery exercise and pilot acceptance record. This is an engineering role example, not a risk-team posting. |

## Historical inputs

[Apple daily prices in USD](https://www.kurzy.cz/akcie/apple-inc-AAPL/202501) show 243.85 and 243.36 for 2 and 3 January 2025. ECB reference rates per EUR from the EU Official Journal for [2 January](https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=OJ%3AC_202500010) and [3 January](https://eur-lex.europa.eu/eli/C/2025/11/oj/eng) supply USD 1.0321 and 1.0299, GBP 0.83118 and 0.82993. These reference fixes and US closing prices have different observation times. This is a retrospective example, not evidence of data availability at a particular cutoff. All positions, trades, limits and independent statements are invented for testing. No vendor feed is included.

Candidate connectors after the file pilot: [ECB exchange rates](https://data.ecb.europa.eu/data/datasets/EXR) and [Alpha Vantage raw daily series](https://www.alphavantage.co/documentation/). Verify instrument coverage, historical depth, usage rights, timestamps and fees before selecting a source.
