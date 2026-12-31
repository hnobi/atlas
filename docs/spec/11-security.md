# Authentication and security

## Already right

Tokens stay on the server, session cookies are HTTP-only, mutations need a CSRF token, grants are read on every request, a book without a grant looks absent, the approver must be a second person, and errors and logs carry no input values. Development sign-in over HTTP is accepted only from localhost.

## Sign-in

- Any OpenID Connect provider with discovery. A firm brings its own. The test environment uses Google.
- The identity is issuer plus subject. Today only the subject is stored, which is ambiguous once the provider changes.
- `name` and `email` are read for display only. Decisions keep the subject. Google's subject is a long number, so pages would otherwise be unreadable.
- Signing in gives no access. An administrator grants roles on books.
- Session: 30 minutes idle and 12 hours at most, renewed ID at sign-in. Signing out ends the Atlas session.
- Multi-factor sign-in is the provider's task and a condition for the operational environment.

Development sign-in must be impossible in a hosted environment. `ATLAS_ENVIRONMENT` is `local`, `demo`, `test` or `operational`. Outside `local`, start-up fails if the issuer is HTTP or on this machine, or if the client secret is a development one. An `operational` start also fails if the database holds the sample organisation, which is recognised by its name.

## Roles

| Action | Operations | Analyst | Reviewer | Portfolio manager | Administrator |
|---|---|---|---|---|---|
| Read runs | Yes | Yes | Yes | No | No |
| Read published reports and analytics | Yes | Yes | Yes | Yes | No |
| Upload, map, confirm a session | Yes | | | | |
| Calculate, investigate, submit | | Yes | | | |
| Approve, reject, publish | | | Yes | | |
| Propose rules and sources | | | | | Yes |
| Confirm rules and sources | | | | | A second administrator |
| Grant and revoke | | | | | Yes, never to themselves |

The administrator belongs to an organisation, not to a book, and sees no financial figures. The first one is created on the command line.

## Separation of duties

| Control | Rule |
|---|---|
| Run | Whoever calculated or ever submitted it cannot approve it. Built |
| Import | Whoever confirmed a session's files is shown to the reviewer. The policy may forbid that they approve |
| Limits, FX policy, sources, mappings, instruments | Proposed by one person, confirmed by another |
| Grants | Recorded in `admin_event`, with who and why |

## Isolation

Every query starts from a book the person has a grant for, and foreign keys include the organisation. For real records of different firms, use a separate deployment and database per firm. Row-level security inside one database is reconsidered only if many small organisations must share it. The demonstration never shares a project, database, secret or service account with real data.

## Files

| Threat | Control |
|---|---|
| Oversized or endless input | Limits per file, set and row count. Built, plus a limit per person and hour |
| Spreadsheet bombs, macros | CSV only at first. If XLSX is added: values only, no macros, formulas, links or external entities, limits after unpacking |
| Formula injection on export | Text that starts like a formula is escaped. Built for the problem list, needed for every export |
| Path tricks | Plain names only. Built |
| Content in logs | Only codes and positions. Built |
| Harmful files | Never executed or served back as pages. Originals are downloaded as attachments |

## Data protection

| Topic | Rule |
|---|---|
| Transport and storage | HTTPS only. Google's default encryption at rest. Customer-managed keys only if a firm requires them |
| Secrets | Secret Manager, one service account per workload, read access per secret |
| Backups | As sensitive as the database. Separate access, tested restores |
| Report downloads | Checked on each request and recorded. No public or signed links |
| Audit | Append-only record of sign-ins, grants, reads of whole reports, decisions and changes to rules. Needs a page for administrators |
| Redaction | Support access and bug reports use IDs and trace IDs |
| Retention | Agreed per organisation before loading |
| Headers | Hosted environments send HSTS for one year, without subdomains. The present content policy stays, so new libraries must work without inline styles or scripts |

## Before real records are accepted online

1. Restricted database role in use, and history protected from the application.
2. A named owner for the data, retention and incident response.
3. Restore tested, with the time it took.
4. Access review and revocation tested.
5. An outside review of sign-in, access control and uploads.
6. Written permission from the owner of the records.

Until all six are met, hosted environments accept fabricated data only, and the upload page says so.
