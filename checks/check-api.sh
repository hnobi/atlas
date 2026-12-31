#!/bin/sh
# Compares the API description with an earlier one and stops at a change that could break a program that uses it.
# Usage: checks/check-api.sh <commit>
# To make such a change on purpose, write its two lines from the output as one into checks/accepted-api-changes.txt:
#   GET /v1/books/{bookId} removed the optional property `name` from the response with the `200` status
set -eu
cd "$(dirname "$0")/.."
commit=${1:?Give the commit to compare with}
tool=tufin/oasdiff:v1.46.0@sha256:67581554d27e2ea46d16723da327be473d4d5480541f57dabb91fee8a7ae06cf
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
git show "$commit:frontend/api/openapi.json" > "$work/before.json"
cp frontend/api/openapi.json "$work/after.json"
cp checks/accepted-api-changes.txt "$work/accepted.txt"
# The tool lets a field disappear if it was optional. In Atlas many warnings about a figure are such fields.
cp checks/api-severity.txt "$work/severity.txt"
docker run --rm --user "$(id -u):$(id -g)" --network none --cap-drop ALL -v "$work:/api:ro" "$tool" breaking /api/before.json /api/after.json \
  --fail-on WARN --severity-levels /api/severity.txt --err-ignore /api/accepted.txt --warn-ignore /api/accepted.txt
