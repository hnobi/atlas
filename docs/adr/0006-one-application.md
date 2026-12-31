# 0006. One application with strict package boundaries

Status: accepted

## Context

Approval has to check the current revision, the reviewer and the acknowledged breaches together. Splitting these over services would turn one transaction into a protocol.

## Decision

One deployable application and one database. The calculation packages use no framework, clock or database, and receive every date and rate as an argument.

## Consequences

- The same code serves the web page, the API, the command line and the published report.
- The calculation can be tested without starting anything.
- Parts cannot be scaled separately. No measurement has asked for it.

## Alternative considered

Separate services on Kubernetes. Reconsider when profiling shows a part with clearly different needs.
