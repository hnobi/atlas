# 0004. Register rules apart from the data they judge

Status: accepted

## Context

A set of files names the policy it was prepared under. At first an import could therefore bring a looser limit with it and turn a breach into a clear result.

## Decision

An administrator registers policies and calendars. An import is accepted only if it uses the ones in force for its session and knowledge cutoff. A version never changes.

## Consequences

- Whoever supplies the records cannot choose the limit.
- If a rule is replaced, the runs it would have applied to are held.
- Setting up a book takes two more commands.

## Alternative considered

Trust the policy inside the set and show it to the reviewer. That relies on somebody noticing.
