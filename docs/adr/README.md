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
