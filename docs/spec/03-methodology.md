# Financial calculation methodology

Method 1 is the contract in [`01-product.md`](../01-product.md#4-worked-close-with-historical-observations) and does not change. This document defines what later methods add.

## Shared rules

- **Numbers.** Accounting figures use exact decimal addition and multiplication. Division keeps 42 digits, half to even. Rounding happens for display only.
- **Statistics.** Volatility, correlation, VaR and similar use IEEE double precision, because their inputs are estimates. They are shown to at most four significant digits. Two implementations must agree to a relative 1e-9.
- **Sign.** A gain is positive. VaR and Expected Shortfall are stated as positive losses.
- **Rates.** `x(c,t)` is the value of one unit of currency `c` in the base currency at close `t`. For the base currency it is exactly 1.
- **Validation.** Every formula is implemented in Java and separately in `model-validation`, and checked against a hand-worked case in this document.
- **Refusal.** A figure without enough data is replaced by its reason.

## What the residual check proves

For every input, the drivers of method 1 add up to the P&L by algebra, because closing value is built from the same terms. The residual therefore catches a programming error and nothing else. A wrong price, a missing trade or a fee booked as a withdrawal leaves it at zero. Only the comparison with an external P&L can find those. The interface calls it "arithmetic check" and does not present it as evidence. Reports of method 2 name it `arithmetic_check_gbp` instead of `residual_gbp`.

## Fees, taxes and interest

**Method 2.** Method 1 plus two drivers. An entry has a signed amount `a`, its effect on cash.

| Figure | Formula |
|---|---|
| Fees | (Σ a of fees − Σ trade fees) · x₁ |
| Taxes | Σ a of taxes · x₁ |
| Interest | Σ a of interest · x₁ |
| Contribution of an instrument | As in method 1, plus `a` of each fee and tax that names it |

**Worked example.** The fabricated example plus a custody fee of USD 5.00. The closing rate is 0.82993 / 1.0299.

| | As a withdrawal | As a fee |
|---|---|---|
| Closing value | £28,481.13 | £28,481.13 |
| Net flows | £801.81 | £805.84 |
| Fees | −£0.81 | −£4.84 |
| P&L | −£11.91 | **−£15.94** |

Both close at the same value. Only the fee shows the cost of £4.03. Neither the arithmetic check nor the statement can tell the two apart, so a large flow is pointed out to the reviewer.

**Limits.** Flows are compared with the threshold one by one, so several smaller ones are not pointed out. A fee booked as a small flow stays unnoticed, unless an external P&L is supplied.

## Several currencies

**Built** as a draft of method 3, without conversions. Files can hold shares in dollars and pounds, and cash in dollars.

**Purpose.** Explain the result of a book with securities and cash in several currencies.

For currency `c`, let `V(c,t)` be cash plus securities in `c`, `F` flows, `M` market, `E` execution, `I` income, `T` taxes, `C` fees and `K` the net amount received from conversions.

| Figure | Formula |
|---|---|
| Book value | Σ V(c,t) · x(c,t) |
| Net flows | Σ F(c) · x(c,1) |
| Economic P&L | V₁ − V₀ − net flows |
| Market, execution, income, taxes, fees | Σ M(c) · x(c,1), and likewise |
| Currency | Σ V(c,0) · (x(c,1) − x(c,0)) |
| Conversion | Σ K(c) · x(c,1) |

A security traded in USD but settled in GBP is a USD trade plus a conversion: `K(USD)` is the USD cost received and `K(GBP)` the sterling paid. No other special case is needed. With one foreign currency and no conversion, this is method 1.

**Inputs.** Ledger by currency, raw closes, one coherent set of rates per close, currency and quotation unit of each listing.

**Worked example.** Base GBP. USD is worth 0.80 at the opening and 0.81 at the close.

| | Opening | Activity | Closing |
|---|---|---|---|
| GBP cash | 5,000 | deposit 500, convert 1,610, conversion fee 2 | 3,888 |
| USD cash | 2,000 | receives 2,000, buys 5 at 197, fee 1 | 3,014 |
| London share | 1,000 at 250p | | 1,000 at 255p |
| US share | 10 at $200 | buys 5 | 15 at $198 |

| Step | Result |
|---|---|
| Opening | 5,000 + 1,000 × 2.50 + (2,000 + 10 × 200) × 0.80 = £10,700.00 |
| Closing | 3,888 + 1,000 × 2.55 + (3,014 + 15 × 198) × 0.81 = £11,285.04 |
| P&L | 11,285.04 − 10,700.00 − 500.00 = **£85.04** |
| Market | 1,000 × 0.05 + 10 × (198 − 200) × 0.81 = 33.80 |
| Execution | 5 × (198 − 197) × 0.81 = 4.05 |
| Fees | −(2 + 1 × 0.81) = −2.81 |
| Currency | 4,000 × (0.81 − 0.80) = 40.00 |
| Conversion | 2,000 × 0.81 − 1,610 = 10.00 |
| Sum | 33.80 + 4.05 − 2.81 + 40.00 + 10.00 = **85.04** |

**Edge cases.** A currency that first appears during the session needs an opening rate only if its opening value is not zero. A pence price must be divided by 100 before use, or the London holding is 100 times too large.

**Limits.** The interaction of price and currency falls to the local drivers, as in method 1. Flows are translated at the closing rate, not at the time of day.

## Dividends

**Purpose.** On the ex-date the price falls by roughly the dividend. Recording income only when cash arrives shows a loss, then weeks later a gain.

| Date | Entry |
|---|---|
| Ex-date | Receivable = units held at the previous close × gross amount per share. Income is gross, tax is expected withholding |
| Between | The receivable is part of the book value in its pay currency and is revalued |
| Pay date | Cash replaces the receivable. Any difference is income or tax of that day and is listed |

**Example.** 100 shares, $0.26 gross, 15% withholding: income +$26.00, tax −$3.90, receivable $22.10. If the price falls by exactly $0.26, the session's P&L is −26.00 + 26.00 − 3.90 = **−$3.90**.

**Reconciliation.** A custodian that reports cash without receivables is compared with cash only. Receivables are listed beside it and compared if the custodian supplies them.

**Limits.** Withholding rates come from the source or the book's settings. Atlas does not derive treaty rates.

## Splits

Units × ratio, opening price ÷ ratio, value unchanged. 100 at $200 becomes 400 at $50. If the closing price is $50.50, P&L is 400 × 50.50 − 20,000 = **$200**. Applying the split to units while using split-adjusted history for the opening price would show a $15,200 gain that does not exist. A fraction paid in cash is a sale at the stated price.

## Exposure

Share of book value by currency, sector, country, issuer and instrument, cash included. `Σ value of group / book value`.

- In the example above, USD is (3,014 + 2,970) × 0.81 / 11,285.04 = **42.95%** and GBP 57.05%.
- The basis is the listing currency, and says so. A London share that earns in dollars is still GBP here.
- An unclassified instrument appears as "Unclassified" and is never left out. Groups always add up to 100% before rounding.
- Issuer concentration uses the issuer in the instrument master, so two share classes count together. The single-name limit of method 1 does not do this.
- An ETF is one instrument. Look-through is not supported.

## Performance

### Daily and time-weighted return

**Purpose.** Measure the manager, not the timing of deposits.

Daily return `r = P&L / (V₀ + w · F)`. Linked return `Π(1 + r) − 1`. The book's policy fixes `w`: 0 treats flows as arriving at the close, 1 at the open. The default is 0, because flows are translated at the closing rate.

- Worked close of 3 January 2025: −11.9138 / 27,691.2356 = **−0.0430%** with `w = 0`, and −0.0418% with `w = 1`.
- Returns of 1.0%, −2.0%, 1.5%, 0.5% and −1.0% link to **−0.0426%**. Adding them gives 0.0%, which is wrong.

**Edge cases.** No return if `V₀ + wF ≤ 0`. A missing session breaks the chain: the result is shown up to the gap, and no return is invented across it. Annualise only periods of at least one year: `(1 + R)^(365/days) − 1`.

**Limits.** With a large flow during the day, `w` changes the answer. Such days are marked. Atlas does not claim GIPS compliance, which is a matter for a firm and not a tool.

### Money-weighted return

The rate that makes the discounted flows equal the final value, on actual/365. £1,000 on day 0, £500 on day 182 and £1,600 on day 365 give **8.03%**. Solved by bisection between −99.99% and 1,000%. If the flows change sign more than once there may be several answers, and none is shown.

### Benchmark

Excess return is arithmetic, `R − B`, over identical dates, in the same currency and on the same basis (price or total return). For the five returns above and a benchmark of 0.8%, −1.5%, 1.0%, 0.4%, −1.2% (−0.5262%), excess is **0.4835** percentage points. A benchmark needs a licence, a basis and a currency before it can be configured.

Sector attribution (Brinson) needs benchmark weights by sector. It is deferred until a licensed source of them exists.

## Risk

Every measure below states its window, number of observations, weights and data gaps. Two different series are never mixed:

| Series | Answers | Used for |
|---|---|---|
| Realised | What happened to this book, with its changing positions | Drawdown, realised volatility, tracking |
| Pro forma | What today's holdings would have done over past market moves | Covariance, VaR, contributions |

### Volatility, variance, covariance, correlation, beta

Sample statistics (divide by n − 1) of daily returns. Annualised volatility is the daily figure × √252. At least 60 common observations are needed, and 252 for a headline.

With the five portfolio and benchmark returns above, for arithmetic only: standard deviation **1.4577%**, variance 0.0002125, covariance 0.0001675, correlation **0.9853**, beta **1.2316**.

**Limits.** √252 assumes returns are uncorrelated over time. Correlations over different trading hours are too low: a London and a New York close on one date are hours apart. Pairs from different calendars carry this warning. Only dates on which both traded are used, and none is filled in.

### Maximum drawdown

Largest fall from an earlier peak of the linked return index. The index of the example goes 1.0000, 1.0100, 0.9898, 1.0046, 1.0097, 0.9996, so the drawdown is **−2.00%**, from day 1 to day 2. It uses the return index and not book value, so a withdrawal is not a loss.

### Risk contributions

For weights `w` and covariance `Σ`: `σ = √(wᵀΣw)`, marginal `(Σw)ᵢ / σ`, component `wᵢ · marginalᵢ`. Components add up to `σ`.

Weights 60% and 40%, volatilities 20% and 10%, correlation 0.3: σ is **13.7405%**, components 11.5280 and 2.2124 points, or 83.9% and 16.1%. Cash has weight and, in its own currency, no volatility. Currency is its own factor.

### Historical VaR and Expected Shortfall

**Purpose.** A loss level that past moves would have exceeded on a given share of days, and the average loss beyond it.

- Reprice the current holdings with each of the last `n` joint one-day moves of price and currency. Losses `L = −P&L`, sorted ascending.
- VaR at α is the loss at position `⌈αn⌉`. No interpolation.
- Expected Shortfall is the mean of the worst `(1 − α)n` losses, taking part of the VaR observation if that number is not whole.
- Defaults: one day, 99% VaR and 97.5% ES, window 500 days.

**Example.** Losses −120, −80, −40, −10, 5, 20, 45, 70, 110, 200, α = 85%, for arithmetic only. VaR is the 9th, **110**. The tail is 1.5 observations: (200 + 0.5 × 110) / 1.5 = **170**.

**Minimum data.** 250 joint observations. An instrument with a shorter history makes the figure unavailable. A proxy may be assigned by a person, is named beside the result and is part of the method inputs.

**Validation.** Count the days on which the realised loss exceeded the previous day's VaR, over 250 days. For 99%, about 2.5 are expected. The count is published with the figure, using P&L without fees and new trades where available.

**Limits.** Says nothing about losses larger than those in the window. No √time scaling to longer horizons. Shown beside the deterministic stress and never instead of it.

### Scenarios

| Kind | Definition |
|---|---|
| Hypothetical | A named, versioned set of shocks by currency, sector or instrument. Method 1's equity and USD shock is one |
| Historical | Joint moves between two dates applied to today's holdings. Instruments without a price then are listed, not dropped |

Prices are shocked first at the baseline rate, then currency on the shocked book, as in method 1.

## Splitting a valuation gap

If the external party supplies its own marks and rates, on matched units: `gap = Σ q(P − P′)x + V′(x − x′)`, with its figures primed.

110 shares at $243.36 against $243.10, cash $8,579, rates 0.829930/1.0299 against 0.8052: the gap is £28,485.16 − £28,439.66 = **£45.49**, of which price £23.05 and currency £22.45. Rounded parts can miss the total by a penny.

## Requirements per calculation

| Calculation | Needs | Not before |
|---|---|---|
| Several currencies | Instrument currency and unit, FX policy | Stage I |
| Dividends, splits | Dated corporate actions | Stage G |
| Exposure by sector or country | Classified instruments | Instrument master |
| Linked return | Unbroken chain of sessions | 2 sessions |
| Benchmark | Licensed series | A licence |
| Volatility, drawdown | 60 returns | 60 sessions |
| VaR, ES, contributions | 250 joint price and FX moves | Price history |

Each automated acceptance test must reproduce the worked example here, then agree with the second implementation on generated cases, including those that must be refused.
