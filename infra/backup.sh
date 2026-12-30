#!/bin/sh
# Copies the whole Atlas database to one new file, with its checksum beside it.
# Usage: ATLAS_DB_CONTAINER=atlas-db ATLAS_DB_USER=atlas infra/backup.sh <file> [database]
set -eu
umask 077 # The copy holds everything Atlas does. Only its owner may read it.
file=${1:?Give the file to write}
database=${2:-atlas}
if [ -e "$file" ] || [ -e "$file.sha256" ]; then
  echo "$file or its checksum exists already" >&2
  exit 2
fi
trap 'rm -f "$file.part"' EXIT
docker exec "$ATLAS_DB_CONTAINER" pg_dump -U "$ATLAS_DB_USER" --format=custom --no-owner --no-privileges "$database" > "$file.part"
# Reads the whole copy back, so a broken one is noticed today and not when it is needed.
docker exec -i "$ATLAS_DB_CONTAINER" pg_restore --file=/dev/null < "$file.part"
openssl dgst -sha256 -r "$file.part" | cut -d ' ' -f 1 > "$file.sha256"
mv "$file.part" "$file"
echo "Backed up $database to $file"
