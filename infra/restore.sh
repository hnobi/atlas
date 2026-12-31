#!/bin/sh
# Restores a backup into a new database and proves it whole. The current database is not touched.
# Usage: infra/restore.sh <file> <new database>, with ATLAS_DB_CONTAINER and the ATLAS_DB_ settings of the owner
set -eu
file=${1:?Give the backup file}
database=${2:?Give a name for the new database}
case $database in
  '' | [!a-z]* | *[!a-z0-9_]*) echo "Use lower-case letters, digits and _ in the name" >&2; exit 2 ;;
esac
if [ "$(openssl dgst -sha256 -r "$file" | cut -d ' ' -f 1)" != "$(cat "$file.sha256")" ]; then
  echo "$file does not match its checksum" >&2
  exit 1
fi
docker exec "$ATLAS_DB_CONTAINER" createdb -U "$ATLAS_DB_USER" "$database" # Fails if it exists.
docker exec -i "$ATLAS_DB_CONTAINER" pg_restore -U "$ATLAS_DB_USER" --dbname="$database" \
  --exit-on-error --single-transaction --no-owner --no-privileges < "$file"
ATLAS_DB_URL="${ATLAS_DB_URL%/*}/$database"
export ATLAS_DB_URL
echo "Restored to $ATLAS_DB_URL. Checking every file and recalculating every run." >&2
atlas() { "${JAVA_HOME:?Set JAVA_HOME}/bin/java" -jar "${ATLAS_JAR:-backend/target/atlas.jar}" "$@"; }
atlas migrate >&2 # A backup holds no rights, and it may come from an older release.
atlas verify
