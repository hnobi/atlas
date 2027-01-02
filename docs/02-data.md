## 8. Input contracts and independent verification

### Source boundaries

Accept UTF-8 CSV with a header and RFC 4180 quoting. A batch belongs to one organisation, book, role and effective session. Dates use YYYY-MM-DD. Event times include a UTC offset. Require signed decimal strings using a point, up to 18 integral digits and 12 decimal places. Reject scientific notation, thousands separators, NaN, duplicate headers, unexpected columns and silent rounding. A mapping version translates source-specific fields into these columns.

| File role | Canonical columns |
|---|---|
| Instruments | instrument_id, symbol, venue, currency, price_unit, valid_from, valid_to |
| Positions, opening or control | as_of, instrument_id, units |
| Cash, opening or control | as_of, currency, amount, basis |
| Activity | event_id, occurred_at, sequence, type, instrument_id, units, price, fee, amount |
| Prices | instrument_id, session_date, observed_at, available_at, currency, raw_close, source_id |
| FX | session_date, observed_at, available_at, base_ccy, quote_ccy, rate, source_id |
| External valuation | session_date, book_value_gbp, net_flow_gbp, pnl_gbp, policy_id, source_id |
| Actions | session_date, instrument_id, action_type, source_id |

Each batch manifest includes file role, producing system, export identifier, timestamp, content checksum, row count, mapping version and coverage statement. A declared complete, empty activity file differs from a missing file. Require an explicit action-coverage attestation even on days with no actions. A dividend notice alone cannot create cash. Match the cash event and avoid duplicate entitlement recognition.

FLOW carries signed amount. INCOME carries a security and positive net amount. TRADE carries instrument, nonzero signed units, positive price and nonnegative fee. Other event fields stay empty. Positive units buy. Negative units sell. Reject unsupported types. Reject duplicate event IDs in one snapshot. Deduplicate identical batches at the request boundary. Corrected records require a new version and predecessor.

Resolve instruments by stable ID on the effective date. Require both endpoint prices for the reference format. Present a full outer comparison of expected and reported instrument IDs. Preserve missing rows separately from stated zero holdings. Compare quantities and cash exactly at the declared source precision. A different basis or unexplained rounding policy requires investigation.

### Daily operating cutoff

Compute opening and ending dates from the book calendar, using the exchange’s named time zone. Store the calendar version, close instants and independent FX fixing policy. Select events in (opening close, ending close] with a stable tie-breaker. Keep execution and receipt times separate. A later export may describe a valid earlier event. Select only facts received by the run’s knowledge cutoff. An observation’s effective date and publication time both matter. Never look ahead to a future quote.

