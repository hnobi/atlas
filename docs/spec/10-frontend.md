# Frontend and user experience

The present workspace is worth keeping: server-calculated figures shown as text, filters in the URL, focus handling, tables behind every bar, no private data kept after sign-out, and tests at 390 and 1440 pixels. What it lacks is everything between runs: no book over time, no market data, no setup.

It should look like a working tool. Dense tables, small headings, one accent colour, status by word and tone together.

## Navigation

```mermaid
flowchart TD
    B[Books] --> O[Overview]
    B --> Q[Sessions<br/>queue, runs, incidents]
    B --> P[Performance]
    B --> X[Risk and exposure]
    B --> R[Reports]
    B --> D[Data<br/>today's session, history]
    Q --> RUN[Run<br/>value, holdings, exceptions, risk, review]
    RUN --> C[Compare revisions]
    S[Reference] --> I[Instruments]
    S --> M[Prices and rates]
    A[Administration] --> A1[Books and mandates]
    A --> A2[Sources and mappings]
    A --> A3[People and access]
    A --> A4[Audit]
```

Eleven top-level entries would split single tasks. Compared with that list: **Reconciliation** stays inside a run, because a difference only has meaning there, with a cross-book queue in Sessions. **Operations** is the Data page. **Audit** is part of Administration. **Performance** appears once a book has two linked sessions. People see only what their roles can use.

## Screens

### Books
All books with status, last ready session, open work and incidents. Built. Adds base currency and value of the last published session.

### Overview
**For** portfolio managers and analysts. **Answers** where the book stands and whether it can be trusted.

```text
┌ Training mandate · GBP ──────────── Session 3 Jan 2025, 16:00 New York · Published r2 ┐
│ Value £28,485.16 │ P&L −£11.91 │ Return −0.04% │ Net flows +£805.84 │ Cash 24.3%      │
├──────────────────────────────────────┬────────────────────────────────────────────────┤
│ Value and linked return       [1M ▾] │ Can I trust it?                                │
│  ▁▂▂▃▅▅▆   gaps shown as gaps        │  Units and cash   Agree · Independent          │
│                                      │  Valuation        Not checked                  │
│                                      │  Prices           3 Jan · all fresh            │
│                                      │  Approval         Rita, 4 Jan 09:12 UTC        │
├──────────────────────────────────────┼────────────────────────────────────────────────┤
│ What moved it        contributors ▾  │ Needs attention                                │
│  AAPL   −£29.33                      │  1 limit breach, acknowledged                  │
│  Currency +£17.42                    │  0 differences · 0 incidents                   │
└──────────────────────────────────────┴────────────────────────────────────────────────┘
```

- Each figure links to the run it comes from. All come from one session, named at the top.
- If a later session exists that is blocked or missing, a line above the figures says so. Older figures never pass as today's.
- A portfolio manager sees published sessions only.

### Data: today's session
**For** operations. **Answers** what is still missing.

```text
┌ Session closing 6 Jan 2025 ───────────────────────── Due 7 Jan 03:00 UTC ┐
│ Input              Source           Received     Rows   State            │
│ Opening book       Close of 3 Jan   –            1      Carried          │
│ Activity           Broker           6 Jan 22:10  14     2 rows rejected ▸│
│ Custodian units    Custodian        –            –      Missing  [Upload]│
│ Prices             Price source     6 Jan 23:01  12     Complete         │
│ FX                 ECB              6 Jan 15:02  2      Complete         │
│ Corporate actions  Broker           6 Jan 22:10  0      Confirm none ☐   │
├──────────────────────────────────────────────────────────────────────────┤
│ [Upload files]           Confirm session: 2 things are missing           │
└──────────────────────────────────────────────────────────────────────────┘
```

Dropping a file detects its source, shows the first rows side by side (original and as Atlas reads it), rejected rows with reasons, and columns nobody uses. Uploading a complete `manifest.json` set remains under "More".

### Mapping editor
Left: original columns with sample values. Right: Atlas fields with the chosen rule. Below: the result for the sample, updated by the server. A version is saved as draft, tested on at least one file and activated by a second person. **Built.** That person reads the mapping as sentences, with what differs from the version in use.

### Performance
Period picker, linked return, benchmark if configured, table by session with value, flows, P&L, return, revision and status. A break in the chain is shown and explained.

