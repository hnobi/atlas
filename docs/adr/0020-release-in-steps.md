# 0020. Release in steps, with a script that people and the pipeline share

Status: accepted. Not used on Google Cloud yet

## Context

A bad release must never be seen, and going back must be quick. The pipeline needs access to Google Cloud, and a stored key would be the most valuable secret of the project.

## Decision

`infra/deploy.sh` does a release: backup, migration, recalculation of every stored run with the new program, start without visitors, smoke test, then visitors. The checks on GitHub call the same script after a merge. A person can call it too.

GitHub proves with a short-lived token which repository, branch and workflow is asking. Google accepts one combination and no key exists. The repository is named by its number, because a name can be taken over.

The smoke test does not sign in. That would need a Google account whose password the pipeline knows. `atlas verify` runs as a job instead and compares every stored run byte for byte.

Terraform makes the service and its settings. After the first release it leaves the image and the visitors alone.

## Consequences

- Going back is one command and moves visitors only. A migration stays, so each release has to work with the database of the next one. A test holds this release to it.
- The old server runs while the database is migrated. PostgreSQL refuses a prepared query once if a column was added, so the driver is set to ask again (`autosave=conservative`). Without it, people would see errors during such a release.
- Whoever can change `main` can reach the data, because the pipeline can start any image with the rights of the owner.
- The new server's worker calculates before anybody can reach it. It starts only after the recalculation has passed.
- Everyone has to sign in again after a release, because sessions are in memory.
- After a changed setting in Terraform, the script has to run once more.

## Alternatives considered

- **Terraform releases too.** One tool, but it cannot test between start and visitors.
- **Google Cloud Deploy.** Made for this, and one more service to learn for a single environment.
- **Google's actions for GitHub.** Good, and they run with our access. The three commands they replace come with `gcloud`.

## Reconsider when

There is a second environment, or releases need the approval of a second person.
