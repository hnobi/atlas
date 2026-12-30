#!/bin/sh
# Runs an Atlas command in the image. The database password may come from a file, so that it is in no setting.
set -eu
if [ -n "${ATLAS_DB_PASSWORD_FILE:-}" ]; then
  ATLAS_DB_PASSWORD=$(cat "$ATLAS_DB_PASSWORD_FILE")
  export ATLAS_DB_PASSWORD
fi
exec java -jar /opt/atlas.jar "$@"
