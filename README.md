# Atlas · Portfolio risk, valuation and reconciliation

[Product and financial rules](docs/01-product.md) · [Data contracts](docs/02-data.md) · [React workspace](docs/03-workspace.md) · [Backend and API](docs/04-engineering.md) · [Delivery and operations](docs/05-delivery.md) · [Pilot](Pilot.md) · [Sources](Sources.md)

Open Atlas-Preview.html locally to try the analyst view. The HTML is a self-contained design prototype. It uses the included example and cannot connect to or update an investment account.

Run the offline calculator and checks from this folder with Python 3.10 or newer. No additional modules are needed.

```sh
python3 close.py example/book.json
python3 -m unittest discover -s tests -v
```

Change reported_units to "109" in a copy for a one-share discrepancy. Exit 0 means ready for review, 1 is blocked and 2 is invalid. The calculator trusts prevalidated JSON and does not check source authenticity, time alignment, independent origin or approvals.

## Claude Code

Open Claude Code in the extracted atlas folder and paste the first instruction.

> Read CLAUDE.md and prompts/start.md. Implement stage A, show the test evidence and stop for review.

In a fresh session use “Follow prompts/review.md for the current stage. Review only.” Then use “Follow prompts/continue.md for the next unfinished ticket.” At stage D use prompts/frontend.md. Review the diff before committing. Keep private input files outside the repository.

The docs directory is the editable specification. Atlas-Product-Specification.md is a combined reading copy. PROGRESS.md tracks the actual build. The pilot requires real authorised records and an independent reviewer.
