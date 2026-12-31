# 0010. Judge independence by origin, per fact

Status: proposed

## Context

A control must come from outside the ledger. Atlas compares only two names typed by the sender. `Order system` and `Order system 2` count as independent, and an external valuation that uses Atlas's own prices is reported as `VERIFIED`.

## Decision

Sources are registered with operator, system and upstream sources. An administrator confirms the declaration with evidence, for a limited time. Each check receives a level: independent, shared source, same party or unknown. The mandate says which level it requires. The same raw file used for both sides is refused. Canonical files are not compared across sets, because two correct records become identical in that form.

## Consequences

- A green status means what a reader thinks it means.
- Atlas still relies on a person's statement. It records who made it and when, and does not claim to have proven it.
- A user with a single broker gets a result labelled `UNVERIFIED` instead of a reason to disguise a file.

## Alternatives considered

- **Compare names more cleverly.** Guessing cannot find a shared upstream.
- **Refuse everything not proven independent.** Honest, but leaves many real users with no result at all.

## Reconsider when

Sources sign their files, which would prove origin though still not independence.
