#!/bin/sh
# Looks for known vulnerabilities in a built image and in the packages of the browser app. Stops at a serious one.
# Usage: checks/scan.sh <image>
# The scanner gets copies to read. It has no access to Docker, to the repository or to any secret.
set -eu
cd "$(dirname "$0")/.."
image=${1:?Give the image to scan}
scanner=anchore/grype:v0.124.0@sha256:4a04a5aa499cf7b31034a7a64adc098d642ab35b76535db878503dfacf8e9a77
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/image" "$work/browser" "$work/database" "$work/tmp"
docker save "$image" -o "$work/image/image.tar"
cp frontend/package-lock.json "$work/browser/"
echo spring-boot postgresql musl > "$work/image/expected.txt"
echo react > "$work/browser/expected.txt"
scan() { # <folder> <what to scan in it>
  docker run --rm --user "$(id -u):$(id -g)" --cap-drop ALL --security-opt no-new-privileges \
    -e GRYPE_DB_CACHE_DIR=/database -e GRYPE_DB_REQUIRE_UPDATE_CHECK=true -e GRYPE_CHECK_FOR_APP_UPDATE=false \
    -e HOME=/tmp -v "$work/database:/database" -v "$work/tmp:/tmp" -v "$work/$1:/scan" "$scanner" "$2" \
    -o json=/scan/matches.json -o cyclonedx-json=/scan/contents.json
}
scan image docker-archive:/scan/image.tar
scan browser dir:/scan
python3 checks/findings.py checks/accepted-findings.json "$work/image" "$work/browser"
