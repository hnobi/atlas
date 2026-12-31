#!/bin/sh
# Asks a deployed Atlas a few questions from outside, without signing in. Changes nothing.
# Usage: checks/smoke.sh https://atlas-123.europe-west2.run.app
# Options for curl, such as a private certificate, go into CURL_OPTIONS.
set -eu
site=${1:?Give the address, starting with https://}
site=${site%/}
case $site in https://*) ;; *) echo "The address must start with https://"; exit 2 ;; esac
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failed=0

# shellcheck disable=SC2086 # Several options are meant to be several words.
ask() { curl -sS -m 20 ${CURL_OPTIONS:-} -D "$work/head" -o "$work/body" -w '%{http_code}' "$@" 2>"$work/error" || true; }
header() { tr -d '\r' < "$work/head" | grep -i "^$1:" || true; }
check() { # <what is expected> <command that is true if so>
  if eval "$2"; then echo "ok      $1"; else echo "FAILED  $1"; failed=1; fi
}

# The first request after a pause waits for Java and for the network of the database.
status=
for _ in $(seq 24); do
  status=$(ask "$site/health/ready")
  [ "$status" = 200 ] && break
  sleep 10
done
check "Atlas and its database answer" '[ "$status" = 200 ]'
[ "$failed" = 0 ] || { cat "$work/error"; exit 1; }

status=$(ask "$site/")
check "The start page is there" '[ "$status" = 200 ] && grep -q "<title>Atlas" "$work/body"'
check "Browsers are told to use HTTPS only" 'header strict-transport-security | grep -q max-age='

status=$(ask "$site/v1/me")
check "A stranger sees nothing" '[ "$status" = 401 ] && grep -q SIGN_IN_REQUIRED "$work/body"'

status=$(ask -H 'X-Forwarded-Host: elsewhere.example' "$site/oauth2/authorization/atlas")
to=$(header location | sed 's|%3[Aa]|:|g; s|%2[Ff]|/|g')
check "Sign-in leads to an https address elsewhere" \
  '[ "$status" = 302 ] && echo "$to" | grep -qi "^location: https://" && ! echo "$to" | grep -qi "^location: $site"'
check "Sign-in returns to this address" \
  'case "$to&" in *"redirect_uri=$site/login/oauth2/code/atlas&"*) true ;; *) false ;; esac'
check "The session cookie is for HTTPS and not for scripts" \
  'header set-cookie | grep -i "^set-cookie: jsessionid" | grep -i secure | grep -qi httponly'
exit "$failed"
