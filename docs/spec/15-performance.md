# Performance engineering

## Today

`HoldingsBenchmark` measures one generated book of 100 to 16,000 holdings on one computer. It checks every closing value while it measures and records query plans. Its results are in the [README](../../README.md#performance). It found and fixed a real fault, so the approach is kept.

It does not measure tail latency, garbage collection, processor time, the connection pool, long histories, several books or the browser.

## Workloads

| Name | Shape | Why |
|---|---|---|
| Pilot | 1 book, 100 holdings, 50 events a day, 250 sessions | Likely first user |
| Fund | 5 books, 1,000 holdings, 500 events, 750 sessions | Plausible growth |
| Edge | 1 book, 10,000 holdings, 5,000 events, 20 sessions | Present limit |
| Correction | Change one price 250 sessions back and recalculate everything after it | Worst routine case |
| Morning | 20 people, 5 books, reading and approving at once | Lock and pool pressure |

The shapes are assumptions until a pilot supplies real ones.

## Measures

| Area | Measure |
|---|---|
| Requests | Rate, median, 95th and 99th percentile, from at least 1,000 requests after warm-up |
| Calculation | Time per stage, runs per minute, 1, 2 and 4 at once |
| Java | Heap after collection, pause times, allocation rate |
| Processor and memory | Of the container, at the limits of Cloud Run |
| Database | Slowest statements with plans, pool waiting time, size per session |
| Browser | Time until the table can be used, memory after opening 20 runs, longest blocked moment |

## Method

1. State the question and the workload.
2. Record commit, machine, container limits, versions and data seed.
3. Measure first and keep the raw figures.
4. Change one thing. Measure again on the same machine.
5. Report both, with spread. A result from one laptop is a guide and not a promise.

A slower result fails CI only for counts that do not depend on the machine: number of queries per page, rows read, size of the browser bundle. Times are followed on one fixed machine.

## Suspects

Places in the code that may matter. None is proven to be a problem.

| Place | Reason |
|---|---|
| `BookService.trace` | Reads and recalculates the whole run for every page of holdings, cash or drivers |
| `RunStore.changed` | Reads every policy, calendar and current run of a book for each request on it |
| `BookStore.IMPORTS` | Parses the JSON of each stored manifest |
| `ScheduleStore.stored`, `atlas verify` | Work grows with the whole history |
| Five-year performance page | About 1,260 sessions. Needs `run_measure`, not reports |

A finished run never changes, so its explanation could be kept in memory by run ID with a size limit. Do this only if the morning workload shows the need.
