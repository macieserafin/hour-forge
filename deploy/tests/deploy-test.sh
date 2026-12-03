#!/usr/bin/env bash
# Tests deploy/deploy.sh against a real Git repository (a bare "origin" and a "server" clone) with fake docker and curl
# (deploy/tests/fakes). Needs bash, git, flock and GNU coreutils (Linux, as in CI):
#   bash deploy/tests/deploy-test.sh
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
script="$here/../deploy.sh"
fakes="$here/fakes"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0
current=""

fail() {
    echo "  FAIL: $*"
    failures=$((failures + 1))
}
assert_eq() { [[ $1 == "$2" ]] || fail "$3: expected '$2', got '$1'"; }
assert_contains() { [[ $1 == *"$2"* ]] || fail "expected output to contain '$2'"; }
assert_not_contains() { [[ $1 != *"$2"* ]] || fail "expected output not to contain '$2'"; }
calls() { cat "$FAKE_DIR/calls" 2> /dev/null || true; }
env_value() { grep -E "^$1=" "$HOURFORGE_ROOT/deploy/.env" | cut -d= -f2-; }
server_head() { git -C "$HOURFORGE_ROOT" rev-parse HEAD; }
history() { cat "$DEPLOY_STATE_DIR/history.log" 2> /dev/null || true; }

# Writes a Flyway migration into the dev clone (committed by the next commit).
migration() {
    mkdir -p "$dev/backend/src/main/resources/db/migration"
    printf '%s\n' "$2" > "$dev/backend/src/main/resources/db/migration/$1"
}

# Commits the dev clone and pushes it to main (or to the branch given as $2); prints the SHA.
commit() {
    git -C "$dev" add -A
    git -C "$dev" -c user.name=Test -c user.email=test@example.test commit -qm "$1"
    git -C "$dev" push -q origin "HEAD:${2:-main}"
    git -C "$dev" rev-parse HEAD
}

# A fresh world per test: origin with commits C1 and C2 on main, the server checked out at C1 and running it (C1 has
# one migration).
setup() {
    current=$1
    echo "test: $current"
    local t="$work/$current"
    mkdir -p "$t/fake" "$t/state"
    export FAKE_DIR="$t/fake" DEPLOY_STATE_DIR="$t/state" HOURFORGE_ROOT="$t/server"
    export DEPLOY_HEALTH_TIMEOUT=2 DEPLOY_POLL_SECONDS=0.1 DEPLOY_REGISTRY=ghcr.io/example
    git init -q --bare -b main "$t/origin.git"
    git clone -q "$t/origin.git" "$t/dev" 2> /dev/null
    dev="$t/dev"
    mkdir -p "$dev/deploy/monitoring"
    printf '.env\n' > "$dev/deploy/.gitignore"
    echo 'services: {}' > "$dev/deploy/compose.yaml"
    echo 'site v1' > "$dev/deploy/Caddyfile"
    echo 'scrape v1' > "$dev/deploy/monitoring/prometheus.yml"
    migration V1__create.sql 'CREATE TABLE t (id int);'
    C1=$(commit "first")
    echo 'site v2' > "$dev/deploy/Caddyfile"
    C2=$(commit "second")
    git clone -q "$t/origin.git" "$HOURFORGE_ROOT"
    git -C "$HOURFORGE_ROOT" reset -q --hard "$C1"
    {
        echo "# Settings of the stack"
        echo "HOURFORGE_DOMAIN=example.test"
        echo "DB_PASSWORD=do-not-print-me"
        echo "BACKEND_IMAGE=ghcr.io/example/hourforge-backend:$C1"
        echo "FRONTEND_IMAGE=ghcr.io/example/hourforge-frontend:$C1"
        echo "BACKUP_IMAGE=ghcr.io/example/hourforge-backup:$C1"
    } > "$HOURFORGE_ROOT/deploy/.env"
    chmod 600 "$HOURFORGE_ROOT/deploy/.env"
    echo "$C1" > "$DEPLOY_STATE_DIR/deployed-sha"
    (cd "$HOURFORGE_ROOT/deploy" && "$fakes/docker" compose up -d)
    rm -f "$FAKE_DIR/calls"
}

deploy() {
    output=$(PATH="$fakes:$PATH" "$script" "$@" 2>&1)
    status=$?
}

