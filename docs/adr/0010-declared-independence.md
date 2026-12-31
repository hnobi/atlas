# 0010. Judge independence by origin, per fact

Status: accepted. The level a mandate requires is not built yet

## Context

A control must come from outside the ledger. Atlas compares only two names typed by the sender. `Order system` and `Order system 2` count as independent, and an external valuation that uses Atlas's own prices is reported as `VERIFIED`.

## Decision

Sources are registered with operator, system and upstream sources. One person declares and another confirms with evidence, for at most 12 months. Each check of a run then receives a level: independent, shared source, same party, unknown or missing. The worst connection between the control and any record it checks decides.

A connection counts as soon as it is declared. The absence of one counts only once it is confirmed.

The level is stored beside the report and not in it. A report depends on its files and method alone, and gives the same bytes for ever. What an administrator says about a source can change tomorrow. If it does, the run keeps its level and shows the new one next to it.

The same rows used for both sides are refused, from method 2. Canonical files are not compared across sets, because two correct records become identical in that form.

A level that a mandate requires is a new policy setting, and so is a book without a control. Both change what a method accepts, so they need a new method.

## Consequences

- A green status means what a reader thinks it means.
- Atlas still relies on a person's statement. It records who made it and when, and does not claim to have proven it.
- Until administrators can sign in, both people are names typed on a command line. The record shows who is said to have confirmed.
- A reviewer sees the level and decides. Nothing is blocked by it yet.
- An indirect supplier is found only if it is declared.

## Alternatives considered

- **Compare names more cleverly.** Guessing cannot find a shared upstream.
- **Refuse everything not proven independent.** Honest, but leaves many real users with no result at all.

## Reconsider when

Sources sign their files, which would prove origin though still not independence.
