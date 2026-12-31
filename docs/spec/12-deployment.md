# Google Cloud deployment

Status: the test environment is written in `infra/cloud` and explained in [Hosting](../07-hosting.md). Nothing has been provisioned. The rest is design only.

## Fit of the present container

| Topic | Today | Needed |
|---|---|---|
| Image | One container with server and browser app, not root, no settings inside | Keep |
| Address | `127.0.0.1` unless `ATLAS_LISTEN=container` | Set it. Cloud Run needs `0.0.0.0` |
| Port | `ATLAS_PORT`, else `PORT`, else 8080 | Built |
| HTTPS | Ends at Cloud Run, the container sees HTTP. Outside `local`, Atlas takes the scheme from the proxy, and [nothing else](../adr/0016-trust-only-the-scheme.md) | Built. The address that Cloud Run calls from must be a private one, which only a deployment can show |
| Sessions | In memory | One instance, until sessions are in PostgreSQL. Cloud Run's affinity is only best effort |
| Worker and schedule | Threads that run without requests | Instance-based billing. With request-based billing the CPU is taken away between requests |
| Upload | Up to 30 MB per request outside `local`, else 64 MB | Cloud Run accepts 32 MiB over HTTP/1. Later upload file by file |
| Memory | Java takes a quarter of the container by default | Set in `infra/cloud`: 2 GiB with `-XX:MaxRAMPercentage=60`. The benchmark used a 1 GB heap |
| Folder inbox | A local folder | Not available. The file system is memory and is lost. Use uploads, later a bucket |
| Shutdown | Requests, worker and schedule share 6 s. No further run is started | Built. Cloud Run allows 10 s for everything. A lease covers a run that is not finished |
| Health | `/health/live` and `/health/ready` | Built |
| Start | Contacts the database and the identity provider, and waits for the database for `ATLAS_DB_WAIT` | Built. The startup probe allows four minutes, because a new container may need one or more to reach the network |
| Database | URL, user, password, pool of `ATLAS_DB_POOL` | Built: a [private address](../adr/0019-private-database-address.md), pool of 5 |
| Migration | `atlas migrate` as the owner, `atlas serve` as a member of `atlas_app` | Built as jobs. `infra/server-account.sql` creates the server's account with SQL, because accounts made in the Google console may do more than Atlas accepts |

## Architecture

```mermaid
flowchart LR
    U[Browser] -->|HTTPS| R[Cloud Run service<br/>Atlas, 1 instance]
    R --> S[(Cloud SQL<br/>PostgreSQL 17)]
    R --- SM[Secret Manager]
    R --- ID[OpenID provider]
    R --> L[Cloud Logging and Monitoring]
    J[Cloud Run job<br/>migrate, verify] --> S
    G[GitHub Actions] -->|identity federation| AR[Artifact Registry]
    AR --> R
    AR --> J
    G --> J
    G --> R
    CS[Cloud Storage<br/>exported backups] --- S
```

**Worker placement.** Keep it in the service, with instance-based billing. The code already works that way, and leases make a lost instance harmless.

| Option | Verdict |
|---|---|
| Service, instance-based billing | **Chosen** |
| Service with request-based billing | Jobs would stall between requests |
| Separate worker pool | Generally available since April 2026, and clean. Always on, so it costs more than it saves now. Next step if web and worker need separate scaling |
| Cloud Run job per calculation | Start-up time for each run, and a second queue |

## Environments

