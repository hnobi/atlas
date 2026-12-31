# 0015. Let a book use a new method from a session on

Status: accepted, 2026-12-31. Built.

## Context

Method 2 refuses some files that method 1 accepted. If it applied to every new run, a correction of an old session would get the new rules. The sessions after it must then be calculated again, and those whose old files break a new rule could not be. They would stay on hold until the source sends new files for days long past. A test with the real rules showed this.

Unchanged files give the same amounts, statuses and exceptions under both methods. Only the status of an external valuation can differ, if it comes from the source of the prices or rates.

## Decision

An administrator names the first closing session for which a book uses a method. Earlier sessions keep the method before it, also when they are corrected. The start can move to an earlier session and never to a later one. The choice is stored in the database, like the registered policies, so the server and the command line cannot disagree.

Past sessions are not calculated again with unchanged files. A read-only command shows what the new method would say about each of them.

## Consequences

- Installing a release changes nothing. Books change one at a time.
- A new book starts with method 1 too, until someone changes it.
- A report does not say in words why two sessions of a book have different fields. The method number does.
- Moving the start to a past session can still put later sessions on hold. The check shows which.
- If the method changes while files are being checked, the run is refused and can be sent again.

## Alternatives considered

- **The newest method for every new run.** Causes the trap above.
- **A setting of the server.** All books would change on one day, and another process with another setting could write to the same database.
- **A choice per calculation.** Whoever calculates could pick the milder rules.
- **An action that calculates unchanged files again.** No amount would change, but approved runs would be replaced, and every later session would need review and publication again.

## Reconsider when

A new method changes amounts for unchanged files, or someone needs the new evidence for an old session whose files are correct.
