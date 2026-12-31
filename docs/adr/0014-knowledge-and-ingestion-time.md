# 0014. Show knowledge time and ingestion time apart

Status: accepted, 2026-12-31. Built.

## Context

A manifest states a knowledge cutoff: facts known later do not count. The source declares it, and Atlas cannot check it. Atlas knows only when files reached it. A reader who sees one time may take a claim for a record.

The first plan was to mark runs whose files arrived after the cutoff. Atlas refuses a cutoff in the future, since such a set could never be replaced by a newer one. Every set therefore arrives after its cutoff, and every run would have carried the mark.

## Decision

Show both times and the delay between them, and let people judge it.

| Time | Stated by | Stored in |
|---|---|---|
| Knowledge cutoff | The source | `run.knowledge_cutoff` |
| Ingestion | Atlas | `source_file.received_at` of the run's manifest |
| Calculation | Atlas | `run_result.computed_at` |

- **No new column.** All three were stored from the first release on, in tables that refuse changes.
- **Ingestion is the first arrival of exactly these files.** A manifest pins its files by checksum and is stored with them, so its own arrival covers the set. `manifest.received_at` is not used, because importing the same files again adds an import and would reset the time.
- **The delay decides nothing.** It changes no status, opens no exception and blocks no publication. Loading history and reprocessing are normal work.
- **A missing time stays missing.** It is left out of the API, `null` in reports and "Not available" on pages. No other time takes its place.
- **The server words the delay once**, and pages and reports repeat it.
- **The calculated report does not contain it.** Recalculation still gives the same bytes. The published report does, from stored times only, so writing it again gives the same bytes too.

## Consequences

- A reviewer sees the difference between three minutes and two years.
- A short delay does not prove what was known at the cutoff, and each place that shows it to a reviewer or reader says so.
- A set that was refused is not stored. If it is repaired, its ingestion is the arrival of the repaired files.
- Reports published before this decision stay as they are.

## Later

A delivery policy per source, such as "within two hours of the close", can compare the same stored times with its own limit. It needs no change here.

## Alternatives considered

- **Mark runs after a fixed delay.** The limit is a business rule that nobody has set.
- **Allow imports before the cutoff.** It changes the schedule and the holds on review, and needs a limit on how far ahead a cutoff may lie.

## Reconsider when

Atlas collects files from a source by itself. It can then record when the source made them available.
