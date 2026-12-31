# Testing and financial validation

## Principle

An expected financial result comes from the written method, worked by hand or by separate code. It is changed only when the method changes, in a commit that says so. A failing comparison starts with the smallest counterexample.

## Suites

| Suite | Now | Adds |
|---|---|---|
| Java unit | Calculation, validation, command line | Each rule in the business rules by number, each worked example |
| PostgreSQL and HTTP | Races, killed workers, access, corrections, restore | Upgrade from every released version, database roles, sandboxes |
| Python reference | One currency | Several currencies, dividends, splits, returns, risk |
| Cross-check | Generated books, sets and chains | Generated currencies, conversions, carried prices, invalid times |
| API contract | Running server equals the approved file, and no breaking change against `main` | Examples sent for real |
| React components | States and failures | New components |
| Browser journeys | Packaged app, accessibility | Journeys in the [frontend specification](10-frontend.md#journeys) |
| Hosted | None | Smoke test after each deployment |
| Performance | Holdings benchmark by hand | See [Performance](15-performance.md) |

## Independent checks per figure

| Figure | Independent route |
|---|---|
| Accounting | Python reference with `decimal`, separate structure |
| Linked return | Rebuilt from published values and flows |
| Money-weighted return | Put the answer back into the equation. The sum must be zero |
| Volatility, correlation, beta | Python `statistics`, and closed forms for two assets |
| Risk contributions | Must add up to the total. Numerical derivative of σ |
| VaR and ES | Sorted by separate code, with ties and fractional tails. Bounds: ES ≥ VaR at the same level |
| Mapping | A person maps ten rows of the authorised sample by hand |

Properties that must always hold:

- Splitting a trade into parts at one price with the same total fee changes nothing.
- A flow without market movement gives no P&L and no return.
- Quoting in pence or pounds gives the same value.
- A split without price movement gives no P&L.
- Converting at the closing rate without a fee gives no P&L.
- Doubling every holding and cash balance doubles money figures and keeps percentages.
- Changing the order of files or rows changes nothing.
- Groups of an exposure add up to the whole.
- A zero shock changes nothing.

## Upgrades

A small database made by each release is kept as a test file with fabricated data. The new release migrates it and runs `atlas verify`. This is the test that protects history.

## Test strength

For each new financial or access rule, one deliberate fault is introduced and must be caught, as was done by hand for the present build. A mutation tool on the `domain` package can take this over if it proves reliable.

## Reporting

A report of test results names the command, the commit and the outcome, and says which suites were not run. Fabricated data proves behaviour. It does not count as evidence that a real source works.
