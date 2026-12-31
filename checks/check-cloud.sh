#!/bin/sh
# Checks the Google Cloud files in infra/cloud, without a Google account and without creating anything.
set -eu
cd "$(dirname "$0")/.."
tool=hashicorp/terraform:1.17.3@sha256:6d6999dfef9c3b8c2e2b34bd13cd8c5f856b17565933d505c62add4893891a0f
docker run --rm -v "$PWD:/repo:ro" -w /repo/infra/cloud -e TF_DATA_DIR=/tmp/terraform -e TF_IN_AUTOMATION=1 \
  --entrypoint sh "$tool" -euc '
    terraform fmt -check -diff -recursive
    terraform init -backend=false -input=false -lockfile=readonly -no-color > /tmp/init || { cat /tmp/init; exit 1; }
    terraform validate -no-color
    terraform test -no-color'
