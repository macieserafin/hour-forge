#!/usr/bin/env bash
# Tests what deploy/Caddyfile tells search engines, with a domain other than hourforge.pl, once with
# HOURFORGE_SEARCH_INDEXING off (the default) and once on. The frontend is a stand-in that serves frontend/index.html
# and frontend/public. Needs bash, curl and Docker (Linux, as in CI):
#   bash deploy/tests/caddy-test.sh
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
caddy_image=$(grep -oE 'caddy:[^ ]+@sha256:[0-9a-f]+' "$repo/deploy/compose.yaml" | head -n 1)
domain=czas.firma.internal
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
    curl -sS -k -i --max-time 10 --resolve "$domain:$port:127.0.0.1" "https://$domain:$port$1" | tr -d '\r'
}

start_caddy() {
    docker rm -f "$run-caddy" > /dev/null 2>&1
    docker run -d --name "$run-caddy" --network "$run" -p 127.0.0.1::443 \
        -e HOURFORGE_DOMAIN="$domain" ${1:+-e HOURFORGE_SEARCH_INDEXING="$1"} \
        -v "$repo/deploy/Caddyfile:/etc/caddy/Caddyfile:ro" "$caddy_image" > /dev/null || return 1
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
# The real index.html and public files, so a hard-coded address in them would show up in the responses.
docker run -d --name "$run-frontend" --network "$run" --network-alias frontend \
    -v "$repo/frontend/index.html:/site/index.html:ro" -v "$repo/frontend/public:/site/public:ro" \
    "$caddy_image" caddy file-server --listen :8080 --root /site > /dev/null || exit 1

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

check "any other value counts as off"
start_caddy yes || { echo "Caddy did not start"; exit 1; }
assert_contains "$(fetch /)" "x-robots-tag: noindex" "$current"
assert_status "$(fetch /sitemap.xml)" 404 "$current"

if ((failures > 0)); then
    echo "$failures check(s) failed"
    exit 1
fi
echo "All Caddy checks passed"
