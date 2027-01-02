# 26. Let the firm decide which exchange rate counts

Status: accepted. Built as a draft of method 3

## Context

Methods 1 and 2 take any rate with the date of the session. Nobody states where it must come from, what happens on a day without a fixing, or what a change of the source does to the result. On Easter Monday New York trades and the European Central Bank publishes nothing, so method 2 stops.

## Decision

**A policy without defaults.** Source, fixing time, window, rate type, quote base and the treatment of closing days are fields of a registered file. One that leaves something out is refused.

**An older rate is used only if nothing was fixed.** The policy lists the days without a fixing. On any other day a missing rate refuses the set. A carried rate keeps its true time of observation, and a limit in days applies.

**What is unusual is shown and changes no status.** That holds for a carried rate, a late one and a changed source.

**The book opens where it closed.** After a change of the source the opening keeps the old rate. The currency effect of that session then contains the difference between the sources.

**Both policies are pinned in the set.** The opening belongs to the previous close, so a policy that is written later cannot change how it is judged.

## Consequences

- A firm has to write one more file and prolong its fixing calendar every year.
- Files that method 2 accepts can be refused. The figures of files that both accept are the same.
- Atlas repeats the rate type that the policy states and cannot check it.

## Alternatives considered

- **Always take the latest rate.** No session would stop, but nobody would notice that a delivery failed.
- **Take closing days from the trading calendar.** An exchange and a central bank close on different days.
- **Use the closing days that the download of ECB rates knows.** They belong to one provider, and a stored run would depend on the program instead of its files.
- **Mark the run as a risk or data problem.** A reviewer would have to deal with it on every holiday, although nothing is wrong.
- **Revalue the opening at the new source.** The currency effect would be clean, but the opening would no longer be the previous close.

## Reconsider when

A firm needs several sources for one close, such as one for each currency.
