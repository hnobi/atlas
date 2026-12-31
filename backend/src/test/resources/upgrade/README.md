# Databases of earlier releases

`v9-stored-runs.sql` was written by the unchanged build of commit `a8f3fac`, whose schema ends at migration V9. `MethodIT` upgrades it and expects every run to give the same bytes. **Never edit or regenerate it.** It is evidence of what that build did. A later release adds its own file beside it.

It holds fabricated data from `example/`:

| Book | Session | Runs |
|---|---|---|
| Training mandate | 3 January 2025 | Published with a breach, then a blocked and an invalid correction |
| Training mandate | 6 January 2025 | Ready and clear |
| Clear mandate, limit 80% | 3 and 6 January 2025 | Ready and clear, and one still queued |
| Full mandate | 3 January 2025 | Blocked by a valuation difference |

`v9-stored-runs.sql` was made by calling that build's own services for import, calculation, submission, approval and publication on an empty PostgreSQL 17, and saved with `pg_dump --inserts --no-owner --no-privileges`. Lines starting with `\restrict` and `\unrestrict` were removed, because only `psql` understands them.

## Method 2

`v11-stored-runs.sql` was written by the build that released calculation method 2, whose schema ends at migration V11. It keeps method 2 fixed, as the first file does for method 1. **Never edit or regenerate it.** It holds the Training mandate with fabricated data:

| Session | Method | Runs |
|---|---|---|
| 3 January 2025 | 1 | Published with a breach |
| 3 January 2025 | 2 | Published with a fee, a tax, interest and a large withdrawal, then an invalid and a blocked revision, then one whose external valuation comes from the source of the prices |
| 6 January 2025 | 1 and 2 | Ready, then blocked because the session before it changed |

It was made through the HTTP interface and command line on an empty PostgreSQL 17, and saved in the same way.