A book uses calculation method 1 until an administrator names the first session of method 2. How is in [Running](06-running.md#calculation-methods).

**From method 2:** a file must have been able to know its contents. Positions, cash, activity, actions and external valuations are refused if they were exported before the close of the session they describe. Prices and rates are refused if they became available after the export that contains them. Equal times are allowed. Instruments have effective dates only. Runs of method 1 keep their result.

Method 2 also takes three more activity types: FEE, TAX and INTEREST, for amounts that belong to no trade. `amount` is what the entry does to cash, so a charge is negative and a refund or credit positive. It must not be zero. FEE and TAX may name an instrument, which then carries the amount in its contribution. That instrument needs prices like any other in the book. INTEREST names none. A fee inside a trade stays in its `fee` column, where a charge is positive. All three are part of P&L, while FLOW never is. An unknown type is refused and never read as a flow.

Method 2 states what each check rests on. A different `producing_system` is a declaration by the sender, and Atlas shows it as declared and not confirmed. An external valuation from the system that supplies prices or rates never counts as verified, though a difference still blocks. A control with the same rows and dates as a ledger file is refused.

**Files collected in the browser.** Atlas writes their manifest itself, as version 2. What a source does not state is left out of it: export ID, export time, row count or coverage. If the source does not state that a file is complete, a person confirms it by name. Without an export time the rules above use the time of receipt, because the export cannot have been later. So a file that arrived before the close is refused, and one that arrived after it is shown to the reviewer as having no export time. A manifest of version 2 from outside is refused.

**Registered sources.** The name in `producing_system` can be registered with its operator, system and suppliers, and confirmed by a second person for up to 12 months. Atlas then says for units, cash and valuation whether the control is independent, shares a source, comes from the same party or is unknown. This stands beside the report and changes no figure or status. How is in [Running](06-running.md#registered-sources).

The policy may set `large_flow`, a fraction of the opening value above 0 and at most 1. Without it 0.10 applies. A FLOW above it, in or out, is shown to the reviewer. It changes no status.

**Knowledge time and ingestion time.** The knowledge cutoff, export time and receipt time in a manifest are declared by the source. Atlas records on its own when it first stored a set and when it calculated a run. Both kinds are shown apart, with the delay between the cutoff and the arrival. The delay informs. It changes no status and blocks nothing, because loading history late is normal. It does not show that the data was available by the cutoff. A cutoff in the future is refused.

Method 2 also requires the two rates of a session to come from one fixing: the same source_id, observed_at and available_at. Opening and closing rates must be fixed at the same local time in the calendar's fx_fixing_zone, so a clock change between them does not matter. Their source_id may differ, because it can name a single export. The report states how long before each close the rates were fixed. Atlas does not adjust the value for currency moves in between.

**Draft of method 3.** A share may also be in GBP. The `currency` of a price row then says what its number counts: USD, GBP, or GBX for pence. Methods 1 and 2 accept USD only. The rules are in [Currencies](spec/06-currencies.md#pounds-and-pence).

Cash files may have one row for each currency. Activity may have three more columns, all or none of them: `currency`, `other_currency`, `other_amount`. Without them everything is in USD, and that is refused if the book has cash in another currency and there is any activity. A new type `CONVERSION` exchanges one currency for another. Trades, income, fees and taxes may be paid in another currency than their own. The rules are in [Currencies](spec/06-currencies.md#cash-and-conversions). The policy may set `overdraft`, such as `{"GBP": "500"}`, for how far each balance may go below zero.

The close can wait for a required file until the configured deadline. Then open a missing-input incident. A late arrival creates a new run. Do not display a stale complete badge. The prior verified closing book is the next opening balance. Any intervening gap or correction invalidates dependent drafts until recomputed. Preserve published reports.

### Independent valuation comparison

Select either a positions-only control profile or a full verification profile at onboarding. Profiles are versioned. In positions-only mode label external valuation and P&L checks UNVERIFIED. Never represent those as passing. In full mode require both external figures and compatible timing, flow, fee, income and rounding policies. A missing required reference or incompatible policy blocks publication under that profile.

Compare Atlas minus external using both values at agreed reporting precision. An absolute difference above £0.01 on either figure opens a blocking exception in the example policy. For the worked close, an external value of £28,480.16 produces a +£5.00 difference even though quantities agree. Investigate source timing, mark and FX differences before changing anything. An internal bridge with zero residual cannot detect a wrong price used throughout.

A second valuation source can supply both alternate marks and FX. On matched quantities, decompose Atlas minus control into price differences at Atlas FX plus control USD value times the FX difference. Compare the sum with the external gap. If only a total was supplied, show the difference and mark attribution as unavailable.

### Reproducible input fixture

The local JSON fixture represents a normalised, prevalidated two-date input. Its ordered event array determines order and its two price and rate entries correspond to start and end. The example uses the positions-only profile. Data freshness, calendars, coverage, independent origin and user identity are outside the Python calculator. The ingestion service must enforce them.

### Numerical test cases

| Case | Expected outcome |
|---|---|
| Buy 0.5 at USD 80 and pay 0.25 | Cash falls 40.25, units rise 0.5 |
| Sell 1 at USD 120 when closing price is 110 | Execution effect +10 USD before fee |
| Withdraw USD 50, otherwise flat market and currency | Value falls by 50 USD, economic P&L zero |
| Equity 75 and cash 25, policy 75% | Clear. Compare before formatting |
| Equity 75.001 and cash 24.999 | Breach despite 75.00% rounded display |
| Close entire position | Zero remaining exposure, execution effect retained |
| Change reported AAPL from 110 to 109 | +1 share difference, blocked and provisional |
| USD cash only, USD loses 5% in GBP | Stress loses 5%, no equity effect |
| Duplicate fill, oversell or zero price | Invalid. No publishable result |
| Correction recorded after original run | Original replay identical, revised run linked |

Use exact decimal addition and multiplication. Use 42 significant digits with HALF_EVEN for division in the reference path and round money to two decimals for display. Avoid comparing pre-rounded amounts to policy thresholds. For display, a separate rounding row may bridge the visible pennies. Never absorb unexplained P&L into fees.
