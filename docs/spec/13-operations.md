# Observability and operations

## Signals

Atlas already works out incidents from the database, sends alerts without names or figures, and reports queue and latency with `atlas status`. What is missing is something that watches from outside, and a way to see it without a shell.

| Signal | Source | Alert when |
|---|---|---|
| Service answers | Outside check on `/health/ready`. Not for a service that stops when idle, because each check would wake it | 2 failures in 5 minutes |
| Schedule alive | `schedule_check` | No check for 5 minutes |
| Missing or late input | Incident | At the deadline |
| Missing rate | Incident `RATE_MISSING`. Built | 2 hours before the deadline |
| Unknown instrument in an open session | Incident `INSTRUMENT_UNKNOWN`. Built | On noticing |
| Rate changed after a run used it | Incident `RATE_REPLACED`. Built | On noticing |
| Stale or missing price | Market data store | 2 hours before the deadline |
| Provider failing | Source state | 5 failures in a row |
| Refused rows and sets | Workspace, incident | Any refused scheduled set |
| Unresolved difference | Incident `RUN_BLOCKED` | On opening |
| Valuation gap | Finding | On opening |
| Calculation time | `computed_at − recorded_at` | Above 15 minutes. Built |
| Lease recovered | `attempts > 1` | More than 3 a day |
| Failed job | Incident. Built | Always |
| Failed publication | New log event and counter | Always |
| Database pool | Pool figures | Waiting requests for 1 minute |
| API errors | Status counts by route | 5xx above 1% for 10 minutes |
| Browser errors | `POST /v1/client-errors`: page, code, release, trace ID only | 10 an hour |
| Backup | Cloud SQL and restore test | Missing for 26 hours |

Metrics carry route, kind and environment. Never book names, instruments, people or amounts.

**Logs** go to standard error as one JSON object per line in hosted environments, with severity, trace ID, run ID and event. The rule that no log holds input data stays, and has a test.

**Tools.** Cloud Logging, Monitoring and log-based metrics are enough. A metrics library is added when a needed figure cannot be read from logs or the database.

## Objectives to agree

These are proposals for the first conversation with an owner. None is promised or measured.

| Objective | Proposal |
|---|---|
| Data loss after a disaster | 5 minutes, with point-in-time recovery |
| Time to restore | 4 hours, including `atlas verify` |
| Published report after inputs are complete | 1 hour, mostly human |

## Runbook

| Incident | First | Then | Proof |
|---|---|---|---|
| Input late | Ask the source. Later sessions wait on their own | Upload it when it arrives | Incident closes, sessions calculated in order |
| Wrong price or rate | Pause the source. Find the runs that used it | Load the correction, recalculate oldest first, compare | Old and new revisions side by side. Readers of the old report listed |
| Provider down | Leave it. Retries continue | At the deadline, decide on a file or another approved source | The run names what was used |
| Difference with custodian | Assign it. Do not change the ledger to fit | Follow it to the rows, then correct the source that is wrong | Exception gone in the new revision |
| Worker died | Check attempts and lease | Wait five minutes. Look at the log only if the attempt repeats | One result |
| Job failed three times | Read its trace | Fix, release, import again. There is no retry command yet | New run succeeds |
| Database unreachable | Check Cloud SQL and connections | Atlas recovers by itself | `atlas status` is 0 |
| Bad release | [Go back](../07-hosting.md#go-back) with one command | Find out why the smoke test missed it | `atlas verify` SOUND |
| Failed migration | Stop. The old revision keeps serving | New migration, or restore the backup taken before it | Upgrade test covers it |
| Suspected exposure | Revoke grants, end sessions, keep logs | Read the access record, tell the owner | Cause closed, access reviewed |
| Secret leaked | Replace it | Check its use since | Old one refused |

## Recovery

1. Stop the service, so no one works on a damaged copy.
2. Restore to a **new** Cloud SQL instance. Never overwrite.
3. Run `atlas verify`. It checks every digest and recalculates every run with its own method.
4. Compare `latest_import` and `latest_run` with what people remember, and list what was lost.
5. Point the service at the new instance. Load missing files again.
6. Write down times and gaps.

`infra/backup.sh` and `restore.sh` work through a local Docker container and cannot reach Cloud SQL. They stay for development. The rehearsal is repeated every quarter and before the first real record.

Restoring alone is not enough to prove an export outside Google. Once a month, a logical export is restored in a separate project.