test_rejects_bad_arguments() {
    setup rejects-bad-arguments
    local before
    before=$(cat "$HOURFORGE_ROOT/deploy/.env")
    for argument in "" "abc" "${C2^^}" "${C2:0:39}" "${C2}0" "\$(touch $work/pwned)" "$C2 extra" "--help" \
        "--allow-irreversible" "--allow-irreversible=yes"; do
        deploy "$argument"
        [[ $status -ne 0 ]] || fail "accepted '$argument'"
    done
    deploy "$C2" "$C2"
    [[ $status -ne 0 ]] || fail "accepted two arguments"
    deploy "$C2" --allow-irreversible --force
    [[ $status -ne 0 ]] || fail "accepted an unknown option"
    deploy
    [[ $status -ne 0 ]] || fail "accepted no argument"
    [[ ! -e $work/pwned ]] || fail "an argument was executed"
    assert_eq "$(calls)" "" "docker or curl calls"
    assert_eq "$(cat "$HOURFORGE_ROOT/deploy/.env")" "$before" ".env"
    assert_eq "$(server_head)" "$C1" "server checkout"
}

test_deploys_a_commit_of_main() {
    setup deploys-a-commit-of-main
    deploy "$C2"
    assert_eq "$status" 0 "exit status"
    assert_eq "$(server_head)" "$C2" "server checkout"
    local digest="sha256:${C2}000000000000000000000000"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend@$digest" "BACKEND_IMAGE"
    assert_eq "$(env_value FRONTEND_IMAGE)" "ghcr.io/example/hourforge-frontend@$digest" "FRONTEND_IMAGE"
    assert_eq "$(env_value BACKUP_IMAGE)" "ghcr.io/example/hourforge-backup@$digest" "BACKUP_IMAGE"
    assert_eq "$(env_value CADDY_IMAGE)" "ghcr.io/example/hourforge-caddy@$digest" "CADDY_IMAGE"
    assert_eq "$(env_value POSTGRES_IMAGE)" "ghcr.io/example/hourforge-postgres@$digest" "POSTGRES_IMAGE"
    assert_contains "$(calls)" "--source-digest $C2"
    assert_eq "$(env_value DB_PASSWORD)" "do-not-print-me" "other settings"
    assert_eq "$(head -n 1 "$HOURFORGE_ROOT/deploy/.env")" "# Settings of the stack" "comment line"
    assert_eq "$(stat -c %a "$HOURFORGE_ROOT/deploy/.env")" 600 ".env mode"
    assert_eq "$(cat "$DEPLOY_STATE_DIR/deployed-sha")" "$C2" "state file"
    assert_contains "$output" "snapshot 4f3e2d1c"
    assert_contains "$output" "previous version: $C1"
    assert_not_contains "$output" "do-not-print-me"
    # Backup before anything changes, the configuration is checked, then pull and start.
    local order
    order=$(calls | grep -oE 'once|caddy validate|pull|up -d --no-build$|force-recreate caddy|curl' | paste -sd ' ')
    assert_eq "$order" "once pull caddy validate up -d --no-build force-recreate caddy curl curl" "order of steps"
    assert_contains "$(calls)" "https://example.test/api/config"
}

test_refuses_a_commit_outside_main() {
    setup refuses-a-commit-outside-main
    echo 'site experiment' > "$dev/deploy/Caddyfile"
    local other
    other=$(commit "experiment" experiment)
    deploy "$other"
    [[ $status -ne 0 ]] || fail "deployed a commit outside main"
    assert_contains "$output" "not on main"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(calls)" "" "docker or curl calls"
}

test_stops_when_the_backup_fails() {
    setup stops-when-the-backup-fails
    touch "$FAKE_DIR/backup-fails"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "deployed without a backup"
    assert_contains "$output" "backup failed"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend:$C1" "BACKEND_IMAGE"
    assert_not_contains "$(calls)" "pull"
    assert_not_contains "$(calls)" "up -d"
    # Recorded, so that auto-deploy.sh does not try this commit again.
    assert_contains "$(cat "$DEPLOY_STATE_DIR/history.log")" "failed $C2 none"
}

test_stops_when_attestation_verification_fails() {
    setup stops-when-attestation-verification-fails
    touch "$FAKE_DIR/attestation-fails"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "deployed without verified provenance"
    assert_contains "$output" "provenance could not be verified"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend:$C1" "BACKEND_IMAGE"
    assert_not_contains "$(calls)" "docker compose"
}

test_stops_on_an_invalid_caddyfile() {
    setup stops-on-an-invalid-caddyfile
    echo 'INVALID' > "$dev/deploy/Caddyfile"
    local broken
    broken=$(commit "broken proxy configuration")
    deploy "$broken"
    [[ $status -ne 0 ]] || fail "deployed an invalid Caddyfile"
    assert_contains "$output" "Caddyfile"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(cat "$HOURFORGE_ROOT/deploy/Caddyfile")" "site v1" "Caddyfile on the server"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend:$C1" "BACKEND_IMAGE"
    assert_not_contains "$(calls)" "up -d"
}

