# Atlas · Portfolio risk, valuation and reconciliation

[Product and financial rules](docs/01-product.md) · [Data contracts](docs/02-data.md) · [React workspace](docs/03-workspace.md) · [Backend and API](docs/04-engineering.md) · [Delivery and operations](docs/05-delivery.md)  · [Sources](Sources.md)

Open Atlas-Preview.html locally to try the analyst view. The HTML is a self-contained design prototype. It uses the included example and cannot connect to or update an investment account.

Run the offline calculator and checks from this folder with Python 3.10 or newer. No additional modules are needed.

```sh
python3 close.py example/book.json
python3 -m unittest discover -s tests -v
```

Change reported_units to "109" in a copy for a one-share discrepancy. Exit 0 means ready for review, 1 is blocked and 2 is invalid. The calculator trusts prevalidated JSON and does not check source authenticity, time alignment, independent origin or approvals.

## Everything with one command

Needs only Docker. This builds Atlas and starts it with PostgreSQL and a development sign-in server:

```sh
docker compose -f infra/compose.yaml --profile sample up --build
```

Open <http://localhost:8080>. The sample is one fabricated book with one session, already calculated. Sign in as `ana` (analyst), `olga` (operations), `rita` (reviewer) or `mo` (portfolio manager). Use a separate browser profile for each. Leave out `--profile sample` to start with no data. Then add books with the commands below.

```sh
docker compose -f infra/compose.yaml exec app atlas status      # any atlas command works here
ATLAS_DB_CONTAINER=atlas-dev-db-1 ATLAS_DB_USER=atlas infra/backup.sh FILE
docker compose -f infra/compose.yaml --profile sample down      # stops it and keeps the data
docker compose -f infra/compose.yaml --profile sample down -v   # also deletes the data
```

For development only, with fabricated data: the sign-in server accepts any name without a password. Only this machine can reach it. If a port is taken, set `ATLAS_PORT` (8080) or `ATLAS_LOGIN_PORT` (55433). The database password is made on the first start and stays in a Docker volume. The sections below start the parts one by one instead, and use the same ports.

## Java calculator (stage A)

