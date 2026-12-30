# Delivery log

**Current stage: E1, with the defects of the review of `a307b5b..4330cbf` fixed and a hold on runs whose policy or calendar was replaced. The five defects of the review of `4330cbf..89d488d` are fixed, and so are the six of the review of `4330cbf..5f29999`. So are the four of the review of `4330cbf..a690a02`. So are the five of the review of `4330cbf..43b2b62`. So are the three of the review of `4330cbf..9323edb`. The two of the review of `4330cbf..34929f6` are fixed on `review-fixes-7`. Awaiting an independent review.** B2 stays open: the source mapping and the five-session replay are blocked until there is an authorised export, so the real-data gate is not passed. Stage A was reviewed separately. The later review was made by the author of the code, so an independent one is still needed. There has been no pilot.

Evidence below was observed from 2026-12-28 to 2026-12-30 with JDK 21.0.4 and Python 3.15.3 on macOS. Commands are in README.md.

| Ticket | Evidence | Next action |
|---|---|---|
| A1 | `JournalTest`, 9 passed. Fractional buys, sales, flows, income, fees, event order and invalid journals | Review |
| A2 | `ValuationTest`, 10 passed. Worked close from the contract plus separate hand arithmetic | Review |
| A3 | `CloseTest` 10 and `MainTest` 39 passed. Clear, breach, blocked and invalid cases, including a break and a breach together | Review |
| Reference | `close.py` unchanged, its 8 tests pass. `tests/crosscheck_java.py`: 300 of 300 generated books agree (85 clear, 31 breach, 68 blocked, 116 invalid). Figures are compared on the 184 that are valid | Rerun after any calculation change |
| B1 | `ValidateTest` 48, `CsvReaderTest` 3 and `TradingCalendarTest` 3 passed. Mixed cash basis and an unsupported split are refused at their exact rows. Row counts were checked against Python's `csv` module on the example set | Review |
| B2, partial | `CloseBatchesTest` 10 and `ReplayTest` 10 passed, 142 Java tests in total. `example/batches` gives the figures in `example/report.json`. The contract's £5.00 valuation gap blocks although units and cash agree. `tests/crosscheck_java.py`: 259 of 259 generated CSV sets match Python with rows shuffled (78 clear, 27 breach, 56 blocked, 98 invalid). The other 41 books pay one instrument two dividends, which a batch set refuses. 40 of 40 generated chains of five linked sessions, across a weekend and a holiday, match Python on every session | Obtain an authorised export |
| B2 test strength | Ten deliberate faults each made the suite fail: sequence ignored, window ignored, opening and closing prices swapped, valuation gap not blocking, policy date ignored, unverified previous close accepted, session gap ignored, dropped holding ignored, revised opening price ignored, earlier breaks not carried forward. One-off, not saved | |
| C1 | `StoredRunsIT` 14 passed on PostgreSQL 17 in Docker, plus the 142 other Java tests. After a corrected price, the old report is byte-identical and recalculates to the same bytes, and the next session is flagged and can be rerun. Stored reports equal those of `replay`. The packaged jar was also run by hand against a separate database | Review |
| C1 test strength | Five deliberate faults each made the suite fail: lost lease can still write, stored runs editable, previous session not awaited, previous run left out of the run's identity, superseded opening not flagged. One-off, not saved | |
| C2 | `ApiIT` 15 and `WorkerRecoveryIT` 2 passed, with 142 unit tests and the 14 of `StoredRunsIT`. Eight simultaneous submissions of the same inputs made one run, one job and one result. Two of different inputs at the same book revision: one accepted, one told it was stale. A worker process killed with SIGKILL, once while reading inputs and once while writing its result, left nothing behind, and the job was finished once with the figures of an uninterrupted close. Sign-in in the tests uses a real login flow against a development provider. The README commands were run as written on the packaged jar and gave the figures in the contract's example | Review |
| C2 test strength | Nine deliberate faults each made the suite fail: receipt not rechecked under the lock, retry skipping the permission check, stale revision accepted, CSRF off, portfolio manager reading unpublished runs, run readable through another book, revoked grant still working, live lease stolen, report not reproducible. One-off, not saved | |
| D1 | 16 component tests and 4 browser tests passed, with 142 unit tests and 35 on PostgreSQL. In Chrome against the packaged jar: a set with errors is explained cell by cell and refused, a second set is imported by one person and calculated by another, and its blocked book moves above one that is first by name. Pages are checked for accessibility faults with axe and for sideways scrolling at 390 px. Four faults that no test had caught were found by looking at the screenshots, and fixed | Review |
| D1 test strength | Seven deliberate faults. Six made a suite fail at once: retry with a new key, old rows under a new filter, private data kept after the session ends, blocked runs not first, preview without the role, API change not in the approved description. The seventh, one cache shared by all books, was not caught until a test was added. One-off, not saved | |
| D2 | 147 unit tests, 45 on PostgreSQL (29 of them in `ApiIT`), 28 component tests and 6 browser tests passed. In Chrome against the packaged jar: a statement one dollar short is followed to `activity.csv` and `control-cash.csv`, assigned and commented on. Equity is shocked by −100% without changing the report. The corrected set makes revision 2, and the comparison shows the one changed cell, who imported it and why. Every driver shown is compared with the API's answer. Pages are checked with axe and for sideways scrolling at 1440 and 390 px, with screenshots of clear, breach, provisional and unavailable runs. The worked example's stress of £22,962.24 is unchanged, and the Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A D1 database with a stored run was upgraded and read back | Review |
| D2 test strength | Fourteen deliberate faults each made a suite fail: stale assignment accepted, scenario open to readers, unreproducible figures explained, fee left out of the cash trace, holdings sorted as text, comment on a missing exception, wrong source line, policy change not compared, one cache for all runs, stale result not marked, blocked not marked provisional, percent sent as given, header lost while sorting, amounts passed through a number. One-off, not saved | |
| D3 | 147 unit tests, 56 on PostgreSQL (11 of them in `ReviewIT`), 32 component tests and 7 browser tests passed. In Chrome against the packaged jar, with four people signed in separately: a breach is acknowledged with a comment, a correction arrives first and the approval is refused, then the new revision is approved and published using the keyboard. The portfolio manager's download has the digest shown to the reviewer, and has the same bytes after a later correction. Two reviewers racing leave one decision, and two publishers leave one report. A database failure in the middle of publishing leaves nothing behind, and the same request then succeeds once. The report was read as an A4 PDF and at 390 px. The Python cross-check still agrees. A D2 database with a stored run was upgraded and the run recalculated to the same bytes | Review |
| D3 test strength | Fifteen deliberate faults each made a suite fail: submitter may approve, calculator may approve, stale version accepted, breaches not acknowledged, superseded run approved, corrected opening ignored, blocked run submitted, waiting correction ignored, portfolio manager opens runs, comment becomes markup, download not recorded, acknowledgement kept after a change, retry with a new key, reason not shown, portfolio manager sent to the queue. One-off, not saved | |
| E1 | 147 unit tests, 66 on PostgreSQL (10 of them in `ScheduleIT`), 33 component tests and 8 browser tests passed. On a controlled clock: nothing is reported one second before the deadline and one incident is opened at it, Monday's set waits for Friday's, and both are calculated in order once Friday's arrives. Alerts are repeated until the receiver accepts them and contain no names. `infra/backup.sh` and `infra/restore.sh` were run by the tests: a run stored after the backup is absent from the copy, both restored runs recalculate to the stored figures, submitting the known manifest returns the original run, and an altered report is found by `atlas verify`. The README commands were run as written. In Chrome, an incident disappears without a reload once it is dealt with. The Python cross-check still agrees. A D3 database with a stored run was upgraded and verified | Review |
| Repeated imports | Decided on 2026-12-30: importing the original files after a wrong correction makes a new revision. In `ReviewIT`, the original files come back as revision 3 with the same report bytes, their own reason and a new review, and are published. A late retry for the first import and two simultaneous requests add nothing. In `ScheduleIT`, an old folder in the inbox does not undo a correction. With this change 147 unit, 68 PostgreSQL, 33 component and 8 browser tests pass, 4 of 4 deliberate faults were caught, and an E1 database with two runs was upgraded and verified SOUND | Review |
| Compose start | One command starts PostgreSQL, development sign-in, migrations and Atlas with its browser app. Observed on other ports: without the sample there are no books; with it, the stored report has the same bytes as `close` gives on this machine; in Chrome one person imports, a second calculates and submits, and a third approves; both ports refuse connections to this machine's network address; the container is read-only, not root, and holds no sample files; the data survives `down` and `up`; `verify` is SOUND and `infra/backup.sh` works. `ApiIT` checks that Atlas itself still listens on this machine only by default | Review |
| Review fixes | 147 unit tests, 82 on PostgreSQL (12 of them in `FindingsIT`), 33 component and 8 browser tests passed. Each regression test failed before its fix. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A database of the version before was upgraded and verified SOUND: its next set was refused until the policy and calendar were registered. The history of 1,000 linked sessions takes about a second, with invented runs that hold no figures. The README commands for stored runs and schedules, and the Compose sample, were run | Independent review |
| Review fixes test strength | Sixteen deliberate faults, at least one for each fix, each made its test fail. One-off, not saved | |
| Hold on replaced rules | 147 unit tests, 88 on PostgreSQL (6 of them in `ReferenceHoldIT`), 33 component and 9 browser tests passed. An approved run is not published once its policy is replaced, a later session waits for it, and the same files with the new policy release both. A policy that did not apply yet holds nothing. A corrected calendar holds only the sessions it changes. In Chrome, the run, its review page and the queue say so at 1440 and 390 px. The history of 1,000 held sessions, with invented runs, takes under a second. Eight deliberate faults were caught | Review |
| Second review fixes | 147 unit tests, 95 on PostgreSQL (17 of them in `FindingsIT`, 14 in `ScheduleIT`), 35 component and 9 browser tests passed. All seven new PostgreSQL tests failed before the fixes. Ten deliberate faults were each caught. A database of `89d488d` was upgraded: both stored runs recalculate and neither is held. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A history of 1,002 invented runs took 0.7 s. The set in `investigate.spec.ts` that brought the old limit back with an earlier cutoff now keeps the later policy, because the other is refused |
| Third review fixes | 147 unit tests, 102 on PostgreSQL (21 of them in `FindingsIT`, 17 in `ScheduleIT`), 37 component and 9 browser tests passed. All seven new PostgreSQL tests failed before the fixes. Nine deliberate faults were each caught. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A database of `5f29999` reads the same, without a new migration. A history of 1,002 invented runs took 0.8 s |
| Fourth review fixes | 147 unit tests, 106 on PostgreSQL (24 of them in `FindingsIT`, 18 in `ScheduleIT`), 39 component and 9 browser tests passed. The four new PostgreSQL tests and two new component tests failed before the fixes. Seven deliberate faults were each caught. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A database of `a690a02` reads the same, without a new migration. A history of 1,002 invented runs took 0.7 s |
| Fifth review fixes | 147 unit tests, 113 on PostgreSQL (29 of them in `FindingsIT`, 20 in `ScheduleIT`), 40 component and 10 browser tests passed. Four of the seven new PostgreSQL tests failed on their defect before the fixes. Two others stopped earlier on wrong test data and were checked with deliberate faults instead, as was the last, written afterwards. Ten deliberate faults were each caught. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A database of `43b2b62` was upgraded with migration V9 and verified SOUND. On this machine, with 1,500 invented sessions and a six-year calendar, the book list took 0.27 s instead of 1.4 s, and the runs list 0.11 s instead of 0.53 s |
| Sixth review fixes | 150 unit tests, 116 on PostgreSQL (32 of them in `FindingsIT`), 40 component and 10 browser tests passed. Two of the new PostgreSQL tests failed before the fixes. Nine deliberate faults were each caught, two of them only after the tests were made stricter. With 1 GB of memory, a file of 15 million blank lines and a set of 100,000 bad rows were each refused with an incident, and the other book was checked. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. A database of `9323edb` reads the same, without a new migration |
| Seventh review fixes | 152 unit tests, 118 on PostgreSQL (34 of them in `FindingsIT`), 41 component and 10 browser tests passed. The two new PostgreSQL tests failed before the fixes. Ten deliberate faults were each caught, one of them only after a test was added. A set of 100,001 instruments and a calendar of over 1 MB, stored by the build of `9323edb`, are `SOUND` and recalculate to the same figures, and are still refused when they arrive. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. No new migration |
| Benchmark | Four sizes ran in 15.4 minutes and each closing value agreed. 100 and 1,000 holdings ran twice and most medians differed by less than a tenth. The section below has the results. No product code was changed |
| Speed | 152 unit tests, 119 on PostgreSQL (`ApiIT` has one more), 41 component and 10 browser tests passed. The old and the new explanations were equal in every field for 382 sets with 879 holdings, some of them with a renamed instrument. Three deliberate faults were caught, two of them only by the new test with several holdings. The Python cross-check still agrees on 300 books, 259 CSV sets and 40 chains. The benchmark ran again in 6.4 minutes and every closing value agreed |
| E1 test strength | Fourteen deliberate faults each made a suite fail: deadline ignored, later session not held back, half-copied set taken, refused set not reported, missing inbox not reported, set for another book taken, unusual folder name repeated, undelivered alert forgotten, ending calendar not reported, resolved incident left open, damaged run not noticed, backup checksum not compared, backup readable by others, late session shown twice. One-off, not saved | |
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

