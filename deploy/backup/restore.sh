#!/bin/sh
# Restores a snapshot (default: the latest) into the database named by PGDATABASE, replacing its contents.
# Run with the backend stopped (see docs/operations/restore.md):
#   docker compose stop backend
#   docker compose run --rm --no-deps restore [snapshot-id]
#   docker compose up -d
# Objects are restored with their owner and grants, so the migration and application accounts keep their roles.
set -eu

: "${PGHOST:?}" "${PGDATABASE:?}" "${PGUSER:?}" "${PGPASSWORD:?}" "${RESTIC_REPOSITORY:?}" "${RESTIC_PASSWORD:?}"
snapshot="${1:-latest}"

echo "Restoring snapshot $snapshot of $PGDATABASE into $PGHOST/$PGDATABASE as $PGUSER."
started=$(date +%s)
dump=$(mktemp)
trap 'rm -f "$dump"' EXIT
restic dump --tag database "$snapshot" "/$PGDATABASE.dump" > "$dump"
restore-database.sh "$dump" --dbname "$PGDATABASE"
echo "Restored in $(( $(date +%s) - started ))s."