| | Local | Test and demonstration | Operational |
|---|---|---|---|
| Project | None | `atlas-demo` | `atlas-ops`, separate |
| Data | Fabricated | Fabricated, resettable | Real, after the [conditions](11-security.md#before-real-records-are-accepted-online) |
| Sign-in | Development provider | Google, invited people. Later visitor sandboxes | The firm's provider |
| Instances | Compose | 0 to 1 | Exactly 1 |
| Database | Container | `db-f1-micro` | Dedicated, backups with point-in-time recovery |
| Schedule | On | Off | On |

**Region:** London (`europe-west2`). An existing Google Cloud organisation, billing account and Terraform state bucket are reused. Projects are separate.

### Demonstration

**First step: invited testers.** Google sign-in, grants by an administrator, fabricated data. It proves hosting with the least new code.

**Second step: open demonstration.** "Try Atlas" creates a sandbox: an organisation with a book, four personas and prepared files. The visitor changes persona from a menu, so they can see that the analyst cannot approve. Rules:

- Personas exist only when `ATLAS_ENVIRONMENT=demo`, and the operational image refuses that setting if the database was not created as a demonstration.
- Personas are separate subjects inside one sandbox, so the second-person rule really applies.
- Sandboxes expire after 24 hours. As history is append-only, expiry removes the whole database content: a nightly job creates a fresh database and switches to it.
- Limits: 20 sandboxes an hour per address, 5 calculations per sandbox and minute, 5 MB per upload, 50 active sandboxes.
- Every page says that data is fabricated and that real records must not be uploaded.

With no visitors the service stops. Sign-ins and unfinished sandboxes in memory end, and a queued calculation continues at the next visit. That is acceptable here and not in the operational environment.

## Pipeline

```mermaid
flowchart LR
    PR[Pull request] --> T[Existing checks<br/>+ API compatibility<br/>+ upgrade test]
    T --> M[Merge to main]
    M --> B[Build image once]
    B --> SC[Scan image and dependencies]
    SC --> P[Push by digest]
    P --> BK[Backup]
    BK --> MG[Migrate job]
    MG --> RC[Recalculate stored runs]
    RC --> DT[Deploy without traffic]
    DT --> SM[Smoke test on its own URL]
    SM --> SW[Move traffic]
    SW -->|failure| RB[Traffic to previous revision]
```

Built and [off until it is turned on](../07-hosting.md#release-a-new-version). See decision [0020](../adr/0020-release-in-steps.md).

- GitHub signs in through workload identity federation, limited by numeric repository ID and to `main`. No service account keys exist.
- Four service accounts: deploy, runtime, migrate, and one for Terraform run by a person.
- The operational environment uses the same digest, after approval in a GitHub environment.
- The smoke test does not sign in, because the pipeline would need the password of a Google account. A job recalculates every stored run instead, before the new release starts.
- A revision without traffic still runs its worker. That is safe through leases, and is one more reason why schemas must stay compatible with the previous release.
- Rolling back moves traffic. It never reverses a migration.
- Terraform holds projects, database, service, accounts, secrets' names (not values), alerts and budget.

## Cost

List prices read on 31 December 2026, in US dollars, before tax, for 730 hours. Google lists London in its higher Cloud Run price tier. The London rates could not be read, because the pages choose the region in a menu. The table therefore uses the default rates shown, and the budget below adds a margin. **Check London in the pricing calculator before provisioning.**

| Item | Rate | Demo, stops when idle | Demo, always on | Operational, one zone | Operational, two zones |
|---|---|---|---|---|---|
| Cloud Run CPU, 1 vCPU | $0.000018/s | 0 within 66 free hours | 47.30 | 47.30 | 47.30 |
| Cloud Run memory, 2 GiB | $0.000002/GiB-s | 0 within 62 free hours | 10.51 | 10.51 | 10.51 |
| Free tier | per billing account | | −5.22 | −5.22 | −5.22 |
| Cloud SQL | see below | 7.67 | 7.67 | 49.31 | 98.62 |
| SSD | $0.17/GiB, doubled for two zones | 1.70 (10 GiB) | 1.70 | 3.40 (20 GiB) | 6.80 |
| Backups | $0.08/GiB | 0.80 | 0.80 | 3.20 (40 GiB) | 3.20 |
| Images | $0.10/GiB after 0.5 | 0.25 | 0.25 | 0.25 | 0.25 |
| Secrets, scheduler | | about 0 | about 0 | about 1 | about 1 |
| **Per month** | | **about $10** | **about $63** | **about $110** | **about $162** |

Cloud SQL is `db-f1-micro` at $0.0105 an hour for the demonstration, and 1 vCPU with 3.75 GiB at $0.0675 an hour for operations. Shared-core machines are outside Google's service agreement and are for testing only. Not included: network traffic, logs above the free amount, market data licences, a domain and support.

**Idle cost of the demonstration is the database, about $10 a month.** The first request after a pause waits for Java to start. That time has not been measured.

**Minimum for online testing:** one Cloud Run service, one `db-f1-micro`, Artifact Registry, Secret Manager, one migrate job and a budget alert. No load balancer, bucket, scheduler, VPC connector or custom domain.

### Fitting £20 to £30 a month

A margin of 40% for London is assumed below, and $1 as £0.80. Both are assumptions, not quoted prices.

| Option | Per month | Fits | What it means |
|---|---|---|---|
| **Stops when idle, up to about 60 hours of use** | about £12 | **Yes** | Recommended for the test and demonstration |
| The same, 200 hours of use | about £24 | Yes | Each extra hour is about £0.09 |
| Always on, small database | about £70 | No | Only needed for a schedule that must run at any time |
| One small virtual machine with Compose | not priced yet | Perhaps | Always on, but patches, certificates, backups and restarts are our work |
| Private operation, dedicated database | about £125 | **No** | Real records should not use a shared-core database, which has no service agreement |

**What stopping when idle costs in behaviour:**

- The worker and the schedule run only while an instance is up. A queued calculation continues at the next visit. No result is lost, because the queue is in PostgreSQL.
- Ingestion at fixed times needs a wake-up call. One Cloud Scheduler job a day (three are free) can call the service, which stays up for some minutes and does the waiting work. That call needs its own authenticated address. The test environment has no schedule and does not need it.
- The first page after a pause waits for Java to start. In-memory sign-ins end.
- One instance with a pool of 5 connections stays well below the database's default of about 25.

A budget alert warns and does not stop spending. The instance limit of 1 is the real ceiling, which is the price of "always on". Any visitor or robot wakes the service for at least 15 minutes, so a warning also comes after 6 hours of running time in a day.

**No check from outside.** Google's uptime checks come at least every 15 minutes, and an idle instance stays for up to 15. The service would never stop.

**The database is the least certain price.** Other sites that list Google's prices disagree about `db-f1-micro` in London, between about $9 and $16 a month. With the higher one and a disk of 10 GiB, the idle cost is about £15 instead of £8.