## Review of `a307b5b..4330cbf`

All ten were reproduced on the packaged jar first. The calculation itself had no defect.

| Defect | Fix |
|---|---|
| 1. A session after a missing one was calculated, approved and published | Refused with `PREVIOUS_SESSION_MISSING` until the gap is filled. A run stored earlier after a gap is held |
| 2. A correction held only the next session | Every session that follows from it is held |
| 3. An import could loosen its own policy under the same version | Policies are registered by an administrator, and an import must use the one in force |
| 4. A cutoff with an offset of 16 hours made the book list fail for everyone | Offsets beyond 14 hours and the year 0 are refused |
| 5. An older set arriving late replaced a correction | The schedule leaves it for a person |
| 6. A changed calendar made two current runs for one session, and the next session crashed | Calendars are registered, and a run replaces the current one that closes on the same session |
| 7. A correction waiting to be calculated did not hold later sessions | It holds its own session and every later one |
| 8. Someone who submitted a run before it was rejected could approve it | Anyone who ever submitted it is refused |
| 9. A cutoff with more than six decimal places could never be calculated | Compared to the microsecond, as the database keeps it |
| 10. Symbols that differ only in case were accepted | Refused as ambiguous |

Choices made while fixing them:

| Topic | Choice |
|---|---|
| Who registers | `atlas register-policy` and `atlas register-calendar`, by whoever holds the database password, like grants. `atlas schedule` registers its calendar |
| Policy in force | The latest effective date, then the latest recorded time, then the latest registered, among those effective by the close and recorded by the cutoff |
| Correcting a calendar | A new version that covers every date of the earlier one. An older version serves only where both agree |
| What counts as a waiting correction | Files with a later cutoff than the current run, or with the same one that arrived after its files. Files with a later cutoff count whenever they arrived |
| Rules replaced after a run | The run, and every session that follows from it, cannot be submitted, approved or published until its files are imported again with the rules in force. Worked out on each request from the same rule that checks imports, so nothing stored can go stale. A published report stays as it was |
| Future cutoff | Refused, because nothing could be newer than it. Added with fix 5 |
| Example with an external valuation | Its policy has its own ID now, because it shared an ID and version with a different one |

