# Product requirements

## Users

| User | Needs to | Today |
|---|---|---|
| Operations | Load the day's records and fix what is missing | Must write `manifest.json`, checksums and row counts by hand |
| Analyst | Explain the result and work through differences | Served |
| Reviewer | Judge whether the evidence is good enough to approve | Served, but cannot see how independent the evidence is |
| Portfolio manager | See value, performance and exposure over time | Sees only a list of single-day reports |
| Risk manager | Follow limits and risk across sessions | One limit and one shock, per run |
| Administrator | Set up books, people, rules and sources | Command line with database access only |

A risk manager uses the Analyst role at first. A separate role is added only if a firm needs different permissions.

## Outcomes

| ID | Outcome | Accepted when |
|---|---|---|
| R1 | A broker or custodian export is loaded as it was downloaded | An operations user completes a session in the browser without seeing JSON, a checksum or a canonical column name |
| R2 | Nothing unknown at the cutoff can enter a run | Every rule in [Business rules](02-business-rules.md#time) has a test that breaks it, and each is refused |
| R3 | The strength of every check is visible | A run says whether its evidence is independent, shares a source, comes from the same party or is missing |
| R4 | A book can hold USD, GBP and EUR cash and securities, including pence-quoted ones | The worked example in the [methodology](03-methodology.md#several-currencies) is reproduced by Java and Python |
| R5 | A portfolio manager understands performance without opening a run | Value, P&L, return, exposure and approval state for a period are on one page |
| R6 | Old results survive every upgrade | `atlas verify` reports SOUND for every run stored by every earlier release |
| R7 | A visitor can use Atlas online safely | They finish import, calculation, approval and publication in their own sandbox, which no one else sees |
| R8 | Setup needs no command line | A new book reaches its first published report in the browser |
| R9 | Risk figures appear only when the history supports them | Too short or broken a history shows the reason, not a number |

R1 to R3 and R6 are required for a first operational release. R4 is required if the pilot book holds more than USD securities.

## Quality requirements

- **Exactness.** Money is decimal from file to screen. Statistical risk measures may use binary floating point, are labelled as estimates and never feed an accounting figure.
- **Reproducibility.** Same inputs and same method give the same bytes.
- **Honest absence.** A missing value is shown as missing with its reason. Sample data is never a fallback.
- **Separation.** Data status and risk status stay separate. No override hides a difference.
- **Accessibility.** WCAG 2.2 AA is the target. Every chart has a table with the same values.

## Boundaries

Out of scope: retail tracking, budgeting, advice, order execution, payments, crypto wallets and subscriptions.

Deferred until a real book needs it: derivatives, fixed income, short positions, margin, stock lending, private assets, intraday valuation, pre-trade compliance and official fund NAV.

Rejected for now, with reasons:

| Feature | Reason |
|---|---|
| Monte Carlo simulation | For linear holdings it adds model risk and says little that historical simulation does not. Reconsider with options |
| Configurable dashboard layouts, split screens, resizable panels | No user has asked, and each multiplies the states to test. Saved filters in the URL cover the first need |
| Automatic provider failover | Swapping a price source silently changes the valuation basis. A person chooses the replacement, and the run records it |
| SFTP | No source needs it yet. The scheduled folder covers file drops |
| Executable mapping scripts | Untrusted code beside financial records |
