# Financial business rules

Rules are numbered so tests and errors can refer to them. "New" means not enforced by method 1.

## Time

| Moment | Meaning | Set by |
|---|---|---|
| Effective date | The session a fact is about (`as_of`, `session_date`) | Source |
| Observed | When a price or rate was seen in the market | Source |
| Available | When it was published | Source. If the source does not say, Atlas's receipt time, marked so |
| Exported | When the file was written | Source, if it says |
| Declared receipt | When the sender says it arrived | Sender |
| Recorded | When Atlas stored it | Atlas. The only time Atlas can vouch for |
| Valuation time | The exchange's close on the session | Registered calendar |
| Cutoff | Latest moment the run may know about | Person or schedule |

```mermaid
flowchart LR
    O[Observed] --> A[Available] --> E[Exported] --> D[Declared receipt] --> C[Cutoff] --> N[Submission]
    V[Exchange close] --> E
    D --> R[Recorded by Atlas]
```

An arrow means "not later than".

| Rule | Applies to | Requirement | State |
|---|---|---|---|
| T1 | Prices, FX | observed ≤ available | Built |
| T2 | Prices, FX | available ≤ exported | **From method 2** |
| T3 | All files | exported ≤ declared receipt ≤ cutoff ≤ submission | Built |
| T4 | All files | declared receipt ≤ recorded | Built. It follows from T3, because the cutoff may not be in the future |
| T5 | Activity | event time ≤ exported | Built |
| T6 | Positions, cash, external valuation | exported ≥ close of the session they describe | **From method 2** |
| T7 | Activity, actions with complete coverage | exported ≥ closing close, because a day cannot be complete before it ends | **From method 2** |
| T8 | Closing prices | observed on the session date and not before the close | Built |
| T9 | FX | observed inside the window of the FX policy | **Draft of method 3**, replaces "same date" |
| T10 | All files | The delay from the cutoff to the arrival in Atlas is shown | Built |

T10 informs and decides nothing, because replaying history is legitimate. Every set arrives after its cutoff, so a mark would be on every run, while the length of the delay tells three minutes from two years. Nobody but the sender vouches for what was known at the cutoff. See [decision 0014](../adr/0014-knowledge-and-ingestion-time.md).

Reference data (instruments, calendars, policies) has no lower bound in time, only effective dates.

A provider that supplies no export time has `exported` recorded as absent. T2, T6 and T7 then use the time Atlas received the file, which is later and so cannot hide look-ahead. The absence is shown.

## Which method applies

A book uses method 1 until an administrator names the first session of a newer one. The method follows the closing session and not the day of calculation.

- V1: The highest method applies whose first session is not later than the closing session.
- V2: The first session must be in the book's calendar. It may move to an earlier session later on, and never to a later one.
- V3: A stored run keeps its method, and the same files always find the same run.
- V4: A correction gets the method of its session. One of an older session therefore keeps the rules its files were made for, and does not hold up the sessions after it.
- V5: A policy may contain a setting of method 2 only if it takes effect on or after the first session of method 2.

## FX fixings

An FX policy is registered per book, like a mandate, and is versioned. **Built as a draft of method 3.** The file, every rule and worked examples are in [FX policy](18-fx-policy.md).

| Field | Example | Rule |
|---|---|---|
| Provider and fixing | `ECB`, `ECB_REFERENCE` | X1: every rate of a session comes from one fixing |
| Fixing time and zone | 14:15, Europe/Berlin | X2: all legs of a cross rate have the same observed time |
| Window | ±5 minutes | X3: observed outside it is refused |
| Publication limit | 24 hours | X4: published later is flagged |
| Rate type | `REFERENCE`, `MID`, `BID`, `ASK` | X5: the policy states it. Files do not, so Atlas cannot check it |
| Quote base | EUR | X6: a cross is formed only through this base |
| No-fixing day | `REFUSE` or `CARRY_PREVIOUS` | X7: a carried rate keeps its original date and is pointed out |
| Policy of each close | `opening`, `closing` | X8: the opening keeps the rates and the policy of the previous close, and a change is shown |

X7 matters in practice. The ECB publishes no rates on TARGET closing days, and US exchanges trade on some of them, such as 1 May and Easter Monday.

ECB reference rates are fixed at 14:15 in Frankfurt, hours before the US close, and the ECB publishes them for information only. They are suitable for demonstration and for a firm that has agreed to them. A book valued against a 16:00 London benchmark needs that fixing under licence.

**From method 2:** before FX policies exist, a minimal rule applies: the two legs of one session must share `source_id`, `observed_at` and `available_at`, and both sessions must use the same local fixing time in the calendar's `fx_fixing_zone`. A different `source_id` between sessions is accepted, because it can name a single export. The report states the time from the fixing to the close of each session in `fx_fixing_to_close`. It is negative if the close came first, as it can on a day with an early close.

## Independence

A different name proves nothing. Each registered source declares its operator, its system and its upstream sources. **Built**, except I3.

| Level | Condition | Effect |
|---|---|---|
| `INDEPENDENT` | An administrator confirmed the declaration with evidence within the last 12 months, and the two sources share no operator, system or upstream | Counts as verification |
| `SHARED_SOURCE` | They share an upstream | Shown. Not verification of the shared part |
| `SAME_PARTY` | Same operator, for example a broker's trades and the same broker's positions | A consistency check, labelled so |
| `UNKNOWN` | Not registered, not for this role, not confirmed or expired | Not verification |
| `MISSING` | Nothing was supplied | Not verification |

