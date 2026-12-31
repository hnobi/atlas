# Hosting a test on Google Cloud

`infra/cloud` describes a small test environment in London for invited people and fabricated data. **It has not been created anywhere yet.** What it would run was tried on a laptop against a database set up in the same way.

It is not for real records. Those have [conditions](spec/11-security.md#before-real-records-are-accepted-online) of their own.

## What it creates

| Part | Choice |
|---|---|
| Atlas | One Cloud Run service. It stops about 15 minutes after the last request, and there is never a second one |
| Database | The smallest Cloud SQL with PostgreSQL 17, seven daily backups, protected against deletion. It has no public address, and connections are encrypted |
| Jobs | `atlas-migrate`, `atlas-account`, `atlas-example`, and `atlas-command` for every other command |
| Secrets | Passwords made by Terraform and stored in Secret Manager only, not in its state |
| Warnings by e-mail | An error in the log, more than 6 hours of running time in a day, and half, 80% and all of the budget |

## Cost

**The database costs money all the time, the service only while it runs.** The estimate and its assumptions are in the [deployment specification](spec/12-deployment.md#cost). Look the prices up for London in Google's calculator before you start.

**The budget warns and does not stop anything.** The address is public, and any visitor or search robot wakes the service for at least 15 minutes. If it never slept, it would cost several times the budget. To stop it at once:

```sh
gcloud run services update atlas --region europe-west2 --ingress internal
```

## Check without an account

```sh
checks/check-cloud.sh
```

## Create it

You need an empty Google Cloud project with billing, `gcloud` signed in with `gcloud auth application-default login`, Terraform 1.11 or newer, and a private bucket for its state. Everything from step 2 on costs money.

**1. Settings.** Git ignores this file:

```sh
cat > infra/cloud/terraform.tfvars <<'END'
project         = "YOUR-PROJECT"
billing_account = "000000-000000-000000"
alert_email     = "you@example.com"
END
gcloud config set project YOUR-PROJECT
gcloud services enable cloudresourcemanager.googleapis.com serviceusage.googleapis.com
terraform -chdir=infra/cloud init -backend-config=bucket=YOUR-STATE-BUCKET -backend-config=prefix=atlas-test
```

**2. Everything but Atlas.** Read the plan before you agree. The database takes about ten minutes.

```sh
terraform -chdir=infra/cloud apply
```

**3. Sign-in.** In the Google console under *Google Auth Platform*, create a client of the type *Web application*. Its return address is what `terraform -chdir=infra/cloud output sign_in_return_address` prints. Leave the app in *Testing* and add the invited people as test users, so nobody else can sign in. Store the client's secret without showing it:

```sh
read -rs SECRET && printf '%s' "$SECRET" | gcloud secrets versions add atlas-sign-in --data-file=-; unset SECRET
```

**4. The image.** Built for Google's processors, scanned, and named by its digest:

```sh
IMAGE=$(terraform -chdir=infra/cloud output -raw registry)
gcloud auth configure-docker europe-west2-docker.pkg.dev
docker buildx build --platform linux/amd64 --load -f infra/Dockerfile -t "$IMAGE:$(git rev-parse --short HEAD)" .
checks/scan.sh "$IMAGE:$(git rev-parse --short HEAD)"
docker push "$IMAGE:$(git rev-parse --short HEAD)"
```

Add the digest that `docker push` prints, and the ID of the client, to `terraform.tfvars`:

```
image          = "europe-west2-docker.pkg.dev/YOUR-PROJECT/atlas/atlas@sha256:…"
sign_in_client = "….apps.googleusercontent.com"
```

**5. The database, then Atlas.** The jobs have to exist before they can run, and the server refuses to start before they have. So the first `apply` creates only the jobs:

```sh
terraform -chdir=infra/cloud apply -target=google_cloud_run_v2_job.atlas
for job in migrate account example; do gcloud run jobs execute atlas-$job --region europe-west2 --wait; done
terraform -chdir=infra/cloud apply
checks/smoke.sh "$(terraform -chdir=infra/cloud output -raw address)"
```

## Give people access

Someone who signs in sees no book until they get a role. Atlas knows them by a number from Google, which they find after signing in at `/v1/me`. Then:

```sh
gcloud run jobs execute atlas-command --region europe-west2 --wait \
  --args="grant,Example organisation,Training mandate,THEIR-NUMBER,ANALYST"
```

The roles are `OPERATIONS`, `ANALYST`, `REVIEWER` and `PORTFOLIO_MANAGER`. The person who approves must be a different one from the person who submitted. `revoke` takes the same words.

## Update

Repeat step 4. Then change the digest and run the jobs before the new server starts:

```sh
gcloud sql backups create --instance atlas
terraform -chdir=infra/cloud apply -target=google_cloud_run_v2_job.atlas
gcloud run jobs execute atlas-migrate --region europe-west2 --wait
terraform -chdir=infra/cloud apply
checks/smoke.sh "$(terraform -chdir=infra/cloud output -raw address)"
```

## Remove it

This deletes the database with its backups and cannot be undone. Set both `deletion_protection` settings in `database.tf` to `false`, then:

```sh
terraform -chdir=infra/cloud apply && terraform -chdir=infra/cloud destroy
```
