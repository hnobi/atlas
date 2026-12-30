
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