The level stands beside the report, for runs of every method. It decides no status.

**In the report, from method 2.** A report depends on its files alone, so it knows only the names in them:

| Level | Condition | Effect |
|---|---|---|
| `DECLARED` | The sender names another system than that of the ledger, and for a valuation another than that of prices and rates | Shown as declared and not confirmed |
| `SHARED_SOURCE` | The external valuation comes from the system of the prices or rates | An agreement counts as `UNVERIFIED`. A difference still blocks |
| `MISSING` | Nothing was supplied | `UNVERIFIED` |

- I1: Independence is judged per fact. A custodian can be independent for units while its valuation uses the same prices as Atlas.
- I2: A control that holds the same rows as a ledger file of its set, dates included and in any order, is refused. **From method 2.**

I2 finds a file that was sent twice. It cannot find a copy whose dates were changed, because the honest statement of a day without activity looks the same. Identical files in different sets are normal: a correct statement of Friday and a correct opening book of Monday hold the same rows. Files without rows are not compared, since a book of cash alone has them on both sides. Once raw files are stored, identical raw bytes from two sources will say more.
- I3: A book's policy names the level it needs for units, cash and valuation. Below it, the run cannot be submitted.
- I4: The level is stored with the run. Later changes to a declaration mark the run and never rewrite it. **Built.** A reviewer whose page is older than such a change has to look again.

## Books without a control

Real users often have one broker export and nothing to compare it with. Refusing to calculate pushes them to supply the same file twice under two names. Profile `RECONSTRUCTION` therefore calculates and explains, with data status `UNVERIFIED`. Such a run cannot be submitted, approved or published, and risk is `PROVISIONAL`.

| Profile | Units and cash | External value and P&L |
|---|---|---|
| `RECONSTRUCTION` (new) | Not checked | Not checked |
| `POSITIONS_ONLY` | Required | `UNVERIFIED` |
| `FULL` | Required | Required |

## Status

```mermaid
stateDiagram-v2
    [*] --> Queued
    Queued --> Running
    Running --> Queued: failed, up to 3 attempts
    Running --> Failed
    Running --> Invalid: inputs cannot be calculated
    Running --> Blocked: a difference is unresolved
    Running --> Unverified: no control (new)
    Running --> Ready: checks agree
```

```mermaid
stateDiagram-v2
    [*] --> Draft
    Draft --> Submitted: analyst
    Submitted --> Rejected: reviewer, with reason
    Submitted --> Approved: another person, each breach acknowledged
    Rejected --> Submitted: with explanation
    Approved --> Published
    note right of Approved
        Any newer revision, changed opening,
        replaced rule or waiting correction
        stops the next step
    end note
```

## Events

| Event | P&L treatment | State |
|---|---|---|
| Buy, sell | Market and execution effects, fee separately | Built |
| Deposit, withdrawal | External flow, never P&L | Built |
| Dividend | Income on the **ex-date**, receivable until paid | New. Method 1 books it when cash arrives |
| Tax not tied to a trade, such as withholding tax | Its own driver, Taxes | **From method 2** |
| Fee not tied to a trade | Fees, together with the fees of trades | **From method 2.** Method 1 accepts it only as a withdrawal, which overstates P&L |
| Interest received or paid | Its own driver, Interest, with its sign | **From method 2** |
| Currency conversion | Conversion effect against the closing rate | Built in the draft of method 3 |
| Split | Changes units and price together, no P&L | New |
| Ticker change | No financial effect | New |
| Merger, spin-off, rights, delisting with proceeds | None | Refused, with the instrument named |

- E1: An event whose type a mapping does not recognise is refused. It is never turned into a flow. Built.
- E2: A flow above the book's threshold (default 10% of opening value) is highlighted for the reviewer. **From method 2.** Each flow is compared alone, in USD, and changes no status. The policy may set `large_flow`.
- E3: Cash may go below zero only if the policy allows an overdraft, up to a stated amount. Methods 1 and 2 refuse any negative balance after any event. Built in the draft of method 3: `overdraft` in the policy names an amount for each currency, and it holds at the opening and after every event.
- E4: Prices must be raw. A file that carries only adjusted prices is refused, because the action would be counted twice.

## Corrections

| What was corrected | Existing runs | Approval | Published report | Later sessions |
|---|---|---|---|---|
| Source file, price or rate | Kept. A new revision supersedes it | Stays with the old run. The new one needs its own | Bytes unchanged, marked superseded | Held until recalculated |
| Policy or calendar | Kept, held | Cannot be published | Marked out of date | Held |
| Instrument record | Kept. Runs that used it are marked | As above | Marked | Held if value changes |
| Independence declaration | Kept, marked | Not withdrawn. The reviewer decides | Marked | Not held |
| Method (software) | Kept, recalculated with its own method | Unaffected | Unaffected | Unaffected |

- C1: Performance and risk series use the current revision of each session, name it, and are marked provisional if any session is not published.
- C2: People who downloaded a report that is later superseded are listed for operations, from the access record.
- C3: Comments stay with the run they were made on. The new revision links to them.
