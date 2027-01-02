# Architecture decision records

Why Atlas is built the way it is, and what each choice costs. They were written down on 2026-12-30, when the build was finished.

| Record | Decision |
|---|---|
| [0001](0001-exact-decimals.md) | Calculate exactly and round only for display |
| [0002](0002-data-and-risk-status.md) | Keep trust in the data apart from risk |
| [0003](0003-append-only-revisions.md) | Never change a stored input or result |
| [0004](0004-rules-registered-apart.md) | Register rules apart from the data they judge |
| [0005](0005-postgresql-job-leases.md) | Run jobs from PostgreSQL with leases |
| [0006](0006-one-application.md) | One application with strict package boundaries |
| [0007](0007-independent-reference.md) | Check the calculation with a second implementation |
| [0008](0008-methods.md) | Give each run the version of the rules that judged it |
| [0010](0010-declared-independence.md) | Judge independence by origin, per fact |
| [0011](0011-currency-tables.md) | Calculate per currency with one coherent rate table |
| [0012](0012-one-cloud-run-instance.md) | Host one Cloud Run instance with its worker inside |
| [0014](0014-knowledge-and-ingestion-time.md) | Show knowledge time and ingestion time apart |
| [0015](0015-method-by-session.md) | Let a book use a new method from a session on |
| [0016](0016-trust-only-the-scheme.md) | Trust the proxy for the scheme only |
| [0017](0017-rights-after-every-migration.md) | Give the server its own account, with rights set after every migration |
| [0018](0018-stop-at-known-vulnerabilities.md) | Stop a build at a serious known vulnerability, and let exceptions end |
| [0019](0019-private-database-address.md) | Reach the hosted database at a private address, and wait for it |
| [0020](0020-release-in-steps.md) | Release in steps, with a script that people and the pipeline share |
| [0021](0021-session-workspace.md) | Collect files in a draft, and import only what was checked |
| [0022](0022-generated-manifest.md) | Keep apart what Atlas saw, what the source stated and what was decided |
| [0023](0023-mappings.md) | Read other layouts with mappings that are data |
| [0024](0024-ecb-rates.md) | Download reference rates and keep every version |
| [0025](0025-instruments.md) | Look instruments up by their names on a date |
| [0026](0026-fx-policy.md) | Let the firm decide which exchange rate counts |
| [0027](0027-price-unit-in-the-row.md) | Let the price row say what its number counts |
| [0028](0028-conversions-with-two-amounts.md) | Record a conversion with two amounts and no rate |

The following were written on 2026-12-31 and are **proposed**. Nothing in them is built.

| Record | Decision |
|---|---|
| [0009](0009-canonical-set.md) | Keep one canonical set between sources and calculation |
| [0013](0013-own-grid-and-charts.md) | Use a headless table library and draw charts as SVG |
