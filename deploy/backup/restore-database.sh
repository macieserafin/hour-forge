#!/bin/sh
set -eu

dump=$1
shift
restore_options=""
if [ "${1:-}" = "--test-database" ]; then
    restore_options="--no-owner --no-acl"
    shift
fi
sql=$(mktemp)
trap 'rm -f "$sql"' EXIT

# Materialize the SQL first so a failure in pg_restore cannot leave psql with an incomplete dump.
# Intentional word splitting for the two fixed test-only switches.
# shellcheck disable=SC2086
pg_restore --clean --if-exists --exit-on-error $restore_options --file="$sql" "$dump"
psql --no-psqlrc --no-password --single-transaction --set=ON_ERROR_STOP=1 "$@" \
    --file="$sql" --file=/usr/local/share/hourforge/restore-security.sql
