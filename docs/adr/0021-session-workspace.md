# 21. Collect files in a draft, and import only what was checked

Status: accepted

## Context

People had to write a manifest with checksums by hand. Files of one session arrive at different times and from different people.

## Decision

A workspace holds the files of one book and session until they are imported. It is the only thing besides jobs and notices that may change. Each change needs the version the person saw.

Checking fixes the knowledge cutoff and the checksum of the manifest that Atlas writes. Confirming writes it again and compares. So nobody can import something they have not seen, even if an administrator changes the policy in between.

What a source states is typed by a person. Atlas does not copy its own row count into it.

The server still has no right to delete anything. A file that is taken out is marked, and its content stays.

## Alternatives

- Keep the files in the browser until all are there. They would be lost with the page, and two people could not work together.
- A workspace of events that never change. It is heavier, and a draft needs no history beyond the files that arrived.
- Offer the previous close as the opening book now. The reports of methods 1 and 2 would call it verified, although it was only compared with itself.

## Consequences

- Unused files take space for ever. A limit per person and day bounds it.
- A correction of one file needs the whole set again.
- Typing the details of each file remains, until the manifest can say that a source stated nothing.
