# Research

Read on 31 December 2026. "Published" means the provider says so on a public page, which is not independent proof. Nothing here is knowledge of internal systems. Atlas proposals are in the last column only.

## Comparable platforms

| Platform | Published | Not known | Atlas proposal |
|---|---|---|---|
| [Bloomberg PORT](https://professional.bloomberg.com/institutions/pension-funds/) | Attribution, VaR and scenario analysis for portfolios. [Teaching material](https://assets.bbhub.io/professional/sites/10/David-Allen-WP.pdf) shows VaR by sector and security, and attribution into allocation and selection. A [library of scenarios](https://www.bloomberg.com/professional/insights/markets/navigating-market-turbulence-via-port/) | Models in detail | Named, versioned scenarios. Attribution by sector waits for benchmark weights |
| [Bloomberg AIM](https://professional.bloomberg.com/products/trading/order-management-system/aim/) | Orders, compliance, investment book of record, reconciliation | Data model | Keep the check of the book apart from trading. No order management |
| [Goldman Sachs Marquee](https://developer.gs.com/discover/products/marquee-api-developer/) | [Equity risk and performance](https://marquee.gs.com/welcome/products/data-risk-analytics/equity-risk-analytics) by API and web, portfolio upload by either way | Calculation internals | One API for page and programs |
| [J.P. Morgan Risk as a Service](https://www.jpmorgan.com/markets/risk-as-a-service) | Hosted sensitivities, P&L and scenarios per portfolio, position or trade, by web or REST | Pricing, methods | Results at every level lead back to inputs |
| [BlackRock Aladdin](https://www.blackrock.com/aladdin) | Portfolio, risk, trading and operations on shared data. [Accounting](https://www.blackrock.com/aladdin/platforms/products/aladdin-accounting) joins several books of record | Architecture | Investment and accounting views may differ legitimately, so the basis is always named |
| [Morgan Stanley Matrix](https://www.morganstanley.com/matrixinfo/assets/pdf/Morgan_Stanley_Prime_Brokerage_Matrix_Brochure.pdf) | An undated prime brokerage brochure with screenshots from 2011 to 2013: dashboards, trade breaks by settlement date and age, cash and margin, what-if risk with the bank's own models, corporate action notices, scheduled reports, and figures in single or base currency | What it offers today | Breaks grouped by age and cause, and each figure in local and base currency. No margin, dealing or cash movements |
| [Duco](https://www.waterstechnology.com/node/7952458) | Matching with tolerances, preparation of data, assignment of exceptions and audit trail, without code | Matching methods | Mapping previews and named causes. No tolerance on units or cash |

The common pattern is one set of data, many views, and a trail from figure to source. The breadth of these products is not a target.

## Standards

| Source | Relevant content | Use |
|---|---|---|
| [GIPS 2020](https://www.gipsstandards.org/wp-content/uploads/2021/02/2020_gips_standards_asset_owners.pdf) | Time-weighted return needs valuation at least monthly and at each large flow, whose size is defined beforehand. Daily flows for money-weighted return | Daily linking, threshold set in advance. No claim of compliance |
| [Basel MAR32](https://www.bis.org/committees/bcbs/basel-framework/standard/mar/32/inforce/2023-01-01/published/2020-03-27) and [MAR](https://www.bis.org/committees/bcbs/basel-framework/standard/mar?allChapters=true) | Expected Shortfall at 97.5%, backtesting over 250 days | Default levels and the count of exceptions. These rules are for banks, not for this product |

## Data providers

| Provider | Finding |
|---|---|
| [ECB reference rates](https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html) | Taken around 14:10 CET, published around 16:00 CET on working days except TARGET closing days. For information. Use for transactions is discouraged |
| [ECB terms](https://www.ecb.europa.eu/services/using-our-site/disclaimer/html/index.en.html) | Free use with the ECB named as source, and changes stated |
| [ECB data API](https://data.ecb.europa.eu/help/api/data) | Asked on 1 January 2027: CSV, both currencies in one request. A closing day gives status 200 without content. `includeHistory` gave the same bytes as without it. No time of publication. The help pages did not answer that day |
| [Trading 212 API](https://docs.trading212.com/api.md) | Beta. Invest and Stocks ISA accounts. Reports are requested, then downloaded, with one request per 30 seconds. Can include orders, dividends, interest and transactions. **CSV columns and longest period are not documented** |
| [Interactive Brokers Flex](https://www.interactivebrokers.com/docs/web-api/web-api-v-1-0-documentation/flex-web-service) | Token and query ID, then download in two steps. CSV or XML by the user's own template. The page refused our reader, so details come from search results |
| [EODHD](https://eodhd.com/financial-apis/api-for-historical-data-and-volumes/) | Returns raw close and adjusted close. London has the suffix `LSE`. The page does not say whether prices are in pence. [Personal plans](https://eodhd.com/pricing) from £19.99 a month. A [commercial page](https://eodhd.com/commercial-pricing) showed $499 a month for internal use, while another source says prices are individual |
| [Tiingo](https://www.tiingo.com/about/pricing) | $30 a month for a person, $50 for internal business use. Data may not be shown to others without another agreement |

A provider's adjusted history changes later. EODHD says that adjusted closes are recomputed and not stored. This is why Atlas keeps raw prices only.

## Hosting

| Topic | Finding |
|---|---|
| [Container contract](https://docs.cloud.google.com/run/docs/container-contract) | Listen on `0.0.0.0` and `PORT`. TLS ends before the container. Files are kept in memory. 10 seconds between SIGTERM and SIGKILL. Up to 4 minutes to start |
| [Billing](https://docs.cloud.google.com/run/docs/configuring/billing-settings) | Work between requests needs instance-based billing |
| [Limits](https://docs.cloud.google.com/run/quotas) | 32 MiB per HTTP/1 request |
| [Affinity](https://docs.cloud.google.com/run/docs/configuring/session-affinity) | Best effort only |
| [Worker pools](https://docs.cloud.google.com/run/docs/release-notes) | Generally available since 14 April 2026. No automatic scaling |
| [Cloud SQL settings](https://docs.cloud.google.com/sql/docs/postgres/instance-settings) | Shared-core machines are for test and development and outside the service agreement |
| [Cloud SQL from Cloud Run](https://docs.cloud.google.com/sql/docs/postgres/connect-run) | Java connector recommended, with lazy refresh. Small machines [default](https://docs.cloud.google.com/sql/docs/postgres/flags) to 25 or 50 connections |
| [Federation](https://docs.cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines) | Restrict by condition, and use numeric IDs |
| Prices | [Cloud Run](https://cloud.google.com/run/pricing), [Cloud SQL](https://cloud.google.com/sql/pricing), [Artifact Registry](https://cloud.google.com/artifact-registry/pricing), [Secret Manager](https://cloud.google.com/secret-manager/pricing), [Scheduler](https://cloud.google.com/scheduler/pricing) |

## Browser libraries

[TanStack Table](https://github.com/tanstack/table) is MIT licensed and brings no markup. [AG Grid](https://www.ag-grid.com/license-pricing/) has a free edition and a commercial one at $999 per developer, and [grouping and aggregation](https://www.ag-grid.com/javascript-data-grid/community-vs-enterprise.md) are in the latter.