Still open:

- A waiting import cannot be dismissed. It stays listed until it is calculated. One of a date that is no longer a session stays listed too, but holds nothing.
- Symbols that differ only in case may be real in some feeds, for example preferred shares. Check against the real source.
- A manifest with a bad offset that was imported before the fix still makes the lists fail.
- A yesterday's price relabelled as today's needs an independent valuation to be noticed. Receipt times and source names are what the manifest says.

## Review of `4330cbf..89d488d`

Made by the author in the same session, so not independent. All five were reproduced first.

| Defect | Fix |
|---|---|
| 1. An import with an earlier cutoff brought back a policy that had been replaced, and turned a blocked session into a ready one | Refused with `CUTOFF_TOO_EARLY` once the session was calculated under the later policy. If the later set is only waiting, it holds the session. A review page names a policy that the cutoff leaves out |
| 2. A run from the command line hid a correction that was waiting | Its files count from when they were first imported |
| 3. A scheduled set that could no longer be calculated was left without an incident | `IMPORT_REFUSED`, until something newer takes its place |
| 4. A held run raised no incident | `RULES_REPLACED` |
| 5. A run of a date removed from the calendar needed attention for ever | Marked as no longer a session. It needs nobody and cannot be published |

A first import with an early cutoff still uses the older policy, which is right for a set that was really made then. The reviewer sees the warning and decides. The published report does not repeat it.

