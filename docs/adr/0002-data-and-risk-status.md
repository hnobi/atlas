# 0002. Keep trust in the data apart from risk

Status: accepted

## Context

"This figure may be wrong" and "this figure is right and breaks a limit" need different people and different actions. One combined status would hide one of them.

## Decision

Every run has a data status (invalid, blocked or ready for review) and a risk status (unavailable, provisional, clear or breach). A difference from the statement blocks publication. A breach does not, but a reviewer must acknowledge it.

## Consequences

- A correct report of an excessive position can be published, with the breach still shown in it.
- Risk on a blocked run is marked provisional.
- Automation has to read both. The command line exits 0 for a breach, and its documentation says so.

## Alternative considered

One status ordered by severity.
