#!/bin/sh
# Puts a release online. People see it only after it has recalculated the stored runs and answered the smoke test.
# If a step fails, they stay with the release they have, or return to it.
# Usage: infra/deploy.sh <image by digest>, signed in to gcloud with the right project
set -eu
cd "$(dirname "$0")/.."
image=${1:?Give the image by digest}
region=${ATLAS_REGION:-europe-west2}
echo "$image" | grep -Eq '@sha256:[0-9a-f]{64}$' || { echo "Give the image by digest (…@sha256:…)"; exit 2; }

run() { gcloud run "$@" --region "$region" --quiet; }
service() { run services describe atlas --format json | jq -er "$1"; }
step() { echo "== $1"; }

stage=before
finish() {
  code=$?
  [ "$code" = 0 ] && return
  case $stage in
    candidate) run services update-traffic atlas --remove-tags candidate || echo "The tag candidate is still there" ;;
    switched)
      run services update-traffic atlas --to-revisions "$old=100" --remove-tags candidate ||
        echo "RETURNING FAILED. Look at once: gcloud run services describe atlas --region $region" ;;
  esac
  echo "NOT RELEASED. People should see ${old:-the release before}. Migrations are not reversed."
  exit "$code"
}
trap finish EXIT
trap 'exit 130' INT TERM

step "Find the release that people see"
old=$(service '[.status.traffic[] | select(.percent == 100) | .revisionName] | first // error("The traffic is split")')
echo "$old"

step "Back up the database"
gcloud sql backups create --instance atlas --description "Before $image" --quiet

step "Migrate the database"
run jobs update atlas-migrate --image "$image"
run jobs execute atlas-migrate --wait

# Before the server starts, because its worker calculates even if nobody can reach it.
step "Recalculate every stored run with the new release"
run jobs update atlas-check --image "$image"
run jobs execute atlas-check --wait

step "Start the new release where nobody looks"
stage=candidate
run deploy atlas --image "$image" --no-traffic --tag candidate
new=$(service '.status.traffic[] | select(.tag == "candidate") | .revisionName')
checks/smoke.sh "$(service '.status.traffic[] | select(.tag == "candidate") | .url')"

step "Let people see it"
stage=switched
run services update-traffic atlas --to-revisions "$new=100"
checks/smoke.sh "$(service .status.url)"

stage=released
step "Remember the release before, and use the new one for commands"
run services update-traffic atlas --update-tags "previous=$old" --remove-tags candidate
for job in command example; do run jobs update "atlas-$job" --image "$image"; done
echo "RELEASED $new. To go back: gcloud run services update-traffic atlas --region $region --to-tags previous=100"