## Review of `4330cbf..5f29999`

Made by the author in the same session, so not independent. All six were reproduced first. The first five had one cause: a corrected calendar reached finished runs and nothing else. Now the calendar registered last answers for all of them.

| Defect | Fix |
|---|---|
| 1. An import waiting for a removed session held every later one for good | It holds nothing and is not counted. It stays listed, marked, without a Calculate button |
| 2. A scheduled set that opens from a removed session waited for ever without an incident | A set that waits is checked too, and gets `IMPORT_REFUSED` |
| 3. The published report of a removed session was still called current | Marked in the list. Its bytes do not change |
| 4. The schedule kept the calendar it was set with | It uses the one registered last |
| 5. A removed session was listed as missing | It is not |
| 6. The last ready session could be one that is held | Held runs do not count, including those waiting for a correction |

## Review of `4330cbf..a690a02`

Made by the author in the same session, so not independent. All four were reproduced first.

| Defect | Fix |
|---|---|
| 1. The published list still said "Current" when an earlier session was corrected or the policy replaced. It is the only page a portfolio manager has | It says "Out of date" and why, from the same query as the run pages. The report's bytes do not change |
| 2. If the calendar removed the first scheduled session, the next set was never calculated and nothing said so | A set that opens before the first scheduled session waits for nothing |
| 3. A correction that opens on another date was not linked or comparable | Revisions belong to the closing session |
| 4. One failed refresh of the book list replaced the page and lost what was typed | The page stays, with a warning |

