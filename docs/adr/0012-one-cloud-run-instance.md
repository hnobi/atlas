# 0012. Host one Cloud Run instance with its worker inside

Status: accepted for the test environment. Not deployed yet

## Context

Atlas needs a cheap public test environment and later a private one. Sessions are in memory, and the worker and schedule are threads that run between requests. Cloud Run takes the CPU away between requests unless instance-based billing is used.

## Decision

One service, at most one instance, instance-based billing. The demonstration may stop when idle, the operational service keeps one instance. Cloud SQL holds all state. Migrations run as a separate job with another database role.

## Consequences

- No code is needed for messaging, sharing sessions or a second service.
- A deployment ends sessions and people sign in again. During the change two revisions run, which leases and compatible schemas already allow.
- One instance is also the limit of the cost.
- There is no second instance to take over at once. Cloud Run starts a new one.

## Alternatives considered

- **A separate worker pool.** The clean next step, at the price of another always-on process.
- **A virtual machine with Compose.** Similar cost and closest to local use, but patches, certificates and backups become our work.
- **Kubernetes.** Solves scaling problems Atlas does not have.

## Reconsider when

Measured load needs a second instance, sign-in must survive deployments, or calculations slow down pages. Sessions then move to PostgreSQL first.
