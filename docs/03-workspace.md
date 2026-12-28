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