test_rolls_back_an_unhealthy_version() {
    setup rolls-back-an-unhealthy-version
    echo "$C2" > "$FAKE_DIR/unhealthy"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "reported success for an unhealthy version"
    assert_contains "$output" "rolling back to $C1"
    assert_contains "$output" "4f3e2d1c"
    assert_contains "$output" "rollback.md"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(cat "$HOURFORGE_ROOT/deploy/Caddyfile")" "site v1" "Caddyfile on the server"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend:$C1" "BACKEND_IMAGE"
    assert_eq "$(env_value BACKUP_IMAGE)" "ghcr.io/example/hourforge-backup:$C1" "BACKUP_IMAGE"
    assert_eq "$(grep -c BACKEND_IMAGE "$FAKE_DIR/running")" 1 "running images"
    grep -q "$C1" "$FAKE_DIR/running" || fail "the previous images are not running again"
    assert_eq "$(cat "$DEPLOY_STATE_DIR/deployed-sha")" "$C1" "state file after a failed deployment"
    assert_eq "$(calls | grep -c 'force-recreate caddy')" 2 "caddy recreated on deploy and on rollback"
}

test_rolls_back_when_the_site_does_not_answer() {
    setup rolls-back-when-the-site-does-not-answer
    touch "$FAKE_DIR/http-fails"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "reported success while the site does not answer"
    assert_contains "$output" "rolling back to $C1"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(env_value FRONTEND_IMAGE)" "ghcr.io/example/hourforge-frontend:$C1" "FRONTEND_IMAGE"
}

test_rolls_back_when_the_pull_fails() {
    setup rolls-back-when-the-pull-fails
    touch "$FAKE_DIR/pull-fails"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "reported success without the images"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend:$C1" "BACKEND_IMAGE"
}

test_restores_image_settings_that_were_not_set() {
    setup restores-image-settings-that-were-not-set
    sed -i '/_IMAGE=/d' "$HOURFORGE_ROOT/deploy/.env"
    (cd "$HOURFORGE_ROOT/deploy" && "$fakes/docker" compose up -d)
    echo "$C2" > "$FAKE_DIR/unhealthy"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "reported success for an unhealthy version"
    if grep -q '_IMAGE=' "$HOURFORGE_ROOT/deploy/.env"; then fail "image settings left in .env after the rollback"; fi
    assert_eq "$(env_value DB_PASSWORD)" "do-not-print-me" "other settings"
}

test_refuses_a_second_deployment_at_the_same_time() {
    setup refuses-a-second-deployment-at-the-same-time
    flock "$DEPLOY_STATE_DIR/deploy.lock" sleep 3 &
    local holder=$!
    sleep 0.5
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "ran while another deployment holds the lock"
    assert_contains "$output" "another deployment is running"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(calls)" "" "docker or curl calls"
    kill "$holder" 2> /dev/null
    wait "$holder" 2> /dev/null
}

test_deploys_the_same_commit_again() {
    setup deploys-the-same-commit-again
    deploy "$C2"
    assert_eq "$status" 0 "first run"
    deploy "$C2"
    assert_eq "$status" 0 "second run"
    assert_eq "$(server_head)" "$C2" "server checkout"
    assert_eq "$(env_value BACKEND_IMAGE)" "ghcr.io/example/hourforge-backend@sha256:${C2}000000000000000000000000" "BACKEND_IMAGE"
    assert_eq "$(grep -c '^BACKEND_IMAGE=' "$HOURFORGE_ROOT/deploy/.env")" 1 "one BACKEND_IMAGE line"
}

test_refuses_local_changes_on_the_server() {
    setup refuses-local-changes-on-the-server
    echo 'site edited by hand' > "$HOURFORGE_ROOT/deploy/Caddyfile"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "deployed over a local change"
    assert_contains "$output" "local changes"
    assert_eq "$(cat "$HOURFORGE_ROOT/deploy/Caddyfile")" "site edited by hand" "local change kept"
    assert_eq "$(calls)" "" "docker or curl calls"
}

test_restarts_monitoring_when_its_files_change() {
    setup restarts-monitoring-when-its-files-change
    touch "$FAKE_DIR/monitoring"
    echo 'scrape v2' > "$dev/deploy/monitoring/prometheus.yml"
    local c3
    c3=$(commit "scrape more")
    deploy "$c3"
    assert_eq "$status" 0 "exit status"
    assert_contains "$(calls)" "--profile monitoring up -d"
    assert_contains "$(calls)" "force-recreate prometheus"
}

