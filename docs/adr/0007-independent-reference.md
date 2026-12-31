# 0007. Check the calculation with a second implementation

Status: accepted

## Context

Tests written by the author of a calculation can repeat its mistakes.

## Decision

`model-validation/close.py` calculates the same close in Python with different code. A script gives both the same generated books, many of them faulty, and compares the results.

## Consequences

- They agree on 300 books, 259 CSV sets and 40 chains of five sessions, including the ones that must be refused.
- The written contract decides if they differ. Neither side is changed only to agree with the other.
- Both follow the same contract, so a mistake in the contract itself would not be found. That needs a reviewer from outside.

## Alternative considered

Stored expected results only. They protect against change, not against being wrong from the start.