Requires a JDK 21. The Maven Wrapper downloads a checksum-pinned Maven on first use. Run everything from this folder. `java_home` is macOS only; elsewhere set `JAVA_HOME` to a JDK 21 yourself.

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
(cd backend && ./mvnw clean package)
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar example/book.json; echo "exit $?"
python3 tests/crosscheck_java.py
```

The first command after the export builds and runs the Java tests. The last one compares the built jar with `close.py` on 300 generated books using a fixed seed, first as JSON and then as CSV batch sets. It also replays 40 chains of five linked sessions.

The report goes to stdout. It records both dates, the limit, the shocks, the input's SHA-256 and the build version. The digest also goes to stderr, including for rejected files. To replay a run, keep the input file and the jar, check that `shasum -a 256` of the file matches `input_sha256` and run it again: the report is byte-identical.

Each outcome is one change to the example:

```sh
mkdir -p backend/target/demo
# Clear, exit 0: raise the limit above 75.73%
sed 's/"max_weight":"0.75"/"max_weight":"0.80"/' example/book.json > backend/target/demo/clear.json
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar backend/target/demo/clear.json; echo "exit $?"
# Blocked, exit 1: the statement is one share short, and the breach stays listed
sed 's/"reported_units":"110"/"reported_units":"109"/' example/book.json > backend/target/demo/blocked.json
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar backend/target/demo/blocked.json; echo "exit $?"
# Invalid, exit 2: a zero closing price
sed 's/"243.36"/"0"/' example/book.json > backend/target/demo/invalid.json
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar backend/target/demo/invalid.json; echo "exit $?"
```

| Exit | Meaning |
|---|---|
| 0 | Ready for review. Still check `risk_status`: a breach also exits 0 |
| 1 | Blocked. The figures are provisional |
| 2 | Invalid input, including a file over 16 MiB. No figures |
| 3 | Internal error or the report could not be written. No usable report |

The JVM itself also exits 1 when it cannot start, for example if the jar is missing. Automation should require a JSON `status` as well as the exit code.

## CSV batch sets (tickets B1 and B2)

`validate` checks a set of CSV files against the input contract. `close` does the same checks and, only if they pass, calculates the close. Build the jar as above, then:

```sh
# Accepted, exit 0
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar validate example/batches/manifest.json; echo "exit $?"
# Refused, exit 2: settled cash in control-cash.csv and a split in actions.csv, each with its row and line
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar validate example/batches-rejected/manifest.json; echo "exit $?"
# Also show the first 20 rows of each file, with the columns in error
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar validate --preview example/batches-rejected/manifest.json
# Close: the same figures as example/report.json, exit 0
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar close example/batches/manifest.json; echo "exit $?"
# Blocked, exit 1: units and cash agree, but an external valuation is 5.00 lower
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar close example/batches-valuation-break/manifest.json; echo "exit $?"
# Replay two sessions in order, exit 0: the second opens exactly where the first closed
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar replay example/batches/manifest.json example/batches-next-day/manifest.json; echo "exit $?"
# Blocked, exit 1: the first session is not verified, so the second cannot rely on it
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar replay example/batches-valuation-break/manifest.json example/batches-next-day/manifest.json; echo "exit $?"
```

All four sets are fabricated around the public prices and rates in Sources.md, except that the 6 January prices and rates in `batches-next-day` are invented too. `manifest.json` names every file with its role, session, source, times, SHA-256, row count, mapping and coverage, and pins the calendar and policy files. After editing any of them, update its `sha256` and `row_count`, or the file is refused.

`policy.json` holds the weight limit, the shocks and the profile. `POSITIONS_ONLY` leaves `external_valuation` as `UNVERIFIED`. `FULL` requires an external valuation prepared under `valuation_policy_id`, and any figure more than £0.01 apart blocks the report. The tolerance is fixed in the code, so a policy file cannot loosen it.

From `validate`, exit 0 means the files are well formed and complete, not that the book reconciles. `close` uses the exit codes above, and its report lists the pinned files and any excluded events under `inputs`.

`replay` takes consecutive sessions of one book, oldest first. Each opening book must equal the previous verified close: cash, units, prices of held instruments and FX rates. `inputs.opening_book` shows `VERIFIED`, `BREAK`, or `UNVERIFIED` for the first session or a single `close`. A session that is blocked or invalid blocks every later one until it is fixed. The exit code is that of the worst session.

In error lists, `row` counts data rows from 1 and `line` is the line in the file. Without `--preview`, cell values are not repeated, but missing-price errors name the instrument. Treat reports on real files as private.

## Stored runs (ticket C1)

Keeps every input and result in PostgreSQL, so a correction becomes a new run and the old one stays as it was. Build the jar as above. This starts a throwaway database that only this machine can reach, and removes it at the end. Use fabricated data only.

```sh
export ATLAS_DB_URL=jdbc:postgresql://127.0.0.1:55432/atlas ATLAS_DB_USER=atlas ATLAS_DB_PASSWORD=$(openssl rand -hex 16)
docker run -d --rm --name atlas-db -e POSTGRES_USER=atlas -e POSTGRES_PASSWORD=$ATLAS_DB_PASSWORD -p 127.0.0.1:55432:5432 postgres:17-alpine
sleep 5
atlas() { "$JAVA_HOME/bin/java" -jar backend/target/atlas.jar "$@"; }
atlas migrate
atlas register "Example organisation" "Training mandate"
atlas register-policy "Example organisation" "Training mandate" example/batches/policy.json
atlas register-calendar "Example organisation" "Training mandate" example/batches/calendar.json
atlas submit example/batches/manifest.json            # prints the run_id
atlas submit example/batches-next-day/manifest.json
atlas work                                            # calculates every waiting run
atlas history "Example organisation" "Training mandate"
atlas show RUN_ID                                     # the stored report, byte for byte
atlas recheck RUN_ID                                  # recalculates from stored inputs, exit 1 if different
docker stop atlas-db
```

Whoever supplies the files cannot choose the rules they are checked against. Only someone with access to the database can register a policy or calendar, and a set that uses another one is refused:

- A version never changes. Give a changed file a new version and register that. A new calendar must cover every date of the one before it.
- The policy that applies is the registered one that started last, among those effective by the closing session and recorded by the set's knowledge cutoff.
- A policy whose `recorded_at` is in the future is refused.
- An older calendar still serves for sessions on which it agrees with the latest one.
- After upgrading a database, run `atlas migrate`. If it was made before these commands, also register each book's policy and calendar. Until then its new sets are refused and its stored runs cannot be submitted, approved or published. No stored result changes.
- If a policy or calendar is registered that would have applied to a run already calculated, that run and the sessions after it are held (`rules_replaced: true` in the history). Import its files again with the new policy or calendar. A policy recorded after a run's knowledge cutoff, or effective after its session, does not hold it. In the first case the review page says that a later policy exists.
- Once a session has been calculated, a set with an earlier cutoff cannot bring back a policy that was replaced by then.
- The calendar registered last decides what is a session. If it no longer has a run's closing session, the run, any report published from it and any import waiting for that date are marked. They need nothing more and hold nothing. The report's bytes do not change.
- A published report is listed as out of date once an earlier session it follows from is corrected or rejected, or its policy or calendar is replaced. Import and publish the session again to replace it.

A book grows from its first run one session at a time, so a session after a gap is refused until the missing ones are calculated.

Submitting the same inputs again returns the same run. If a correction turns out to be wrong, import the original files again in the browser: they become a new revision that needs its own review. Submitting changed inputs for the same closing session creates the next revision. If an earlier session is corrected, all later runs keep their reports but show `opening_superseded: true` in the history, and submitting them again, oldest first, opens them from the corrected close. Database triggers refuse to update or delete stored inputs and results.

`show` uses the exit codes above. `work` exits 3 if a job failed unexpectedly. The database tests need Docker and run with `verify`, which `package` does not:

```sh
(cd backend && ./mvnw clean verify)
```

## HTTP server (ticket C2)

Serves the stored runs under `/v1`, with sign-in, a role per book and a background worker. It listens on this machine only. The sign-in server below is for development: it accepts any name without a password. Use fabricated data only.

```sh
export ATLAS_DB_URL=jdbc:postgresql://127.0.0.1:55432/atlas ATLAS_DB_USER=atlas ATLAS_DB_PASSWORD=$(openssl rand -hex 16)
export ATLAS_OIDC_ISSUER=http://localhost:55433/atlas ATLAS_OIDC_CLIENT_ID=atlas ATLAS_OIDC_CLIENT_SECRET=development ATLAS_PORT=8080
docker run -d --rm --name atlas-db -e POSTGRES_USER=atlas -e POSTGRES_PASSWORD=$ATLAS_DB_PASSWORD -p 127.0.0.1:55432:5432 postgres:17-alpine
docker run -d --rm --name atlas-login -e JSON_CONFIG='{"interactiveLogin":true}' -p 127.0.0.1:55433:8080 ghcr.io/navikt/mock-oauth2-server:8.1.1
sleep 8
atlas() { "$JAVA_HOME/bin/java" -jar backend/target/atlas.jar "$@"; }
atlas migrate
atlas register "Example organisation" "Training mandate"
atlas register-policy "Example organisation" "Training mandate" example/batches/policy.json
atlas register-calendar "Example organisation" "Training mandate" example/batches/calendar.json
atlas grant "Example organisation" "Training mandate" olga OPERATIONS
atlas grant "Example organisation" "Training mandate" ana ANALYST
atlas serve                                           # Ctrl-C stops it
```

To use it in a browser, see the next section. To import and calculate from a second terminal instead, in the repository folder:

```sh
API=http://localhost:8080; JARS=$(mktemp -d)
as() { WHO=$1; shift; curl -s -b $JARS/$WHO -c $JARS/$WHO -H "X-XSRF-TOKEN: $(awk '$6=="XSRF-TOKEN"{print $7}' $JARS/$WHO 2>/dev/null)" "$@"; }
login() { as $1 -L -o /dev/null -d username=$1 "$(as $1 -L -o /dev/null -w '%{url_effective}' $API/oauth2/authorization/atlas)"; as $1 $API/v1/me; echo; }
field() { python3 -c "import json,sys; print(eval('json.load(sys.stdin)'+sys.argv[1]))" "$1"; }
login olga; login ana
BOOK=$(as ana $API/v1/books | field "['items'][0]['id']")
MANIFEST=$(as olga -H "Idempotency-Key: import-1" -F manifest=@example/batches/manifest.json \
  $(for f in example/batches/*; do [ "$(basename $f)" = manifest.json ] || printf -- '-F files=@%s ' $f; done | xargs -n1 echo) \
  $API/v1/books/$BOOK/manifests | field "['manifestId']")
RUN=$(as ana -H "Idempotency-Key: run-1" -H "Content-Type: application/json" -d "{\"manifestId\":\"$MANIFEST\",\"openingDate\":\"2025-01-02\",\"closingDate\":\"2025-01-03\",\"knowledgeCutoff\":\"2025-01-04T08:00:00Z\",\"bookRevision\":0}" $API/v1/books/$BOOK/runs | field "['id']")
sleep 2; as ana $API/v1/books/$BOOK/runs/$RUN
rm -r $JARS; docker stop atlas-db atlas-login
```

| Role | May |
|---|---|
| `OPERATIONS` | Import, read |
| `ANALYST` | Run, read |
| `REVIEWER` | Read, approve or reject a submitted run, and publish an approved one |
| `PORTFOLIO_MANAGER` | See the book and its published reports, and nothing else |

`atlas revoke` takes a role away from the next request on. The subject is the `sub` claim that `/v1/me` shows after sign-in. The generated API description is at `/v3/api-docs`.

## Browser app (ticket D1)

Choosing a book, importing files and the review queue. It needs Node 22.22 or later. The jar includes the app only if it is built first:

```sh
(cd frontend && npm ci && npm run build)
(cd backend && ./mvnw clean package)
```

Start the server as in the section above and open <http://localhost:8080>. Sign in as `olga` to import a set, for example every file in `example/batches-cash-break`, then as `ana` in a private window to calculate it. The development sign-in server accepts any name.

For work on the app, `npm run dev` in `frontend` serves it on <http://localhost:5173> with live changes, using the server on port 8080.

```sh
(cd frontend && npm test)                             # component tests
(cd frontend && npm run e2e)                          # the packaged jar in Chrome, needs Docker and Chrome
```

The client is generated from `frontend/api/openapi.json`. `./mvnw verify` fails if the server no longer matches it. After reviewing a change, copy `backend/target/openapi.json` over it.

## Investigating a run (ticket D2)

Select a session in the review queue to open its run: value and P&L down to source rows, holdings, exceptions, risk, and a comparison of two revisions. Build and start as above. If the database was made by an earlier version, run `atlas migrate` first. To follow a missing dollar from start to finish:

1. As `olga`, import every file in `example/batches-cash-break`. Its statement reports one dollar less than the entries add up to.
2. As `ana`, calculate it, open the run and choose Exceptions. The cash exception lists each entry with its file and row. Assign it or comment on it.
3. On the Risk page, try other shocks. The official result does not change.
4. As `olga`, import `example/batches` and give a reason. As `ana`, calculate it. The first run is kept and links to the new one.
5. Choose Compare revisions to see the changed cell, who imported it, why, and what it did to the results.

The same discrepancy without a server exits 1:

```sh
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar close example/batches-cash-break/manifest.json; echo "exit $?"
```

Comments, assignments and what-if scenarios need the `ANALYST` role, are stored beside the run and cannot be changed later. Explanations are recalculated from the stored files each time, and are refused if the figures differ from the stored report.

## Approving and publishing (ticket D3)

Build and start as above. If the database was made by an earlier version, run `atlas migrate` first. Publishing needs a second person, so give someone the reviewer role:

```sh
atlas grant "Example organisation" "Training mandate" rita REVIEWER
atlas grant "Example organisation" "Training mandate" mo PORTFOLIO_MANAGER
```

1. As `olga`, import `example/batches`. As `ana`, calculate it, open the run, choose Review and submit it. Its limit breach does not prevent this.
2. As `rita`, open the same page in another browser profile. Acknowledge the breach and write a comment, but do not approve yet.
3. As `olga`, import a corrected set. When `rita` approves, the decision is refused, because the book has changed since she looked. Only the current revision can be approved.
4. As `ana`, calculate the correction and submit it. As `rita`, approve and publish it.
5. As `mo`, open the book. Only the published report is there, as a page to print and as JSON.

Nobody can approve a run that they calculated or ever submitted, even with both roles. A run is published once, and the report keeps showing the breach. After a correction the original report stays as it was and is marked superseded. If a session is rejected, the ones after it can be calculated but not submitted, approved or published until it, or a correction of it, is approved. The review of the correction shows who rejected the session and why.

## Schedule, alerts and recovery (ticket E1)

A schedule says when each session's files are due and which folder they arrive in. While `atlas serve` runs, it checks every 30 seconds: complete sets are imported and calculated, and anything that needs a person becomes an incident on the book's page. Without the server, `atlas check` does one check. This simulates late data, then restores a backup and replays it. Build the jar as above, and use fabricated data only.

```sh
export ATLAS_DB_URL=jdbc:postgresql://127.0.0.1:55432/atlas ATLAS_DB_USER=atlas ATLAS_DB_PASSWORD=$(openssl rand -hex 16) ATLAS_DB_CONTAINER=atlas-db
docker run -d --rm --name atlas-db -e POSTGRES_USER=atlas -e POSTGRES_PASSWORD=$ATLAS_DB_PASSWORD -p 127.0.0.1:55432:5432 postgres:17-alpine
sleep 5
atlas() { "$JAVA_HOME/bin/java" -jar backend/target/atlas.jar "$@"; }
WORK=$(mktemp -d); mkdir $WORK/inbox
atlas migrate
atlas register "Example organisation" "Training mandate"
atlas register-policy "Example organisation" "Training mandate" example/batches/policy.json
atlas register-calendar "Example organisation" "Training mandate" example/batches/calendar.json
atlas schedule "Example organisation" "Training mandate" example/batches/calendar.json 2025-01-03 PT6H $WORK/inbox
cp -Rp example/batches-next-day $WORK/inbox/monday; touch -t 202501070000 $WORK/inbox/monday $WORK/inbox/monday/*
atlas check                                           # exit 1: Friday is late, and Monday waits for it
cp -Rp example/batches $WORK/inbox/friday; touch -t 202501070000 $WORK/inbox/friday $WORK/inbox/friday/*
atlas check; atlas work; atlas check                  # both calculated, in order
atlas history "Example organisation" "Training mandate"
infra/backup.sh $WORK/atlas.dump
infra/restore.sh $WORK/atlas.dump atlas_restored      # a second database, every run recalculated
docker stop atlas-db; rm -r $WORK
```

The example calendar ended in January 2025, so later sessions in it and the end of the calendar stay open as incidents.

- **File size:** a set is refused if a file has more rows than its manifest declares, if the manifest declares more than 100,000 for all files together, if the files are larger than 64 MB together or 16 MB each, or if the manifest, policy or calendar is larger than 1 MB. Atlas stops reading there, so it does not list that file's rows. These limits apply to files that arrive. Anything accepted earlier stays readable.
- **Inbox:** one folder per set, with its `manifest.json`. A folder is read once nothing in it has changed for a minute. Atlas changes nothing in it. `atlas validate FOLDER/manifest.json` shows why a set was refused.
- **Older files:** a set whose knowledge cutoff is earlier than that of the current run is imported but not calculated. An analyst may still do so.
- **By hand:** what a person imports is never calculated by the schedule. If nobody calculates it within 15 minutes and the deadline has passed, that is an incident. After a correction, the first later session that needs calculating again is one too.
- **Deadline:** counted from the exchange's close. `PT6H` is six hours. A calendar registered later counts from the next check. Run `atlas schedule` again to change anything else, or `atlas unschedule` to stop.
- **Alerts:** always written to the log. Set `ATLAS_ALERT_URL` to also send each one as JSON to a web address you control. It contains IDs, the kind and the session, and no names or figures. An alert that is not accepted is sent again.
- **Health:** `atlas status` prints the queue, latency and incident figures. It exits 1 if someone has to look, including when the schedule itself has not run for five minutes.
- **Recovery:** `atlas verify` recomputes every digest and recalculates every run. Before resuming on a restored database, stop the server, check `latest_import` and `latest_run` for what was lost since the backup, then point `ATLAS_DB_URL` at it. A backup holds everything Atlas does and is not encrypted, so keep it somewhere protected.

## Benchmark

Times one generated book of 100, 1,000, 10,000 and 16,000 holdings. The last is the most that the row limit allows. It needs Docker and about 7 minutes. Leave the computer alone while it runs. On an Apple M2 Pro with 1 GB for the server, a book of 10,000 holdings was calculated and stored in 0.6 s and its value bridge took 0.4 s (medians).

```sh
cd backend
./mvnw -B -o verify -Dtest=None -Dit.test=HoldingsBenchmark -Dsurefire.failIfNoSpecifiedTests=false
# Only some sizes, or another heap
./mvnw -B -o verify -Dtest=None -Dit.test=HoldingsBenchmark -Dsurefire.failIfNoSpecifiedTests=false -Dbenchmark.sizes=100,1000 -Dbenchmark.heap=2g
```

The tables, the raw figures and every query plan are written to `backend/target/benchmark`. The files are the same every time, but the times depend on the computer.

## Claude Code

The working files `CLAUDE.md`, `PROGRESS.md`, `Pilot.md` and `prompts/` are kept on the author's computer and are not in this repository. The instructions below need them.

Open Claude Code in the extracted atlas folder and paste the first instruction.

> Read CLAUDE.md and prompts/start.md. Implement stage A, show the test evidence and stop for review.

In a fresh session use “Follow prompts/review.md for the current stage. Review only.” Then use “Follow prompts/continue.md for the next unfinished ticket.” At stage D use prompts/frontend.md. Review the diff before committing. Keep private input files outside the repository.

The docs directory is the editable specification. Atlas-Product-Specification.md is a combined reading copy. PROGRESS.md tracks the actual build. The pilot requires real authorised records and an independent reviewer.
