# Public evidence and boundaries

These sources support a product direction. No claim is made about private systems, current vacancies, use of this design by a firm or verified customer demand.

| Evidence | Engineering implication for Atlas |
|---|---|
| [Bloomberg PORT](https://professional.bloomberg.com/products/bloomberg-terminal/portfolio-analytics/) describes portfolio exposure, attribution and stress analysis. | Let an analyst drill into security contributions and scenario changes. Daily accounting P&L explanation is narrower than benchmark performance attribution. |
| [J.P. Morgan Risk as a Service](https://www.jpmorgan.com/markets/risk-as-a-service) describes risk monitoring and P&L drivers. | Make changes explainable on a pinned book. This release uses end-of-day inputs. |
| [Goldman Sachs Marquee](https://www.goldmansachs.com/careers/blog/possibilities-marquee-a) connects institutional clients to market data and analytics. | Serve the same versioned result to API and desktop users. |
| [Morgan Stanley Prime Brokerage Matrix brochure](https://www.morganstanley.com/matrixinfo/assets/pdf/Morgan_Stanley_Prime_Brokerage_Matrix_Brochure.pdf) describes trade breaks, positions and what-if tools. | Include an exception investigation workflow. Historical product evidence only. |
| [JPMorgan Lead Software Engineer, Risk Tech](https://jpmc.fa.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1001/job/210814309) names Java, React and a platform serving risk managers. | Own the calculation contract and the analyst-facing workflow. |
| [Goldman Sachs London VP Software Engineering](https://higher.gs.com/roles/186815) covers design through testing, user acceptance and maintenance. | Deliver an operator runbook, recovery exercise and pilot acceptance record. This is an engineering role example, not a risk-team posting. |

## Historical inputs

[Apple daily prices in USD](https://www.kurzy.cz/akcie/apple-inc-AAPL/202501) show 243.85 and 243.36 for 2 and 3 January 2025. ECB reference rates per EUR from the EU Official Journal for [2 January](https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=OJ%3AC_202500010) and [3 January](https://eur-lex.europa.eu/eli/C/2025/11/oj/eng) supply USD 1.0321 and 1.0299, GBP 0.83118 and 0.82993. These reference fixes and US closing prices have different observation times. This is a retrospective example, not evidence of data availability at a particular cutoff. All positions, trades, limits and independent statements are invented for testing. No vendor feed is included.

Candidate connectors after the file pilot: [ECB exchange rates](https://data.ecb.europa.eu/data/datasets/EXR) and [Alpha Vantage raw daily series](https://www.alphavantage.co/documentation/). Verify instrument coverage, historical depth, usage rights, timestamps and fees before selecting a source.
