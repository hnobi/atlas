# Running and operating Atlas

Every command, from the offline calculators to backup and recovery. Run them from the repository folder and use fabricated data only.

- [Python reference calculator](#python-reference-calculator)
- [Everything with one command](#everything-with-one-command)
- [Java calculator](#java-calculator)
- [CSV batch sets](#csv-batch-sets)
- [Stored runs](#stored-runs)
- [HTTP server](#http-server)
- [Behind HTTPS](#behind-https)
- [Database accounts](#database-accounts)
- [Browser app](#browser-app)
- [Investigating a run](#investigating-a-run)
- [Approving and publishing](#approving-and-publishing)
- [Instruments](#instruments)
- [Exchange rates](#exchange-rates)
- [Schedule, alerts and recovery](#schedule-alerts-and-recovery)
- [Benchmark](#benchmark)

## Python reference calculator

An independent implementation of the same calculation. Needs Python 3.10 or newer and nothing else.

```sh
python3 model-validation/close.py example/book.json
PYTHONPATH=model-validation python3 -m unittest discover -s model-validation/tests -v
```

Change `reported_units` to `"109"` in a copy for a one-share discrepancy. Exit 0 means ready for review, 1 is blocked and 2 is invalid. The calculator trusts prevalidated JSON and does not check source authenticity, time alignment, independent origin or approvals.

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

## Java calculator

Requires a JDK 21. The Maven Wrapper downloads a checksum-pinned Maven on first use. Run everything from the repository folder. `java_home` is macOS only; elsewhere set `JAVA_HOME` to a JDK 21 yourself.

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
(cd backend && ./mvnw clean package)
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar example/book.json; echo "exit $?"
python3 model-validation/tests/crosscheck_java.py
python3 model-validation/tests/crosscheck_java.py 300 2   # the same for calculation method 2
```

The first command after the export builds and runs the Java tests. The last two compare the built jar with `close.py` on 300 generated books using a fixed seed, first as JSON and then as CSV batch sets. It also replays 40 chains of five linked sessions.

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

## CSV batch sets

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

All four sets are fabricated around the public prices and rates in [Sources.md](../Sources.md), except that the 6 January prices and rates in `batches-next-day` are invented too. `manifest.json` names every file with its role, session, source, times, SHA-256, row count, mapping and coverage, and pins the calendar and policy files. After editing any of them, update its `sha256` and `row_count`, or the file is refused.

`policy.json` holds the weight limit, the shocks and the profile. `POSITIONS_ONLY` leaves `external_valuation` as `UNVERIFIED`. `FULL` requires an external valuation prepared under `valuation_policy_id`, and any figure more than £0.01 apart blocks the report. The tolerance is fixed in the code, so a policy file cannot loosen it. `large_flow` is a setting of [calculation method 2](#calculation-methods). A policy with it is refused if it takes effect before the first session of that method.

From `validate`, exit 0 means the files are well formed and complete, not that the book reconciles. `close` uses the exit codes above, and its report lists the pinned files and any excluded events under `inputs`.

`replay` takes consecutive sessions of one book, oldest first. Each opening book must equal the previous verified close: cash, units, prices of held instruments and FX rates. `inputs.opening_book` shows `VERIFIED`, `BREAK`, or `UNVERIFIED` for the first session or a single `close`. A session that is blocked or invalid blocks every later one until it is fixed. The exit code is that of the worst session.

In error lists, `row` counts data rows from 1 and `line` is the line in the file. Without `--preview`, cell values are not repeated, but missing-price errors name the instrument. Treat reports on real files as private.

## Stored runs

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

Each run keeps the number of the method it was calculated with: its rules, formulas and report layout. It is only ever recalculated with that one, whatever Atlas is upgraded to. The history shows it.

The history also shows `knowledge_cutoff`, which the source declares, and what Atlas recorded itself: `ingested_at`, the first arrival of exactly these files, and `calculated_at`. `ingestion_delay` is the time from the cutoff to the arrival, as an ISO 8601 duration, with `ingestion_delay_text` in words. Recalculating or importing the same files again does not change `ingested_at`. A time that is not on record is `null`. The commands that work without a database, such as `atlas close`, receive nothing and show none of this.

Submitting the same inputs again returns the same run. If a correction turns out to be wrong, import the original files again in the browser: they become a new revision that needs its own review. Submitting changed inputs for the same closing session creates the next revision. If an earlier session is corrected, all later runs keep their reports but show `opening_superseded: true` in the history, and submitting them again, oldest first, opens them from the corrected close. Database triggers refuse to update or delete stored inputs and results.

`show` uses the exit codes above. `work` exits 3 if a job failed unexpectedly. The database tests need Docker and run with `verify`, which `package` does not:

```sh
(cd backend && ./mvnw clean verify)
```

## HTTP server

Serves the stored runs under `/v1`, with sign-in, a role per book and a background worker. It listens on this machine only. With the single database account used here it warns that this account could change stored results. [Database accounts](#database-accounts) shows how to avoid that. The sign-in server below is for development: it accepts any name without a password. Use fabricated data only.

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

## Behind HTTPS

These settings are for a hosting platform that ends HTTPS in front of Atlas. Nothing has been hosted yet. [Hosting](07-hosting.md) describes a test on Google Cloud.

| Setting | Meaning |
|---|---|
| `ATLAS_ENVIRONMENT` | `local` if left out. `demo`, `test` and `operational` are hosted |
| `ATLAS_LISTEN` | `container`, so that the platform can reach Atlas |
| `PORT` | Used if `ATLAS_PORT` is not set |
| `ATLAS_DB_POOL` | The most connections to the database that the server opens, 10 if left out |
| `ATLAS_DB_WAIT` | For how many seconds after the start a database that does not answer is no failure. 0 if left out, at most 200 |
| `ATLAS_OIDC_ISSUER`, `ATLAS_OIDC_CLIENT_ID`, `ATLAS_OIDC_CLIENT_SECRET` | A real sign-in service. Register `https://YOUR-ADDRESS/login/oauth2/code/atlas` there as the return address |

A hosted server:

- does not start with a sign-in service over HTTP or on the same machine, with a development secret, with a database account that could change stored results, or as `operational` on a database that holds `Example organisation`
- takes from the proxy that the visitor uses HTTPS, and [nothing else](adr/0016-trust-only-the-scheme.md). It must be reachable only through that proxy, on port 443
- accepts uploads of up to 30 MB
- writes its log as one JSON object per line. The report of a command or of a refused start goes to standard output as usual

In every environment:

- `/health/live` answers 200 while the server runs. Restart it if this fails.
- `/health/ready` answers 503 if the database does not answer within a second. Restarting does not help then.
- After a request to stop, Atlas starts no further run and ends within ten seconds. A run that could not be finished is calculated again when its lease ends, at most five minutes after it began.

## Database accounts

Database triggers refuse to change stored inputs and results, but the account that owns the tables can remove them. Use two accounts: the owner for `atlas migrate`, backup and restore, and another for everything else. The [one-command setup](#everything-with-one-command) does this by itself.

`atlas migrate` creates two roles that cannot sign in, and sets their rights each time it runs:

| Role | May |
|---|---|
| `atlas_app` | Read and add rows, and change only what is not history: the state of jobs, incidents and grants, and the counter of a book |
| `atlas_reader` | Read. For support, for a limited time |

After the first `atlas migrate`, create the account of the server as an administrator of the database:

```sh
SERVER_PASSWORD=$(openssl rand -hex 16)
docker exec atlas-db psql -U atlas -c "create role atlas_server login password '$SERVER_PASSWORD' in role atlas_app"
export ATLAS_DB_USER=atlas_server ATLAS_DB_PASSWORD=$SERVER_PASSWORD      # for atlas serve and every command but migrate
```

To see the protection, try what the server must not do. PostgreSQL refuses each one with `permission denied` or `must be owner`:

```sh
as_server() { docker exec -e PGPASSWORD=$SERVER_PASSWORD atlas-db psql -h 127.0.0.1 -U atlas_server atlas -c "$1"; }
as_server "update run_result set report = ''"
as_server "delete from run"
as_server "drop trigger append_only on run_result"
```

- If `atlas migrate` warns that a role is missing, its account may not create roles. Let an administrator run `create role atlas_app; create role atlas_reader;` and migrate again.
- If a right is missing while the server runs, the log names the table and the place in the program. The user sees only that something failed.
- Someone with the account of the server can still read everything and add rows. This protects the past and is no substitute for keeping the password safe.

## Browser app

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

## Investigating a run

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

## Approving and publishing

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

## Schedule, alerts and recovery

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
- **Restore:** `infra/restore.sh` needs the account of the owner. It also brings the copy to the current version and sets the rights again.
- **Recovery:** `atlas verify` recomputes every digest and recalculates every run with its own method. `DAMAGED` means a file or figure differs. `INCOMPLETE` means nothing differs, but some runs have a method that this version of Atlas does not have, so they could not be checked. Before resuming on a restored database, stop the server, check `latest_import` and `latest_run` for what was lost since the backup, then point `ATLAS_DB_URL` at it. A backup holds everything Atlas does and is not encrypted, so keep it somewhere protected.

## Calculation methods

A method is the set of rules, the calculation and the layout of the report. Each run keeps the one it was made with. A book uses method 1 until you name the first session of method 2. The [business rules](spec/02-business-rules.md) mark what is new in method 2. With the database from [Stored runs](#stored-runs):

```sh
atlas check-method "Example organisation" "Training mandate" 2             # what method 2 would say about past sessions
atlas use-method "Example organisation" "Training mandate" 2 2025-01-06    # for sessions that close on or after this date
```

`check-method` calculates each current run again and stores nothing. A session is `SAME`, `DIFFERS` with the fields that changed, or `REFUSED` with the reasons. Fields that only method 2 has are not listed. It exits 1 if any session differs or is refused. Runs that are invalid or not calculated yet are only counted, and imports that nobody calculated are not checked.

`use-method` cannot be undone. The first session can move to an earlier one, never to a later one. Runs that exist do not change. To calculate a past session with method 2, move the first session to it and import corrected files. Every later session must then be calculated again, so look at `check-method` first.

**Before the first run of method 2 on a database, stop every Atlas process of an earlier release.** A release without methods would calculate such a run with the old rules. Make a backup, because from that run on the earlier release cannot be put back.

`register-fx-policy` is there for [method 3](spec/18-fx-policy.md) and refuses every file until that method is released.

Files outside a book use method 1. For the other one, give the option first:

```sh
"$JAVA_HOME/bin/java" -jar backend/target/atlas.jar close --method 2 example/batches/manifest.json; echo "exit $?"
```

## Loading a session without a manifest

Operations can collect the files of a session in the browser, under **Session files**. Choose the closing session and add the CSV files in any order, also on different days. They need the [Atlas columns](02-data.md) or an active [mapping](#files-in-another-layout). `manifest.json`, policy and calendar are not needed.

1. Atlas tells from the columns and the first date what each file is. If it cannot, it asks. A file for another session is refused.
2. Enter where each file comes from and what its source states: export ID, export time, row count and that it is complete. Leave empty what it does not state. If it does not say that the file is complete, check it yourself and confirm it with your name. Atlas never fills in what it counted, because then the comparison would always pass. The reviewer and the published report are told what was not stated.
3. **Check this session** judges everything as an import would. The time of the check becomes the knowledge cutoff.
4. **Import** takes exactly what was checked. If a file, the policy or the calendar has changed since, check again.

The policy and calendar are the registered ones that apply. The time of receipt is the one Atlas saw. A file that is replaced or taken out stays stored, because it arrived. One person may upload 500 files and 500 MB within 24 hours. A complete set with its `manifest.json` can still be loaded under **Import**.

Atlas writes the manifest itself, as [version 2](adr/0022-generated-manifest.md). The release before this one cannot read it. After going back to that release, sets that were collected in the browser in the meantime cannot be calculated or opened until Atlas is updated again.

## Files in another layout

A mapping says how to read one kind of export of a registered source. `example/layouts` has two invented layouts of the same five files, with their mappings. Both give exactly the files in `example/batches`. They are not the format of any real broker or bank.

Try a mapping on an export first. This needs no database and stores nothing:

```sh
atlas preview-mapping example/layouts/semicolon/activity.mapping.json example/layouts/semicolon/activity.csv
```

It lists rejected rows, rows that were passed over, columns that nobody uses and the first results. The exit code is 2 if a row was rejected. Then one person registers the mapping, after its source, and another activates it:

```sh
atlas register-mapping "Example organisation" example/layouts/semicolon/activity.mapping.json "First person"
atlas activate-mapping "Example organisation" semicolon-activity 1 "Which authorised sample, and where its notes are" "Second person"
atlas mappings "Example organisation"
```

Under **Session files** such an export is now added like any other file. Atlas recognises it by its columns, and asks if several mappings fit. **Files in another layout** shows each row as it was sent beside what Atlas made of it. If a row is rejected, the session waits until the export or the mapping is corrected. In a run, every source row leads to the row that was sent.

A changed mapping needs a new version and a new activation. Files that wait in a session and were read with the version before have to be read again with **Read again** under **Session files**. What was imported stays as it is. To go back to an earlier version, activate it again. The operations are listed under [data integration](spec/05-data-integration.md#mapping).

### On a page

Under **Mappings** the same can be done without writing a file. The source has to be registered first.

1. **Write a mapping**: choose the source, the input and a name, then a sample export. Atlas shows its columns and their values.
2. Say for each Atlas field where it comes from. If the export mixes trades and payments, add a kind of row for each.
3. The result is below and follows every change. What is not decided yet is listed and stays empty.
4. **Save** it. Nobody uses this draft.
5. Another person opens it, reads it as sentences, chooses a sample of their own and enters the evidence. **Activate** only works if every row of that sample could be read.

A mapping is for every book of the organisation. Saving and activating therefore need the Operations role on all of them. To see mappings, the role on one is enough. Samples are not stored, but the name and checksum of the one used to activate are kept with the evidence. To change a mapping, open it and save the next version. What is not saved is lost when the page is closed, and Atlas asks before a link leaves it.

A mapping cannot be switched off without activating another version, and a draft cannot be deleted. **On the command line the two people are names that somebody typed**, and no sample is asked for. On the page they are the people who signed in.

## Instruments

One file calls a share by its ISIN, another by its ticker. Under **Instruments** Operations says which names belong together, so that they are one holding.

1. **Propose an instrument**: its ID in Atlas, where it trades, and each name with its first and last day. If files with the Atlas columns already use an ID, take that one. It never changes.
2. Another person opens it, compares it with evidence and confirms it.
3. In the mapping of the export, set **Instrument id** to **Looked up by its name in the export**. Say whether the column holds an ISIN, a ticker, a FIGI or a code of the source. A ticker also needs its exchange.

| Situation | What happens |
|---|---|
| A name is unknown | The row is rejected, and the name is listed under **Instruments**. Say which instrument it is, have it confirmed, then **Read again** under **Session files** |
| A ticker changes | Propose a change: end the old name, and add the new one from the next day. The holding stays the same |
| A ticker is used by another company later | Two instruments may have the same name at different times. The date of the row decides |
| Two instruments have the name at the same time | Refused when it is proposed or confirmed |
| A price is found by its ISIN | Refused. A price needs its exchange |
| An instrument changes while a file waits | The file has to be read again. Finished imports and reports stay as they are |

- **Rights:** instruments are for every book of the organisation, so changing them needs the Operations role on all of them.
- **Incidents:** a scheduled book gets one for each unknown name in an open session.
- **Limits:** files with the Atlas columns are not looked up, and every session still needs its instrument file. `preview-mapping` has no database, so it refuses such a mapping. Use the sample on the page instead.
- **Going back to the release before:** it can read neither such a mapping nor a manifest made with one.

The names are typed by people. Atlas does not check them with an exchange or a provider. The reasons are in [the decision](adr/0025-instruments.md).

## Exchange rates

Atlas can download the euro reference rates for dollars and pounds from the European Central Bank. It asks nobody until this is turned on:

```sh
atlas collect-rates "Example organisation" 2024-12-20
```

From then on `atlas serve` contacts `data-api.ecb.europa.eu` by itself, and so does `atlas check`. Each request holds the two currencies and the days, and nothing about you. The European Central Bank sees your internet address. `atlas stop-rates "Example organisation"` ends it, and what was downloaded stays.

**Exchange rates** in the browser shows a month at a time. A day has its rates or the reason for none:

| State | Meaning |
|---|---|
| Closed, no rate | A weekend, or a day on which the payment system TARGET is closed |
| Missing | There should be a rate. Atlas asks every half hour and fills nothing in |
| Not published yet | The rates come around 16:00 in Frankfurt |
| Not collected | Before the first day, or while this was off |

- **Changed rates:** each download goes back 30 days and compares. A changed rate is added and the earlier one stays visible. Runs whose files hold the earlier one are marked, and their figures stay as they were. To compare older days too, run `collect-rates` again.
- **Incidents:** a scheduled book gets one if a rate is missing two hours before its files are due, and one for each current run that used a changed rate.
- **Health:** `atlas status` counts the latest download as a failed job if it failed.
- **Going back to the release before:** it does not know these two kinds of incidents. Run `stop-rates` and then `atlas check` first, which closes them.
- **Use:** reports still take their rates from their own files. The downloaded ones are for comparison.

The European Central Bank publishes these rates for information only. The reasons are in [the decision](adr/0024-ecb-rates.md).

## Registered sources

A check is worth as much as the source of its control. Register who operates each source, which system it is and what it rests on. The examples are fabricated:

```sh
atlas register-source "Example organisation" example/sources/order-system.json "First person"
atlas register-source "Example organisation" example/sources/custodian.json "First person"
atlas confirm-source "Example organisation" "Fabricated custodian" 1 "Where the evidence is kept" 2027-06-30 "Second person"
atlas confirm-source "Example organisation" "Fabricated order system" 1 "Where the evidence is kept" 2027-06-30 "Second person"
atlas sources "Example organisation"
```

| Field | Meaning |
|---|---|
| `name` | Exactly what manifests give as `producing_system`. Case does not matter |
| `operator` | The firm that runs it. The same operator on both sides is the same party |
| `system` | The system behind it. Two names for one system share a source |
| `upstreams` | Every source its records rest on, also indirectly. Atlas cannot find these out |
| `roles` | What it may supply. It counts for nothing else |
| `basis`, `time_zone`, `licence` | Kept for later use. They decide nothing yet |

A confirmation ends after 12 months at the latest. To end one early, confirm again with an earlier day. A changed declaration needs a new version and a new confirmation. **The two people are names that somebody typed.** Atlas records them and cannot check them until administrators sign in.

Each run keeps the levels of the moment it was calculated. If they have changed since, its page and its published report show both. Runs from before version 12 of the database have none.

## Vulnerabilities and API changes

GitHub runs these checks for every pull request and every push to `main`. Both need Docker and stop with an exit code other than 0.

```sh
docker compose -f infra/compose.yaml build app
checks/scan.sh atlas-dev
checks/check-api.sh origin/main
```

**A finding with a fix:** build again with `--no-cache` for a system package, or raise the version of a library. **Without a fix:** find out whether Atlas can be reached through it. If not, add it to `checks/accepted-findings.json` with the reason and a date at most 90 days away. After that date the check fails again.

**A breaking API change on purpose:** write its two lines from the output as one line into `checks/accepted-api-changes.txt`.

## Benchmark

Times one generated book of 100, 1,000, 10,000 and 16,000 holdings. The last is the most that the row limit allows. It needs Docker and about 7 minutes. Leave the computer alone while it runs. On an Apple M2 Pro with 1 GB for the server, a book of 10,000 holdings was calculated and stored in 0.6 s and its value bridge took 0.4 s (medians).

```sh
cd backend
./mvnw -B -o verify -Dtest=None -Dit.test=HoldingsBenchmark -Dsurefire.failIfNoSpecifiedTests=false
# Only some sizes, or another heap
./mvnw -B -o verify -Dtest=None -Dit.test=HoldingsBenchmark -Dsurefire.failIfNoSpecifiedTests=false -Dbenchmark.sizes=100,1000 -Dbenchmark.heap=2g
```

The tables, the raw figures and every query plan are written to `backend/target/benchmark`. The files are the same every time, but the times depend on the computer.