A correction that is only waiting to be calculated does not mark a published report, because it may change nothing.

## Review of `4330cbf..43b2b62`

Made by the author in the same session, so not independent. All five were reproduced first.

| Defect | Fix |
|---|---|
| 1. A session could be published on top of one that a reviewer had rejected | It is held, with every later one, until the rejected session is approved or corrected. A published report is marked. If the session before has only not been approved yet, the reviewer is told and nothing is held |
| 2. A session that had to be calculated again after a correction raised no incident | `OPENING_SUPERSEDED`, for the first such session only, because the others cannot be done before it |
| 3. An import by hand that nobody calculated raised no incident | `IMPORT_WAITING`, 15 minutes after the import and not before the deadline |
| 4. A policy recorded in the future was registered and never applied | Refused |
| 5. The lists slowed down with the length of the history | Two indexes, inputs decoded once and a cheaper calendar lookup. Time still grows with the history, but more slowly |

The contract does not say what a rejection means for later sessions, so the rule in 1 was decided on 2026-12-30.

## Review of `4330cbf..9323edb`

Made by the author in the same session, so not independent. All three were reproduced first.

| Defect | Fix |
|---|---|
| 1. A file of millions of rows used up the memory. No scheduled book was checked after it, and no incident opened | Reading stops at the declared row count, one set may declare 100,000 rows, and a manifest, policy or calendar may have 1 MB. If one book still fails, the others are checked |
| 2. Any new revision lifted a rejection, even one with the same figures | Only the approval of that revision or a later one does. This replaces the rule of the review before |
| 3. Two malformed filters of the runs list gave a server error | 400 |

## Review of `4330cbf..34929f6`

Made by the author in the same session, so not independent. Both were reproduced first.

| Defect | Fix |
|---|---|
| 1. The new size limits also applied to stored files. Sets accepted before them were reported as damaged, and one large calendar broke the book list | The limits are checked only where files arrive. Stored files are protected by their checksums |
| 2. The review of a new revision did not say that the one before had been rejected | It shows who rejected it, when and why. A rejection made while the page is open must be seen before deciding |

## Benchmark

`HoldingsBenchmark`, first measured before any optimisation, as section 7 of the product contract asks. One book, one trade for each holding, 11 revisions of one session. Apple M2 Pro with 16 GB, PostgreSQL 17 in Docker Desktop, the packaged jar with `-Xmx1g`. Median times. Each closing value equals one worked out separately by the generator.

| | 100 | 1,000 | 10,000 | 16,000 |
|---|---|---|---|---|
| Rows in the set | 607 | 6,007 | 60,007 | 96,007 |
| Preview | 15 ms | 32 ms | 244 ms | 369 ms |
| Import | 42 ms | 65 ms | 288 ms | 458 ms |
| Calculate and store | 69 ms | 399 ms | 3.5 s | 5.5 s |
| Book list | 10 ms | 10 ms | 9 ms | 9 ms |
| Bridge | 15 ms | 122 ms | 8.4 s | 29 s |
| Bridge, 4 people at once | 19 ms | 119 ms | 14.7 s | 61 s |
| Holdings, first page | 14 ms | 64 ms | 2.7 s | 7.5 s |
| One holding | 13 ms | 49 ms | 1.8 s | 3.9 s |
| Risk | 13 ms | 35 ms | 310 ms | 483 ms |
| Submit, approve and publish, once | 0.2 s | 0.4 s | 15.8 s | 43.8 s |
| Server CPU for each correction | 257 ms | 518 ms | 2.4 s | 3.8 s |
| Database CPU for each correction | 50 ms | 119 ms | 674 ms | 1.1 s |
| Heap left after a collection, at most | 31 MB | 145 MB | 585 MB | 818 MB |

