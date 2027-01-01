# 22. Keep apart what Atlas saw, what the source stated and what was decided

Status: accepted

## Context

A manifest of version 1 has one list of fields per file. It does not show who knows each of them. A person who collects files in the browser had to type an export time and a row count, even if the source states neither. That invites invented answers.

## Decision

For files collected in the browser Atlas writes version 2. Each file has three parts:

- `observed`: name, checksum, time of receipt and the rows that Atlas counted
- `declared`: export ID, export time, row count and coverage, as far as the source states them
- `decided`: role, session, source, mapping, and who confirmed that the file is complete if the source does not say so

What a source does not state is left out. The reviewer and the published report are told.

**No export time.** A file cannot have been exported after it arrived. So the time of arrival stands in as the latest possible export time wherever a rule asks whether something was too early. What is surely wrong is still refused. The rest is shown as not stated, and never as checked.

**Only Atlas writes version 2.** One that arrives from outside is refused, because its `observed` part would be a claim about Atlas. Version 1 stays accepted from outside and is read as before.

## Alternatives

- Fill in the counted rows as the stated ones. The comparison would always pass and prove nothing.
- Refuse a file without an export time. Many sources never state one, so people would make one up.
- Accept version 2 from outside and ignore `observed`. A file would then say something that nobody uses.

## Consequences

- A file exported before the close and delivered after it passes if its source states no export time. The reviewer sees that the time is missing.
- The release before this one cannot read version 2. After going back to it, sets imported in the meantime can be neither calculated nor opened until Atlas is updated again. Nothing is lost.
- Reports of sets with a version 1 manifest do not change.