test_deploys_a_backward_compatible_migration() {
    setup deploys-a-backward-compatible-migration
    migration V2__add_column.sql 'ALTER TABLE t ADD COLUMN c int;'
    local c3
    c3=$(commit "add a column")
    deploy "$c3"
    assert_eq "$status" 0 "exit status"
    assert_eq "$(server_head)" "$c3" "server checkout"
}

test_refuses_an_irreversible_migration_without_approval() {
    setup refuses-an-irreversible-migration-without-approval
    migration V2__drop_column.sql $'-- irreversible: drops a column the previous version reads\nALTER TABLE t DROP COLUMN c;'
    local c3
    c3=$(commit "drop a column")
    deploy "$c3"
    [[ $status -ne 0 ]] || fail "deployed an irreversible migration without --allow-irreversible"
    assert_contains "$output" "V2__drop_column.sql"
    assert_contains "$output" "--allow-irreversible"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(calls)" "" "docker or curl calls"
    assert_eq "$(history)" "" "history"
}

test_deploys_an_irreversible_migration_with_approval() {
    setup deploys-an-irreversible-migration-with-approval
    # Windows line endings in the file do not hide the mark.
    migration V2__drop_column.sql $'-- irreversible: drops a column\r\nALTER TABLE t DROP COLUMN c;\r'
    local c3
    c3=$(commit "drop a column")
    deploy --allow-irreversible "$c3"
    assert_eq "$status" 0 "exit status"
    assert_eq "$(server_head)" "$c3" "server checkout"
    assert_eq "$(cat "$DEPLOY_STATE_DIR/deployed-sha")" "$c3" "state file"
    assert_contains "$output" "backup snapshot 4f3e2d1c was taken just before V2__drop_column.sql"
    assert_contains "$(history)" "deployed $c3 4f3e2d1c"
    deploy "$c3"
    assert_eq "$status" 0 "the same commit again"
    # Going back is not stopped: the migration stays applied, as docs/operations/rollback.md says.
    deploy "$C1"
    assert_eq "$status" 0 "going back without the flag"
    assert_eq "$(server_head)" "$C1" "server checkout after going back"
}

test_refuses_a_changed_migration_that_was_deployed() {
    setup refuses-a-changed-migration-that-was-deployed
    migration V1__create.sql 'CREATE TABLE t (id bigint);'
    local c3
    c3=$(commit "edit the first migration")
    deploy "$c3" --allow-irreversible
    [[ $status -ne 0 ]] || fail "deployed a changed migration"
    assert_contains "$output" "V1__create.sql"
    assert_contains "$output" "already deployed"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_eq "$(calls)" "" "docker or curl calls"
    rm "$dev/backend/src/main/resources/db/migration/V1__create.sql"
    c3=$(commit "remove the first migration")
    deploy "$c3" --allow-irreversible
    [[ $status -ne 0 ]] || fail "deployed a removed migration"
    assert_contains "$output" "V1__create.sql"
}

test_needs_approval_without_the_deployed_commit() {
    setup needs-approval-without-the-deployed-commit
    rm "$DEPLOY_STATE_DIR/deployed-sha"
    deploy "$C2"
    [[ $status -ne 0 ]] || fail "deployed without knowing the deployed commit"
    assert_contains "$output" "deployed commit is not known"
    assert_eq "$(calls)" "" "docker or curl calls"
    deploy "$C2" --allow-irreversible
    assert_eq "$status" 0 "with --allow-irreversible"
    assert_eq "$(cat "$DEPLOY_STATE_DIR/deployed-sha")" "$C2" "state file"
}

test_stops_when_an_approved_backup_has_no_snapshot() {
    setup stops-when-an-approved-backup-has-no-snapshot
    touch "$FAKE_DIR/backup-without-snapshot"
    rm "$DEPLOY_STATE_DIR/deployed-sha"
    deploy "$C2" --allow-irreversible
    [[ $status -ne 0 ]] || fail "ran an approved migration without a snapshot ID"
    assert_contains "$output" "no snapshot ID"
    assert_eq "$(server_head)" "$C1" "server checkout"
    assert_not_contains "$(calls)" "pull"
}

for test in $(declare -F | awk '{print $3}' | grep '^test_'); do
    "$test"
done

if ((failures)); then
    echo "$failures assertion(s) failed"
    exit 1
fi
echo "PASS: deploy.sh"