- `Trace` searched whole files again for every holding and trade, so the bridge, the holdings and publishing grew with the square of the holdings. Each holding was stored by its own statement. Both are fixed on `stage-speed`:

| After the fixes | 100 | 1,000 | 10,000 | 16,000 |
|---|---|---|---|---|
| Calculate and store | 25 ms | 96 ms | 642 ms | 1.2 s |
| Bridge | 16 ms | 47 ms | 409 ms | 763 ms |
| Bridge, 4 people at once | 20 ms | 56 ms | 543 ms | 1.2 s |
| Holdings, first page | 16 ms | 45 ms | 346 ms | 582 ms |
| One holding | 15 ms | 40 ms | 319 ms | 525 ms |
| Risk | 15 ms | 36 ms | 308 ms | 530 ms |
| Submit, approve and publish, once | 0.3 s | 0.5 s | 1.0 s | 1.0 s |

- Import, preview, risk and the book list did not change beyond the noise. What is left of a page at 10,000 is recalculating the run from its files, about 0.3 s, which proves that the explanation is of the stored figures.
- Slowest at 10,000 after the fixes: the bridge took at most 0.8 s alone and 0.9 s with four people. With four people, 95 in 100 took under 0.8 s.
- The bridge of 10,000 holdings is a reply of 6.4 MB. How a browser shows it was not measured.
- The row limit of 100,000 worked with 1 GB and with 768 MB. The heap was filled each time, so the smallest that works is not known.
- No deadline is agreed, so nothing here passes or fails.

## B1 choices where the contract is silent

Each errs towards refusing the file. Confirm them against a real source in B2.

| Topic | Choice |
|---|---|
| Batches | One file per role and session, so prices and FX are two files each. File names have no spaces |
| Size | At most 100,000 rows in all files of a set. The contract's largest benchmark has 10,000 holdings, which is about 50,000 rows and its events. The limits apply to files that arrive, never to stored ones. A file with more rows than declared is refused without listing them |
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

## B2 choices where the contract is silent

| Topic | Choice |
|---|---|
| Policy | A JSON file pinned by checksum, with a version, source, effective date and recorded time. Refused if it is not yet effective or was recorded after the cutoff |
| Tolerance | Fixed at £0.01 in the code, not in the policy file |
| External figures | Net flow is compared as well as book value and P&L |
| Unused valuation | Refused under `POSITIONS_ONLY`, because it would otherwise be ignored |
| No opening row | Means zero units, because the opening file states complete coverage |
| Opening book | Must equal the previous verified close, including the prices of held instruments and both FX rates. A mark revised overnight blocks until the earlier session is rerun with it |
| First session | Nothing precedes it, so its opening book is reported as UNVERIFIED and does not block |
| After a failure | A blocked or invalid session blocks every later one. A risk breach alone does not |
| No control row | Never means zero. A position sold in full blocks unless the statement lists it with 0 units |

## C1 design decisions

| Topic | Decision |
|---|---|
| Spring | Not added yet. C1 needs only JDBC and Flyway. It arrives with HTTP in C2 |
| Run identity | Every input, the build version and the run it opens from. JSON layout and batch order do not matter |
| Input bytes | Stored in PostgreSQL, once per organisation, with the digest checked by the database. Reconsider object storage if volume requires it |
| Opening book | Fixed to a specific earlier run when submitted, so a later correction cannot alter what a run was based on |
| Refused files | Not stored. A set that passes the file checks but fails in replay, such as an oversell, is stored as INVALID |
| Books | Must be registered first, so a typing error in a manifest cannot create one |
| Retries | Three attempts, with a five-minute lease and a longer wait after each unexpected failure |

## C2 design decisions

