# Delivery log

**Current stage: B1, complete and awaiting review.** Stage A is reviewed and merged into `main`. B2 to E have not started. There is no API, React app, source mapping or pilot yet.

Evidence below was observed on 2026-12-28 with JDK 21.0.4 and Python 3.15.3 on macOS. Commands are in README.md.

| Ticket | Evidence | Next action |
|---|---|---|
| A1 | `JournalTest`, 9 passed. Fractional buys, sales, flows, income, fees, event order and invalid journals | Review |
| A2 | `ValuationTest`, 10 passed. Worked close from the contract plus separate hand arithmetic | Review |
| A3 | `CloseTest` 10 and `MainTest` 39 passed. Clear, breach, blocked and invalid cases, including a break and a breach together | Review |
| Reference | `close.py` unchanged, its 8 tests pass. `tests/crosscheck_java.py`: 300 of 300 generated books agree (85 clear, 31 breach, 68 blocked, 116 invalid). Figures are compared on the 184 that are valid | Rerun after any calculation change |
| B1 | `ValidateTest` 46, `CsvReaderTest` 3 and `TradingCalendarTest` 3 passed, 120 Java tests in total. Mixed cash basis and an unsupported split are refused at their exact rows. Row counts were checked against Python's `csv` module on the example set | Review |
| B1 test strength | Six deliberate faults each made the suite fail: window including the opening close, settled cash accepted, independence, cutoff, splits or consecutive sessions ignored. One-off, not saved | |
| Test strength | Four deliberate faults in throwaway copies each made the Java suite fail: flow at opening FX, limit treated as inclusive, breach hidden when blocked, cash given the equity shock. A one-off check: no script or output was saved | |

## Where Java and the Python reference differ

The written contract decides. Neither `close.py` nor `example/report.json` was changed. The cross-check asserts the first four rows.

| Smallest example | Python | Java | Contract |
|---|---|---|---|
| Any valid book | No `start`, `max_weight`, `shocks`, `input_sha256` or `build_version` | Present | Agreed addition after the stage A review |
| Any valid book | No label | `"external_valuation": "UNVERIFIED"` | Section 8: positions-only mode must label external valuation unverified |
| `"opening_cash": "1e4"` or `"10_000.00"`, `start` of `20250102`, a `fee` on a FLOW, an unknown field | Accepted | Exit 2 | Section 8: decimal and date formats, other event fields stay empty, unexpected columns rejected |
| An ID with a surrounding space or hidden character, or one symbol under two IDs | Accepted | Exit 2 | Section 3: reject or flag ambiguous mapping. Without a venue the rows cannot be told apart, so Atlas rejects |
| Weight above the limit by less than 42 digits can show | Clear | Breach | Section 4: compare unrounded weights |
| Residual limit | Rejects at £0.000001 | Blocks above £0.01 | Section 4 gives both. Not reachable from the CLI, because exact arithmetic gives a zero residual |
| Invalid input | `status`, `reason` | Also `"risk_status": "UNAVAILABLE"` | Section 2 exception table |

## Stage A review

No calculation errors were found. Each fix began with a failing test in `MainTest`.

| Defect | Status |
|---|---|
| 1. Near-duplicate instrument IDs, or one symbol under two IDs, could hide a limit breach | Fixed. Invalid, exit 2 |
| 2. Running out of memory exited 1, which means blocked | Fixed. Input is limited to 16 MiB (exit 2) and any internal failure exits 3. Also confirmed with a 3 GB file and a real out-of-memory run |
| 3. The report omits the start date, limit, shocks, input digest and build version | Fixed. Agreed additions to the report: `start`, `max_weight`, `shocks`, `input_sha256` and `build_version`. Rejected files have their digest logged to stderr |
| 4. Malformed Unicode IDs merged in the output | Fixed. Invalid, exit 2 |

The control statement is a separate file with its own digest and source since B1.

## B1 choices where the contract is silent

Each errs towards refusing the file. Confirm them against a real source in B2.

| Topic | Choice |
|---|---|
| Batches | One file per role and session, so prices and FX are two files each. File names have no spaces |
| Calendar | Supplied and pinned by checksum. Every weekday must be a session or a stated closure |
| Closing price time | Observed at or after the close, on the same exchange date |
| FX time | Observed on the session's own date in the fixing zone. A US session on a day without an ECB fix is refused |
| `price_unit` | `USD`, meaning dollars per share |
| `valid_to` | Inclusive. Empty means still valid |
| Symbols | One symbol under two IDs on the same dates is refused, even at different venues |
| Events outside the window | Listed in the report and not treated as errors |
| Dividends | Each `CASH_DIVIDEND` notice needs exactly one `INCOME` event in the window, and the reverse |
| Unsupported actions | Block only if the instrument is in the book |
| Independence | Refused if the control and the ledger name the same producing system |

## Remaining gaps

B1:

- All B1 evidence uses fabricated files. No real export has been seen, so this does not count towards the pilot.
- Accepted files are not turned into a close yet. That needs a source for the mandate (limit and shocks), which has no file role.
- Only the canonical columns are read. Source mappings and the external valuation comparison are B2.
- Different producing-system names do not prove independence, and the calendar is only as good as its source.
- Files are checked, not stored. Corrected versions and their predecessors arrive with stage C.

The JSON calculator from stage A:


- Not checked, by design of this format: whether the dates are consecutive sessions, price and FX timing, corporate actions, cash basis, and whether the control file is truly independent. These belong to B.
- Events carry no timestamps, so activity from outside the period is not detected.
- Income and flows recorded under the wrong type can offset each other and still reconcile, which misstates P&L.
- Control units sit inside the ledger's asset rows, so a holding missing from one side cannot be expressed. The domain check for it is tested but cannot be reached from the CLI.
- Identical ledger and control source labels are accepted.
- `symbol` is optional. If it is left out, one security under two different IDs is not detected.
- `build_version` is the Maven version, `0.1.0-SNAPSHOT`. It does not change between commits, so keep the jar to identify the exact code until releases are numbered.
- `external_valuation` is always UNVERIFIED. A wrong price used throughout would not be detected.
- Cash is compared exactly. A fractional fill can give more decimals than a broker statement, which would then block. The rounding rule must come from the real source in B2.
- An opening book worth zero is invalid, following the reference. The contract does not address newly funded books.
- No authorised sample has been requested or received. No institutional validation.
- No performance measurements. Tested on one machine, no CI.
