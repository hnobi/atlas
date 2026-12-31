# 0005. Run jobs from PostgreSQL with leases

Status: accepted

## Context

Calculations run outside the web request and must survive a killed process. The workload is a few runs per book each day.

## Decision

A worker claims a job with `FOR UPDATE SKIP LOCKED`, takes a lease and raises a fencing token. It saves its result only if the token is still its own. A job is tried at most three times.

## Consequences

- The job, its result and the run's state change in one transaction, so a crash leaves nothing half-written.
- A worker that wakes up late cannot overwrite the result of the one that replaced it.
- After a crash the job waits for its lease of five minutes to end.

## Alternative considered

A message broker. It would add a second system to operate and a gap between the message and the database. Several independent consumers would be a reason to look again.
