# 23. Read other layouts with mappings that are data

Status: accepted

## Context

Each source has its own columns, dates and signs. Until now a person had to bring every file into the Atlas columns by hand, which is slow and leaves no trace of what was changed.

## Decision

A **mapping** is a JSON file that says how to read one kind of export of one source. It has a closed list of operations and no expressions. Atlas applies it when the file is uploaded and writes an ordinary canonical file. That file passes the same validator as any other, so a mapping cannot weaken a check.

**Nothing is guessed or left out silently.**

- Every canonical column has to be named, also those the export does not have.
- A row that no rule covers is rejected, and a session with a rejected row cannot be checked or imported.
- Repeated headers, empty lines and totals are passed over and listed.
- Columns of the export that nobody uses are listed.
- A time that the clock change skipped or repeated is rejected. Numbers are never rounded.

**Two people.** One registers a version and another activates it, with a note on the authorised sample that was examined. A version never changes. The latest activation of a name counts, so going back is one more activation. A draft that was read with a version that is no longer active has to be read again.

**Lineage.** For each export Atlas keeps which of its rows each canonical row was made from, and the manifest names the original, the mapping and both checksums. A figure leads from the report to the canonical row and on to the row that was sent.

## Alternatives

- Let users write expressions or scripts. They are code beside financial records, and a second person cannot judge them by reading.
- Give the calculator the original files. Every layout would then need its own checks.
- Keep the originals and read them again when needed. A later version of the engine could then change an old figure. So the canonical file itself is stored.
- Refuse the whole file at the first bad row. People would find the mistakes one at a time.

## Consequences

- On the command line the names of the two people are typed. Atlas records them and cannot check them. On the page they are the people who signed in.
- A mapping reads the files of every book of its organisation, while roles are given per book. Changing one on the page therefore needs the Operations role on all of them.
- On the page, activating needs a sample that is read without a rejected row. Its checksum is kept and the sample is not, because it may hold private records.
- One export used for both the ledger and its control is refused, also if two mappings make different files from it.
- The release before this one cannot read a manifest that names an original. After going back to it, those sets wait until Atlas is updated again. Nothing is lost.
