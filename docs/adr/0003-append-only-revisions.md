# 0003. Never change a stored input or result

Status: accepted

## Context

Prices and statements are corrected after reports have been read and acted on. People then ask what was known at the time.

## Decision

The original files, their checksums and each result are stored, and database triggers refuse to update or delete them. A correction is a new revision that replaces the old run and links to it.

## Consequences

- Any run can be recalculated from its stored files and compared. An explanation is refused if it no longer matches the stored figures.
- After a correction, every later session that follows from it is held until it is calculated again.
- Storage grows with each correction. No retention rule has been agreed yet.
- The owner of the tables can still remove the triggers, so a hosted server must use [another account](0017-rights-after-every-migration.md).

## Alternative considered

Update in place with an audit log. The log would describe the old figures without being able to reproduce them.
