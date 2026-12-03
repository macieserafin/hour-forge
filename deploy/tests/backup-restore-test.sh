#!/usr/bin/env bash
# Exercises the production backup and restore entrypoints against an isolated database with synthetic data.
set -euo pipefail
postgres_image=${1:?Pass the built PostgreSQL image}
backup_image=${2:?Pass the built backup image}
repo=$(cd "$(dirname "$0")/../.." && pwd)
test_id="hourforge-restore-test-$$"
database="$test_id-db"

cleanup() {
    docker rm -f "$database" >/dev/null 2>&1 || true
    docker volume rm "$test_id" >/dev/null 2>&1 || true
    docker network rm "$test_id" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker network create --internal "$test_id" >/dev/null
docker volume create "$test_id" >/dev/null
docker run -d --name "$database" --network "$test_id" --tmpfs /var/lib/postgresql \
    -e POSTGRES_PASSWORD=test-admin -e POSTGRES_DB=hourforge "$postgres_image" >/dev/null
db() { docker exec -i "$database" psql --no-psqlrc -qtAX -v ON_ERROR_STOP=1 -U postgres -d hourforge "$@"; }
for (( attempt=0; attempt<60; attempt++ )); do
    if docker exec "$database" pg_isready -h 127.0.0.1 -U postgres -d hourforge >/dev/null; then break; fi
    sleep 1
done
docker exec "$database" pg_isready -h 127.0.0.1 -U postgres -d hourforge >/dev/null

docker run --rm --network "$test_id" --entrypoint /bin/sh \
    -v "$repo/backend/docker/postgres/01-create-app-user.sh:/provision.sh:ro" \
    -e PGHOST="$database" -e POSTGRES_USER=postgres -e POSTGRES_DB=hourforge -e PGPASSWORD=test-admin \
    -e DB_USERNAME=hourforge -e DB_PASSWORD=test-app \
    -e MIGRATION_DB_USERNAME=hourforge_migrator -e MIGRATION_DB_PASSWORD=test-migrator \
    -e BACKUP_DB_USERNAME=hourforge_reader -e BACKUP_DB_PASSWORD=test-reader "$postgres_image" /provision.sh >/dev/null

db <<'SQL'
SET ROLE hourforge_migrator;
CREATE TABLE example_work (name text);
INSERT INTO example_work VALUES ('keep');
CREATE TABLE spring_session (id int PRIMARY KEY);
CREATE TABLE spring_session_attributes (session_id int REFERENCES spring_session(id) ON DELETE CASCADE);
CREATE TABLE email_tokens (id int);
CREATE TABLE oauth_states (id int);
CREATE TABLE known_devices (id int);
CREATE TABLE outgoing_emails (id int);
CREATE TABLE team_invites (revoked_at timestamptz);
INSERT INTO spring_session VALUES (1);
INSERT INTO spring_session_attributes VALUES (1);
INSERT INTO email_tokens VALUES (1);
INSERT INTO oauth_states VALUES (1);
INSERT INTO known_devices VALUES (1);
INSERT INTO outgoing_emails VALUES (1);
INSERT INTO team_invites VALUES (NULL);
SQL
[[ $(db -c "SELECT has_table_privilege('hourforge_reader', 'example_work', 'SELECT')
    AND NOT has_table_privilege('hourforge_reader', 'example_work', 'INSERT,UPDATE,DELETE,TRUNCATE')
    AND NOT has_schema_privilege('hourforge_reader', 'public', 'CREATE')") == t ]]

backup_container() {
    local user=$1 password=$2 script=$3
    shift 3
    docker run --rm --network "$test_id" --entrypoint "$script" \
        -v "$test_id:/repository" -e PGHOST="$database" -e PGDATABASE=hourforge -e PGUSER="$user" -e PGPASSWORD="$password" \
        -e RESTIC_REPOSITORY=/repository -e RESTIC_PASSWORD=test-restic "$backup_image" "$@"
}
backup_container hourforge_reader test-reader /usr/local/bin/backup.sh once
db -c "UPDATE example_work SET name = 'after-backup'"
backup_container hourforge_migrator test-migrator /usr/local/bin/restore.sh latest

[[ $(db -c "SELECT name FROM example_work") == keep ]]
[[ $(db -c "SELECT (SELECT count(*) FROM spring_session)
    + (SELECT count(*) FROM spring_session_attributes) + (SELECT count(*) FROM known_devices)
    + (SELECT count(*) FROM oauth_states) + (SELECT count(*) FROM email_tokens)
    + (SELECT count(*) FROM outgoing_emails) + (SELECT count(*) FROM team_invites WHERE revoked_at IS NULL)") == 0 ]]
echo "PASS: read-only backup and sanitized restore"