### Risk and exposure
Exposure by currency, sector, country and issuer, limits with their history, volatility, VaR and drawdown with number of observations, scenarios. Unavailable measures show what is missing.

### Run
Value and P&L, holdings, exceptions, risk and review, as built. Adds the evidence level of each check, carried prices and rates. Every source row leads to the row of the original export, **built**.

### Reference and administration
Instruments with their identifiers over time. Prices and rates by session with gaps, stale values and corrections. Books, mandates with both versions side by side before confirming, calendars, sources, people, audit.

## Journeys

| Journey | Steps | Success |
|---|---|---|
| Daily load | Data → drop files → fix rejects → confirm | No JSON or terminal |
| Resolve a break | Sessions → exception → original rows → corrected file → recalculate → compare | Cause named by file and row |
| Approve | Queue → run → evidence → acknowledge breaches → approve → publish | A stale page is refused |
| Monthly view | Overview → Performance → worst day → its run | Four clicks at most |
| New book | Administration → book → mandate → calendar → sources → people → first session | No command line |

## Grids

One shared table component on the present HTML tables.

| Capability | Decision |
|---|---|
| Sorting, filtering, paging | On the server, because the browser never holds the whole book |
| Column visibility, pinning, resizing | TanStack Table, which is MIT licensed and brings no markup or styles |
| Grouping with totals | From the server. Totals added in the browser would be a second calculation |
| Saved views | The URL first, then named views per person |
| Virtual scrolling | Only if a measured page of 1,000 rows is slow |
| Keyboard | Normal table with buttons and links. The full grid pattern only for an editable grid |
| Export | From the server, unrounded, with session, revision and status in the file |

AG Grid was considered. Its free edition is capable, but grouping and aggregation are commercial (about $999 per developer), and the injected styles have to be checked against Atlas's content policy.

Local and base amounts are separate columns with the currency in the header.

## Charts

| Chart | Purpose | Stage |
|---|---|---|
| P&L waterfall | Opening to closing, through flows and drivers | J |
| Value and linked return | Over time, two separate charts and never two axes | J |
| Exposure bars | Share against limit | J |
| Drawdown | Depth and length | K |
| Correlation table with shading | Values printed in the cells | K |
| Risk contribution | Share of weight against share of risk | K |
| Scenario comparison | Loss per scenario | K |
| P&L distribution with VaR line | Only with the VaR behind it | K |

Drawn as SVG components of Atlas's own, with `d3-scale` and `d3-shape` for the arithmetic of axes. Six simple chart types do not justify a large library. Pies, gauges and world maps are not used. Hovering shows the same text a keyboard user gets on focus, dragging or the period picker selects a range, and selecting a point opens its run. Every chart has "Show as table" and an export. Positions of marks may use binary numbers, labels always use the server's text.

## States

| State | Shown |
|---|---|
| Loading | Name of what is loading, never the previous book's values |
| Empty | Why, and the next step for this role |
| Partial | What is missing, beside what is there |
| Unavailable measure | Reason, required and available number |
| Provisional, unverified | Word and pattern on every figure |
| Refused | Server's message, trace ID, what to do |
| No answer | Whether trying again is safe |
| Signed out | Private data removed |

## Component responsibilities

| Component | Does | Does not |
|---|---|---|
| `Amount` | Formats a decimal string with currency and sign | Parse to a number |
| `DataTable` | Layout, sorting requests, column choice, paging | Add up |
| `Evidence` | Shows check, level and source | Decide a status |
| `Chart` parts | Draw, focus, table view | Fetch |
| `SessionPicker` | Chooses a session and revision | Fall back to another one silently |

## Preferences

Light and dark themes through CSS variables, both tested for contrast. Search with `/` for instruments and sessions. Shortcuts only for moving in lists. Preferences are stored on the server, so nothing about a portfolio stays in the browser.

Below 700 pixels, reading, approving and incidents work. Mapping and wide comparisons say that they need a larger screen.

## Acceptance

Each screen has component tests for its states, a browser journey with the right role and one with the wrong role, an automated accessibility check at both widths, and a comparison of every shown figure with the API answer. Before a pilot, one person who uses a screen reader and two operations people try the daily load.
