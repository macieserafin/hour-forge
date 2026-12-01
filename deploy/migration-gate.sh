# shellcheck shell=bash disable=SC2034 # the gate_* variables are read by the scripts that source this file
# Sourced by deploy.sh and auto-deploy.sh, which define repo_git. Compares the Flyway migrations of the deployed commit
# with those of the commit to deploy (docs/operations/deploy.md):
# - a new migration whose first line starts with "-- irreversible:" needs the owner's approval;
# - a migration of the deployed commit that the new commit changes or removes is never deployed;
# - going back to an older commit is always allowed (its migrations are already applied).

readonly MIGRATION_DIR=backend/src/main/resources/db/migration
readonly IRREVERSIBLE_MARK='-- irreversible:'

# migration_gate <deployed commit or empty> <commit to deploy>
# Returns 0 when the commit may be deployed, 1 when it may never be (or Git failed), 2 when it needs the owner's
# approval. On 1 and 2 it sets gate_reason (one of irreversible-migration, deployed-commit-unknown, changed-migration,
# git-failed), gate_migrations (the file names, separated by spaces) and gate_message (a sentence for the log).
migration_gate() {
    local base=$1 target=$2 changes status path first
    local new=() broken=()
    gate_reason="" gate_migrations="" gate_message=""
    if [[ -z $base ]] || ! repo_git cat-file -e "$base^{commit}" 2> /dev/null; then
        gate_reason=deployed-commit-unknown
        gate_message="the deployed commit is not known (deployed-sha is missing or not in the repository),"
        gate_message+=" so the migrations of $target cannot be compared with it"
        return 2
    fi
    if repo_git merge-base --is-ancestor "$target" "$base" 2> /dev/null; then return 0; fi
    if ! changes=$(repo_git diff --no-renames --name-status "$base" "$target" -- "$MIGRATION_DIR"); then
        gate_reason=git-failed
        gate_message="git could not compare the migrations of $base and $target"
        return 1
    fi
    while IFS=$'\t' read -r status path; do
        [[ -n $path ]] || continue
        if [[ $status != A ]]; then
            broken+=("${path##*/}")
            continue
        fi
        if ! first=$(repo_git show "$target:$path" | sed -n 1p); then
            gate_reason=git-failed
            gate_message="git could not read $path of $target"
            return 1
        fi
        if [[ ${first%$'\r'} == "$IRREVERSIBLE_MARK"* ]]; then new+=("${path##*/}"); fi
    done <<< "$changes"
    if ((${#broken[@]})); then
        gate_reason=changed-migration
        gate_migrations="${broken[*]}"
        gate_message="$target changes or removes migrations that were already deployed with $base: $gate_migrations;"
        gate_message+=" add a new migration instead"
        return 1
    fi
    if ((${#new[@]})); then
        gate_reason=irreversible-migration
        gate_migrations="${new[*]}"
        gate_message="$target adds migrations marked as irreversible: $gate_migrations"
        return 2
    fi
}
