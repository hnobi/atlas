# FX policy and currencies of method 3

Status: accepted and **built as a draft**. Only tests can use method 3 until exchange calendars and the other open parts are complete, and then it is released as a whole. Formulas are in the [methodology](03-methodology.md#several-currencies), types in the [currency domain](06-currencies.md).

A report needs to know which exchange rate counts. Methods 1 and 2 accept any rate with the date of the session. That leaves three questions open: who fixed it and when, what happens on a day without a fixing, and what happens if a firm changes its source.

## What a policy says

One file for each book, registered like the mandate. It has versions, and none is changed. The example is [`example/fx-policy.json`](../../example/fx-policy.json).

```json
{
  "fx_policy_id": "training-fx",
  "version": "1",
  "source": "Fabricated for this example",
  "organisation": "Example organisation",
  "book": "Training mandate",
  "effective_from": "2024-12-31",
  "recorded_at": "2024-12-31T09:00:00Z",
  "base_currency": "GBP",
  "producing_system": "Fabricated FX file",
  "fixing": "ECB_REFERENCE",
  "rate_type": "REFERENCE",
  "quote_base": "EUR",
  "fixing_time": "14:15",
  "fixing_zone": "Europe/Berlin",
  "window_minutes": 5,
  "late_after_hours": 24,
  "no_fixing": "CARRY_PREVIOUS",
  "max_carry_days": 4,
  "fixing_calendar": {
    "from": "2024-12-31",
    "to": "2025-12-31",
    "closures": ["2025-01-01", "2025-04-18", "2025-04-21", "2025-05-01", "2025-12-25", "2025-12-26"]
  }
}
```

There are no defaults. Each field is a decision of the firm, and a file without one is refused. `max_carry_days` is there only with `CARRY_PREVIOUS`.

## Rules

| Rule | Text | If broken |
|---|---|---|
| X1 | All rates of a session come from the system that the policy names, with one `source_id` | Refused |
| X2 | They have the same time of observation and of publication | Refused |
| X3 | They were observed on the fixing day, at the fixing time, give or take the window | Refused |
| X4 | Published more than `late_after_hours` after the fixing | Shown |
| X5 | The policy states the type of the rates. The files do not say it, so Atlas repeats the statement and cannot check it | |
| X6 | Every rate is quoted for one unit of the quote base. Another cross is formed only through it | Refused |
| X7 | On a session without a fixing, the policy decides: refuse, or carry the previous one | See below |
| X8 | The opening rates are those of the previous close, under the policy that applied then | See below |
| X9 | A currency needs a rate at a close only if the book has an amount in it that is translated at that close. The base currency is exactly 1 | Refused, with the currency named |
| X10 | The first session of method 3 needs a policy that applied at its opening | Refused |

**The value of a currency.** With `r(c,t)` units of `c` for one unit of the quote base, and `r` of the quote base itself being 1:

`x(c,t) = r(base,t) / r(c,t)`

This is one division with 42 digits, half to even, as in methods 1 and 2. Everything after it is exact.

## How a set names its policies

The manifest pins both files with their checksums. They are the same file unless the policy changed between the closes.

```json
"fx_policy": {
  "opening": { "file": "fx-policy.json", "sha256": "…" },
  "closing": { "file": "fx-policy.json", "sha256": "…" }
}
```

| Check when a set arrives | Otherwise |
|---|---|
| Both are registered for this book | `FX_POLICY_NOT_REGISTERED` |
| The closing one applies to the closing session, going by what was recorded at the cutoff | `FX_POLICY_NOT_CURRENT` |
| The opening one is that of the previous close. If that close had none, it is the one that applied on that day | `FX_POLICY_NOT_CURRENT` |

Methods 1 and 2 refuse a manifest with this field, as they always did. `register-fx-policy` refuses as long as no released method uses it, because a policy without effect would mislead.

## A day without a fixing

The **fixing day** of a session is the session itself or, if the fixing calendar is closed, the last open day before it. Saturdays and Sundays are closed.

| Situation | `REFUSE` | `CARRY_PREVIOUS` |
|---|---|---|
| Fixing calendar open, rate there | Used | Used |
| Fixing calendar open, rate missing | Refused | **Refused.** A missing rate is never carried |
| Closed, previous fixing at most `max_carry_days` old | Refused | Used and marked |
| Closed, previous fixing older | Refused | Refused |
| Session outside the fixing calendar | Refused | Refused |

In the file, a carried rate has the session in `session_date` and keeps its true time in `observed_at`. A rate with a new time of observation is a new rate, so nobody can hide that it is old. The report names each carried rate, its day and its age.

A carried rate does not change the status of the data or of the risk. It is pointed out to the reviewer, as a large flow is.

## Worked examples

All amounts come from a calculation that was written for this page and shares no code with Atlas.

### A. One foreign currency: nothing changes

The [worked close](../01-product.md#4-worked-close-with-historical-observations) of 3 January 2025 has dollars only.

| | Method 2 | Method 3 |
|---|---|---|
| Opening, closing | £27,691.24, £28,485.16 | The same |
| Flows | £805.84 | The same |
| Market, execution, fees, currency | −39.49, +10.96, −0.81, +17.42 | The same |
| P&L | **−£11.91** | **−£11.91** |

This holds for every book that method 2 can calculate, because `Σ a · x` and `(Σ a) · x` are equal without rounding.

### B. Three currencies

£5,000, $10,000 and €1,000 in cash from 2 to 3 January 2025, with no activity. The rates are those of the worked close.

| | Opening | Closing | Currency effect |
|---|---|---|---|
| £5,000 | 5,000.00 | 5,000.00 | 0.00 |
| $10,000 | 10,000 × 0.83118 / 1.0321 = 8,053.29 | 10,000 × 0.82993 / 1.0299 = 8,058.36 | 5.07 |
| €1,000 | 1,000 × 0.83118 = 831.18 | 1,000 × 0.82993 = 829.93 | −1.25 |
| **Book** | **£13,884.47** | **£13,888.29** | **£3.82** |

The dollar rose against the pound and the euro fell. One line for both would hide that, so the report lists the effect for each currency.

### C. Easter Monday

New York trades on 21 April 2025 and the ECB publishes nothing. The book has $10,000 and 100 shares. All prices and rates are invented: €1 is $1.10 and £0.85 on Thursday 17 April, and $1.12 and £0.855 on Tuesday 22 April. The share goes from $200 to $202 on Monday and stays there.

| | Thursday to Monday | Monday to Tuesday |
|---|---|---|
| Opening | £23,181.82 | £23,336.36 |
| Closing | £23,336.36 | £23,054.46 |
| Market | +154.55 | 0.00 |
| Currency | **0.00** | **−281.90** |
| P&L | **+£154.55** | **−£281.90** |

Monday uses the rate of Thursday, four days old. Its currency effect is zero because nobody fixed a rate, not because nothing moved. Tuesday shows the move of both days. With `REFUSE` there would be no report for Monday, and Tuesday could not open from it.

### D. Another source for the rates

A book has $100,000. On the day of the change the old source says £0.8000 for a dollar and the new one £0.8010. At the next close the new source says £0.8050. The rates are invented.

| | Opens at the old close (the rule) | Opens at the new source |
|---|---|---|
| Opening | £80,000.00 | £80,100.00 |
| Closing | £80,500.00 | £80,500.00 |
| Currency | £500.00 | £400.00 |
| Previous closing value | £80,000.00 | £80,000.00, so **£100.00 appears from nowhere** |

The opening stays at the previous close. £100 of the currency effect then comes from the change and not from the market. The report says that the policy changed between the two closes. It cannot state the amount, because the files hold only one source for each close. A new version that only prolongs the fixing calendar is not reported as a change.

### E. A currency that arrives during the session

A book has £1,000 and receives a deposit of €100. No rate for the euro is needed at the opening. At the close €100 is £82.99, the net flow is £82.99 and the P&L is £0.00.

### F. Refused

| Files | Reason |
|---|---|
| Dollar rate fixed at 08:00 and sterling at 14:15 | X2 |
| Both fixed at 08:00 | X3 |
| No rate for Tuesday, rate of Monday sent instead | X7. Tuesday is open, so the rate is missing |
| Rate of Thursday with `observed_at` on Easter Monday | X3. There was no fixing on that day |
| Rates from another system than the policy names | X1 |
| Money in Swiss francs and no rate for them | X9 |

## Compared with method 2

| | Method 2 | Method 3 |
|---|---|---|
| Time of the fixing | Any, if it is the same at both closes | The one in the policy, within the window |
| Name of the source | Any | The one in the policy |
| Day without a fixing | Refused | As the policy says |
| Price 50 times above or below the previous close | Accepted | [Refused](06-currencies.md#rules) |
| Amounts for the same accepted files | | Identical |

Method 3 therefore refuses some files that method 2 accepts. Amounts never differ for files that both accept.

## What this does not decide

- **Exchange calendars** come with their own rules. Until then method 3 stays unavailable.
- **What a conversion costs.** It is compared with the closing rate of the policy, but no policy says which rate a bank should have given. Cash, shares in pounds and conversions are in [Currencies](06-currencies.md#cash-and-conversions).
- **Names of the report fields.** They are fixed when method 3 is released, and not before.
- **Downloaded ECB rates** are not put into a set automatically. Their publication time is unknown, and only the time of the download can be proven.
- **Whether a rate is right.** A policy says where it has to come from. A wrong number from the right source passes.
- **Suitability.** ECB rates are fixed hours before New York closes and are published for information only. A firm decides whether it accepts that.
