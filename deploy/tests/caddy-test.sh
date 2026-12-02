#!/usr/bin/env bash
# Tests what deploy/Caddyfile tells search engines, with a domain other than hourforge.pl, once with
# HOURFORGE_SEARCH_INDEXING off (the default) and once on. Use the built frontend image with bash, curl, Docker and Node:
#   bash deploy/tests/caddy-test.sh hourforge-frontend:ci
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
mount_root=$(cd "$repo" && (pwd -W 2> /dev/null || pwd))
caddy_image=$(grep -oE 'caddy:[^ ]+@sha256:[0-9a-f]+' "$repo/deploy/compose.yaml" | head -n 1)
domain=czas.firma.internal
frontend_image=${1:?Pass the tag of the built frontend image}
run=hourforge-caddy-test-$$
failures=0
current=""

cleanup() {
    docker rm -f "$run-caddy" "$run-frontend" > /dev/null 2>&1
    docker network rm "$run" > /dev/null 2>&1
}
trap cleanup EXIT

fail() {
    echo "  FAIL: $*"
    failures=$((failures + 1))
}
# Header names differ in case between HTTP/1.1 and HTTP/2, so comparisons ignore case.
shopt -s nocasematch
assert_contains() { [[ $1 == *"$2"* ]] || fail "$3: expected '$2'"; }
assert_not_contains() { [[ $1 != *"$2"* ]] || fail "$3: did not expect '$2'"; }
assert_status() {
    local first=${1%%$'\n'*}
    [[ $first =~ ^HTTP/[0-9.]+\ $2 ]] || fail "$3: expected status $2, got '$first'"
}

# Prints the status line, headers and body of https://$domain$1 (curl reaches the container through its port).
fetch() {
    curl -sS -k -i --noproxy '*' --max-time 10 --resolve "$domain:$port:127.0.0.1" "https://$domain:$port$1" | tr -d '\r'
}

start_caddy() {
    docker rm -f "$run-caddy" > /dev/null 2>&1
    MSYS_NO_PATHCONV=1 docker run -d --name "$run-caddy" --network "$run" -p 127.0.0.1::443 \
        -e HOURFORGE_DOMAIN="$domain" ${1:+-e HOURFORGE_SEARCH_INDEXING="$1"} \
        --mount "type=bind,source=$mount_root/deploy/Caddyfile,target=/etc/caddy/Caddyfile,readonly" \
        "$caddy_image" > /dev/null || return 1
    port=$(docker port "$run-caddy" 443/tcp | head -n 1 | awk -F: '{print $NF}')
    for _ in $(seq 1 50); do
        fetch /robots.txt 2> /dev/null | grep -q '^HTTP/[0-9.]* 200' && return 0
        sleep 0.2
    done
    docker logs "$run-caddy" | tail -n 20
    return 1
}

check() {
    current=$1
    echo "- $1"
}

docker network create "$run" > /dev/null || exit 1
MSYS_NO_PATHCONV=1 docker run -d --name "$run-frontend" --network "$run" --network-alias frontend --read-only --tmpfs /tmp \
    "$frontend_image" > /dev/null || exit 1

check "default (indexing off): every page is noindex, robots.txt stays open, no sitemap"
start_caddy "" || { echo "Caddy did not start"; exit 1; }
page=$(fetch /)
assert_contains "$page" "x-robots-tag: noindex" "$current"
assert_contains "$page" "link: <https://$domain/>; rel=\"canonical\"" "$current"
assert_not_contains "$page" "hourforge.pl" "$current"
app=$(fetch /app/work)
assert_contains "$app" "x-robots-tag: noindex" "$current"
assert_not_contains "$app" "rel=\"canonical\"" "$current"
robots=$(fetch /robots.txt)
assert_contains "$robots" "x-robots-tag: noindex" "$current"
assert_contains "$robots" "Disallow: /api/" "$current"
assert_not_contains "$robots" "Disallow: /"$'\n' "$current"
assert_not_contains "$robots" "Sitemap:" "$current"
sitemap=$(fetch /sitemap.xml)
assert_status "$sitemap" 404 "$current"

check "HOURFORGE_SEARCH_INDEXING=on: indexable, sitemap and canonical use the instance address"
start_caddy on || { echo "Caddy did not start"; exit 1; }
page=$(fetch /)
assert_not_contains "$page" "x-robots-tag" "$current"
assert_contains "$page" "link: <https://$domain/>; rel=\"canonical\"" "$current"
assert_not_contains "$page" "hourforge.pl" "$current"
terms=$(fetch "/terms?ref=x")
assert_contains "$terms" "link: <https://$domain/terms>; rel=\"canonical\"" "$current"
robots=$(fetch /robots.txt)
assert_contains "$robots" "Sitemap: https://$domain/sitemap.xml" "$current"
sitemap=$(fetch /sitemap.xml)
assert_status "$sitemap" 200 "$current"
assert_contains "$sitemap" "<loc>https://$domain/privacy</loc>" "$current"
assert_not_contains "$sitemap" "hourforge.pl" "$current"
locs=$(grep -o '<loc>[^<]*</loc>' <<< "$sitemap")
[[ -n $locs ]] || fail "$current: the sitemap lists no address"
while read -r loc; do
    [[ $loc == "<loc>https://$domain/"* ]] || fail "$current: $loc is not on $domain"
done <<< "$locs"
node --test "$here/seo-check.test.mjs" || fail "checker regression test"
node "$repo/deploy/seo-check.mjs" "https://$domain" "$port" || fail "HTTP SEO check"

check "any other value counts as off"
start_caddy yes || { echo "Caddy did not start"; exit 1; }
assert_contains "$(fetch /)" "x-robots-tag: noindex" "$current"
assert_status "$(fetch /sitemap.xml)" 404 "$current"

check "localhost with indexing on"
domain=localhost
start_caddy on || { echo "Caddy did not start"; exit 1; }
node "$repo/deploy/seo-check.mjs" "https://$domain" "$port" || fail "localhost HTTP SEO check"

if ((failures > 0)); then
    echo "$failures check(s) failed"
    exit 1
fi
echo "All Caddy checks passed"
