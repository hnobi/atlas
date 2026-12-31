## 10. Service and storage design

### Repository and ownership

| Directory to implement | Owns |
|---|---|
| backend/domain | Immutable book, event types, decimal policy, valuation, risk and reconciliation |
| backend/ingestion | Input adapters, mapping, source validation and version resolution |
| backend/application | Run orchestration, permissions, idempotency and reviews |
| backend/adapters | PostgreSQL, object storage, HTTP and job leases |
| frontend | React screens, generated client, accessibility and browser tests |
| infra | Image, local Compose, Google Cloud files, release, backup and restore |
| checks | What has to pass before a release: vulnerabilities, API changes, Google Cloud files, and a smoke test after one |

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

Lock the book revision briefly to accept a manifest. Canonicalise ordered IDs, units, policy, calendar, dates and knowledge cutoff. Store a digest and the canonical body, and beside them the calculation method and the build. Return the same receipt for identical retries. Reject a changed body under the same request key. Claim a queued job with a short transaction using FOR UPDATE SKIP LOCKED. Set an expiry and increment its fencing token. Compute outside the transaction. On commit verify the token and write result rows and states atomically. Transient failures retry with bounded backoff. Validation failures require corrected inputs.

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
