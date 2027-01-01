# 25. Look instruments up by their names on a date

Status: accepted

## Context

A source calls a share by its ISIN, its ticker or a code of its own. Atlas took that text as the ID of the instrument. Two files with two names for one share did not agree, and a change of ticker looked like a sale and a purchase.

## Decision

**An instrument is a document with versions.** It has its listings and its names, each name with its first and last day. One person proposes a version and another confirms it with evidence. The latest confirmed version applies. None is changed or deleted.

**A mapping says what kind of name a column has.** Atlas looks it up and writes its own ID into the canonical file. So calculations do not change, and reports of methods 1 and 2 keep their bytes.

**A name counts on the date of its row.** A position uses its own day. An event may also have the name that the share had by the day of the session, because exports often show today's ticker for last week's trade. The day of the event decides first.

**One match or none.** If no instrument had the name, or several had it, the row is rejected and shown to a person. Nothing is created automatically. Two instruments cannot have one name at the same time.

**An ISIN never selects a price.** A name that selects a price has to say the exchange, and it has to be the primary listing in its currency.

**A reading is pinned.** It stores which versions it used and the last confirmation it knew, so it can be repeated exactly. The manifest names the versions.

**A stored export can be read again.** After a mapping or an instrument has changed, nobody has to upload the file a second time. Every reading stays, and the latest one counts.

## Alternatives

- Resolve during the calculation. Then the calculation would need the database, and a report could not be repeated from its files alone.
- Create an instrument when a name is new. A typing mistake would become a holding.
- Take the ISIN as the ID. It changes after some corporate actions, and then the history would end.
- One row for each change of one name. Two people could then confirm halves that do not fit together.

## Consequences

- The ID is chosen by the person who proposes the instrument, and it stays. Books that already use the ISIN can keep it.
- Files that have the columns of Atlas are not looked up. They have to use the IDs of Atlas.
- Each session still brings its own instrument file.
- A run is not marked if an instrument it used is changed later. The pinned versions make it possible to add that.
- The release before this one cannot read a mapping that looks instruments up, or a manifest made with one.
