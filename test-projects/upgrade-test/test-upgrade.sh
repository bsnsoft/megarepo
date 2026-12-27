#!/usr/bin/env bash
# Upgrades one published image to another and checks that nothing is lost.
#
#   ./test-upgrade.sh OLD_IMAGE NEW_IMAGE
#   ./test-upgrade.sh bsnsoft/megarepo:0.11.0 bsnsoft/megarepo:0.12.0
#
# Uses the old version (seed.py), replaces its container by one of the new version with
# the same volume and database, and compares. Needs Docker, Python 3, curl and internet
# access. Everything it creates is removed at the end.
#
# How this relates to the test in CI is explained in README.md.
set -euo pipefail

OLD_IMAGE=${1:?Usage: $0 OLD_IMAGE NEW_IMAGE}
NEW_IMAGE=${2:?Usage: $0 OLD_IMAGE NEW_IMAGE}
HERE=$(cd "$(dirname "$0")" && pwd)
NAME="megarepo-upgrade-test-$$"
PORT=${PORT:-18080}
URL="http://127.0.0.1:$PORT"
WORK=$(mktemp -d)

cleanup() {
    docker rm -f "$NAME-app" "$NAME-db" >/dev/null 2>&1 || true
    docker volume rm "$NAME-data" >/dev/null 2>&1 || true
    docker network rm "$NAME" >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT

wait_for() {
    for _ in $(seq 120); do
        "$@" >/dev/null 2>&1 && return
        sleep 1
    done
    echo "Gave up waiting for: $*" >&2
    docker logs "$NAME-app" 2>&1 | tail -40 >&2
    exit 1
}

start() {
    echo "== Starting $1"
    docker run -d --name "$NAME-app" --network "$NAME" -p "127.0.0.1:$PORT:8080" \
        -v "$NAME-data:/opt/megarepo/data" \
        -e SPRING_DATASOURCE_URL="jdbc:postgresql://$NAME-db:5432/megarepo?stringtype=unspecified" \
        -e SPRING_DATASOURCE_USERNAME=megarepo -e SPRING_DATASOURCE_PASSWORD=upgrade-test \
        "$1" >/dev/null
    wait_for curl -sf "$URL/actuator/health"
}

docker network create "$NAME" >/dev/null
docker run -d --name "$NAME-db" --network "$NAME" -e POSTGRES_DB=megarepo -e POSTGRES_USER=megarepo \
    -e POSTGRES_PASSWORD=upgrade-test postgres:16-alpine >/dev/null
wait_for docker exec "$NAME-db" pg_isready -h 127.0.0.1 -U megarepo

start "$OLD_IMAGE"
# Versions before 0.11.0 always started with admin123, later ones write the file.
PASSWORD=$(docker exec "$NAME-app" cat /opt/megarepo/data/admin.password 2>/dev/null || echo admin123)
python3 "$HERE/seed.py" fill "$URL" "$PASSWORD" "$WORK/expected.json"
docker rm -f "$NAME-app" >/dev/null

start "$NEW_IMAGE"
docker logs "$NAME-app" 2>&1 | grep -E "Migrating schema|Successfully applied|WARN .*(FirstRunSetup|AdminPasswordSetup)" || true
python3 "$HERE/seed.py" check "$URL" "$WORK/expected.json"
echo "== $OLD_IMAGE -> $NEW_IMAGE: OK"