| Topic | Decision |
|---|---|
| Permission | Grants are read from the database on every request, before looking up a receipt, so a revoked grant also stops retries |
| No access | A book without a grant answers 404, the same as one that does not exist. A missing role on a visible book answers 403 |
| Importing | `POST /v1/books/{id}/manifests`, which the contract implies but does not name. Operations imports, an analyst runs. All or nothing: one refused row stores nothing |
| Stale book revision | 409 `BOOK_REVISION_STALE`. The contract gives 412 to `If-Match`, and here the revision is in the body |
| Same inputs, new key | Returns the existing run, even if the book has moved on |
| Reused key, new body | 409 `IDEMPOTENCY_KEY_REUSED` |
| Refused files | The contract's error fields hold the first problem, and `problems` lists all of them |
| Exception IDs | Position in the stored report (`x1`, `x2`), which never changes |
| Access administrator | `atlas grant` and `atlas revoke`, by whoever holds the database password. Revoked grants are kept |
| Worker | One inside the server. `atlas work` can run beside it on the same queue |
| Spring | Started only by `serve`. The other commands run without it |

## D1 design decisions

| Topic | Decision |
|---|---|
| Serving the app | From the same jar and address as the API, so the session cookie needs no exceptions. The app is public and holds no data |
| Approved API | `frontend/api/openapi.json` is kept in source control and the server is tested against it. The typed client is generated and is not kept |
| Preview | The server checks the files, so the browser never decides what is valid. Nothing is stored |
| Order | Failed, blocked, invalid, opened from a corrected close or with replaced rules, waiting, breach, then the rest. A superseded run comes last |
| Missing session | One that a later run opens from and nothing closes on. The first session of a book is not counted |
| Problem list | Gives the place and reason of each error and leaves out the values, so it can be sent to the source |
| Stale data | Book, person and filter are part of every cache key. Loading shows a placeholder and never the previous rows |
| No answer | The app says the outcome is unknown and repeats the same request with the same key |

## D2 choices where the contract is silent

| Topic | Choice |
|---|---|
| Explanations | Recalculated from the stored files on each request and not stored. Refused with 409 if any figure differs from the stored report. The build version may differ |
| Exceptions | Stay in the stored report, numbered by position. Only what people say about them has a table, so there is no second copy to disagree |
| Scenario split | The equity effect is taken at the closing rate. The currency effect falls on the shocked book. Together they are the whole change |
| Assigning | Needs `If-Match` with the version seen, and fails with 412 if anyone added to the exception since. A comment does not need it |
| Who can be assigned | Analysts and Operations on that book |
| Reason for a correction | Asked for at import and optional. Sent in the form and not in the address, because addresses end up in logs |
| Comparison titles | "As calculated first", or "As originally published" once the earlier run has been published |

## D3 choices where the contract is silent

| Topic | Choice |
|---|---|
| Second person | Whoever calculated the run cannot approve it either, not only whoever submitted it. The approver may also publish |
| What makes a review stale | Any change to the run or to its book, including another session being calculated. The page then clears the acknowledgements and keeps the comment |
| Correction imported, not calculated | Submitting, approving and publishing its session or a later one wait until it is calculated |
| Rejecting | Always possible for a submitted run, even one that has been superseded |
| After a rejection | Later sessions can be calculated, but not submitted, approved or published, until that one, or a correction of it, is approved. Submitting it again or importing it again is not enough. It is not an incident, because it belongs to the review, but the book counts it as needing attention |
| Withdrawing an approval | Not possible. A correction makes a new revision |
| Review state | Worked out from the decisions and the publication, and stored nowhere else |
| Artifacts | Both forms are stored in PostgreSQL in the same transaction as the publication. The contract's staging and cleanup steps are for object storage and are not needed here |
| Published page | Made from the published JSON alone. It cannot say that it was replaced, because it never changes. The list of reports says so |
| Access record | Whole reports only: the published page and JSON, and the stored report from the API. Opening a run on screen is not recorded |
| List of reports | `GET /v1/books/{id}/publications` and the page `/books/{id}/published`, which the contract does not name. A portfolio manager needs a way to find reports |

## Departure from the contract

Section 10 says a run is unique per book and manifest. Since the decision on repeated imports, files that were replaced can have a second run, but only from a new import by a person. Everything else about the rule stands: the same import always gives the same run.

## E1 choices where the contract is silent

