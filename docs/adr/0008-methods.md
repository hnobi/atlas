# 0008. Give each run the version of the rules that judged it

Status: accepted, 2026-12-31. Built. How a book moves to a newer method is in [0015](0015-method-by-session.md).

## Context

A stored run is validated again and recalculated whenever it is explained, published or verified, and its report must come out unchanged. Rules, formulas and report layout therefore could not change without breaking history: a stricter time rule makes an accepted run invalid, and one more report field makes every run `NOT_REPRODUCIBLE`.

## Decision

A run stores the number of its **method**. A method is the code that checks a set, calculates it and lays out the report. Recalculation always uses the run's own method. Which method a new run gets is decided by [0015](0015-method-by-session.md). A released method never changes: any other figure, rule or field needs a new number.

| Version | Where it is kept | What it decides |
|---|---|---|
| Method | `run.method` | Rules, formulas and report layout |
| Application build | `run.build_version` | Nothing. It says which build accepted the run |
| Mandate | Its file, pinned by checksum in the manifest | Limits, shocks, profile |
| Valuation policy | `valuation_policy_id` in the mandate | The policy an external valuation was prepared under |
| Trading calendar | Its file, pinned by checksum | Sessions and closing times |
| Source mapping | `mapping_version` per file in the manifest | How a file is read |

Only the method was missing. The others are pinned by the stored files, so they need no further version.

- **Unknown methods are refused.** The stored report stays readable, a queued run waits for a version that has its method, and `atlas verify` says `INCOMPLETE`.
- **The same files always find the same run**, whatever the newest method is. New rules never reach old figures because someone sent files again. A past session gets a new method only with corrected files, after an administrator has included it.
- **The build is no longer part of a run's identity.** The value it had in every earlier run stays in the digest as a constant, so earlier runs are still found.

## Consequences

- Old results stay explainable after every upgrade.
- Old rules remain in the code. A size limit for arriving files does not need a new method.
- Rule changes should be released together, so that methods stay few.
- `MethodIT` upgrades a database written by the release before this one and expects the same bytes from each run. That test keeps method 1 fixed.
- If a new method refuses files that an old run was made from, sending them again is refused. The old run is not affected.
- What-if scenarios and the explanation page are not part of a method. Method 2 leaves both formulas as they were.

## Alternatives considered

- **Keep old container images for old results.** Explaining a run would need a second program.
- **Store explanations instead of recalculating.** `verify` would no longer prove anything.
- **Recalculate everything with new rules.** It rewrites what people approved.
- **Make the method part of a run's identity.** Sending old files again would silently create a revision under new rules, and could replace a later correction.

## Reconsider when

More than four methods are in use, or an organisation agrees to close old periods.
