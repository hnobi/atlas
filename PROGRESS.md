# Delivery log

**Current stage: A, complete and awaiting review.** B to E have not started. API, React, file ingestion and the pilot do not exist yet.

Evidence below was observed on 2026-12-28 with JDK 21.0.4 and Python 3.15.3 on macOS. Commands are in README.md.

| Ticket | Evidence | Next action |
|---|---|---|
| A1 | `JournalTest`, 9 passed. Fractional buys, sales, flows, income, fees, event order and invalid journals | Review |
| A2 | `ValuationTest`, 10 passed. Worked close from the contract plus separate hand arithmetic | Review |
| A3 | `CloseTest` 10 and `MainTest` 28 passed. Clear, breach, blocked and invalid cases, including a break and a breach together | Review |
| Reference | `close.py` unchanged, its 8 tests pass. `tests/crosscheck_java.py`: 300 of 300 generated books agree (85 clear, 31 breach, 68 blocked, 116 invalid) | Rerun after any calculation change |
| Test strength | Four deliberate faults in throwaway copies each made the Java suite fail: flow at opening FX, limit treated as inclusive, breach hidden when blocked, cash given the equity shock | |

## Where Java and the Python reference differ

The written contract decides. Neither `close.py` nor `example/report.json` was changed. The cross-check asserts the first two rows.

| Smallest example | Python | Java | Contract |
|---|---|---|---|
| Any valid book | No label | `"external_valuation": "UNVERIFIED"` | Section 8: positions-only mode must label external valuation unverified |
| `"opening_cash": "1e4"` or `"10_000.00"`, `start` of `20250102`, a `fee` on a FLOW, an unknown field | Accepted | Exit 2 | Section 8: decimal and date formats, other event fields stay empty, unexpected columns rejected |
| Weight above the limit by less than 42 digits can show | Clear | Breach | Section 4: compare unrounded weights |
| Residual limit | Rejects at £0.000001 | Blocks above £0.01 | Section 4 gives both. Not reachable from the CLI, because exact arithmetic gives a zero residual |
| Invalid input | `status`, `reason` | Also `"risk_status": "UNAVAILABLE"` | Section 2 exception table |

## Remaining gaps

- Not checked, by design of this format: whether the dates are consecutive sessions, price and FX timing, corporate actions, cash basis, and whether the control file is truly independent. These belong to B.
- `external_valuation` is always UNVERIFIED. A wrong price used throughout would not be detected.
- Cash is compared exactly. A fractional fill can give more decimals than a broker statement, which would then block. The rounding rule must come from the real source in B2.
- An opening book worth zero is invalid, following the reference. The contract does not address newly funded books.
- No authorised sample has been requested or received. No institutional validation.
- No performance measurements. Tested on one machine, no CI.