| Topic | Choice |
|---|---|
| Incidents | Worked out again on every check from the inbox, the calendar and the database. A missed or repeated check does no harm, and an incident closes only when its cause is gone. Nobody can close one by hand |
| Deadline | A length of time after the exchange's close, so early closes and daylight saving are handled |
| Gaps | A scheduled set is imported at once but not calculated until the session it opens from has been |
| Who | Scheduled sets are imported and calculated by "scheduled import", which is not a person. An analyst still submits the run and a reviewer approves it |
| Sets imported by hand | Never calculated by the schedule. An incident if nobody does it |
| Corrections in the inbox | Calculated as a new revision, unless the knowledge cutoff is earlier than that of the current run |
| End of the calendar | Reported 14 days ahead, because after it nothing would ever be late |
| Breaches | Not an incident. They belong to the review |
| Restoring | Always to a new database. Nothing overwrites or switches the current one |

## Remaining gaps

E1:

- Nothing runs the backups. How often, where they are kept, how they are encrypted and how long for have to be agreed with whoever owns the data. So do the deadline, the recovery objectives and who is called.
- Changes made after the last backup are lost. Sets still in the inbox are imported again, but manual imports, comments, reviews and publications are not.
- Alerts have only been sent to a test receiver on this machine.
- The contract also asks for counts of rejected rows, unexplained residual and failed publications. Refused sets are counted as incidents, but manual refusals and failed publications are only answered to the person or logged.
- Past incidents are kept but can only be read in the database.
- Every manifest in the inbox is read on each check, and a refused set is validated each time. Not measured with a large inbox. `atlas verify` recalculates every run, also not measured.
- If the server stops, nobody is told unless something outside runs `atlas status`.
- The Compose setup is for development. A hosted one (HTTPS, a real identity provider, a managed secret store) is not built. Schedules cannot be used in it without adding a folder for the inbox, and `infra/restore.sh` cannot reach its database, which is not published. No CI builds the image.

D3:

- The access record can only be read in the database. There is no page or command for it, and no retention period.
- Nobody is told that a run waits for review, or that a report they opened has been replaced.
- In a busy book, each calculation makes open reviews stale. This is deliberate, but has not been tried with real users.
- Printing was checked as a PDF made by Chrome, not on paper.
- "Sessions" here means separate browser profiles on one machine, with the development sign-in.

D2:

- Each page of a run recalculates it. Not measured with a large book.
- A change of the calculation code that alters any figure makes older runs impossible to explain with the new version. Their reports stay readable.
- Comments and owners stay with the run they were made on. They are not carried to its replacement.
- The external file gives totals only, so a valuation gap cannot be traced to an instrument.
- Nobody is told when something is assigned to them. There is no list of one person's exceptions across books.
- On a phone, the wider tables scroll sideways inside their box.

D1:

- A book without a schedule notices only gaps before a later session, not a session that is late today.
- The queue filters by who submitted a run and not by who owns its exceptions.
- Only the canonical columns can be imported, so there is no mapping step on the page. It depends on B2.
- Signing in again returns to the book list and not to the page that was open.
- Tried only in Chrome. The accessibility checks are automatic, and nobody has used it with a screen reader.
- The counts on the book list are calculated on each request. Not measured with many books or years of runs.

C2:

- The server listens on this machine only. Hosting needs HTTPS in front, forwarded-address handling and shared sessions, none of which is built or tested.
- Sign-in has only been tried with the development provider, not a real one. Disabling someone there does not end their session here, but revoking their grants does take effect at once.
- Sessions end after 30 idle minutes. The tests end them directly and do not wait.
- The lease expiry after a kill is set by the test. Nobody waited the five minutes.
- A job that fails for good can only be seen in the run list. There is no command to retry it.
- No rate limits.

C1:

- The triggers stop ordinary changes. The table owner can still remove them, so a hosted setup needs a separate application role.
- `atlas submit` with files that were replaced still returns the old run. Going back to them needs an import through the server.

B1 and B2:

- All evidence uses fabricated files. No real export has been seen, so this does not count towards the pilot.
- Only the canonical columns are read. The first source mapping needs a real export's column names and meanings.
- Many statements leave out positions that were sold in full. If the real one does, the last choice above would block every such day.
- A valuation gap is not split into price and FX differences. That needs the external party's own marks.
- A single `close` cannot check its opening book. `replay` and stored runs do.
- The five-session replay has only been run on generated books. The gate needs five real consecutive sessions.
- Different producing-system names do not prove independence, and the calendar is only as good as its source.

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
