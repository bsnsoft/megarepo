#!/usr/bin/env bash
# Records an installation of a released version for UpgradeFromReleaseTest.
#
#   ./create-snapshot.sh path/to/megarepo.jar
#
# Starts the JAR against a new database, uses it (seed.py), stops it and writes
#
#   app/megarepo-app/src/test/resources/upgrade/<version>/
#     database.sql    the database, as plain SQL
#     blobs.zip       the data directory
#     expected.json   what the old version answered, and what can be downloaded
#
# See README.md. Needs Java 21, Python 3, internet access, and a PostgreSQL server on which PGUSER may
# create databases: PGHOST, PGPORT, PGUSER and PGPASSWORD, as for psql.
set -euo pipefail

JAR=$(cd "$(dirname "${1:?Usage: $0 path/to/megarepo.jar}")" && pwd)/$(basename "$1")
HERE=$(cd "$(dirname "$0")" && pwd)
RESOURCES="$HERE/../../app/megarepo-app/src/test/resources/upgrade"

export PGHOST=${PGHOST:-localhost} PGPORT=${PGPORT:-5432} PGUSER=${PGUSER:-megarepo}
export PGPASSWORD=${PGPASSWORD:-megarepo}
PORT=${PORT:-18099}
URL="http://127.0.0.1:$PORT"
DATABASE="megarepo_snapshot_$$"
WORK=$(mktemp -d)
APP_PID=

cleanup() {
    [ -z "$APP_PID" ] || kill "$APP_PID" 2>/dev/null || true
    [ -z "$APP_PID" ] || wait "$APP_PID" 2>/dev/null || true
    psql -q -d postgres -c "DROP DATABASE IF EXISTS $DATABASE" >/dev/null || true
    rm -rf "$WORK"
}
trap cleanup EXIT

psql -q -d postgres -c "CREATE DATABASE $DATABASE"

# An empty environment, so that no setting of the machine ends up in the snapshot.
(cd "$WORK" && exec env -i PATH="$PATH" HOME="$WORK" ${JAVA_HOME:+JAVA_HOME="$JAVA_HOME"} \
    SERVER_ADDRESS=127.0.0.1 SERVER_PORT="$PORT" \
    SPRING_DATASOURCE_URL="jdbc:postgresql://$PGHOST:$PGPORT/$DATABASE?stringtype=unspecified" \
    SPRING_DATASOURCE_USERNAME="$PGUSER" SPRING_DATASOURCE_PASSWORD="$PGPASSWORD" \
    java -jar "$JAR") >"$WORK/app.log" 2>&1 &
APP_PID=$!

for attempt in $(seq 121); do
    curl -sf "$URL/actuator/health" >/dev/null && break
    if [ "$attempt" -gt 120 ] || ! kill -0 "$APP_PID" 2>/dev/null; then
        tail -30 "$WORK/app.log" >&2
        echo "The application did not start." >&2
        exit 1
    fi
    sleep 1
done

# Versions before 0.11.0 always started with admin123, later ones write the file.
PASSWORD=$(cat "$WORK/data/admin.password" 2>/dev/null || echo admin123)
python3 "$HERE/seed.py" fill "$URL" "$PASSWORD" "$WORK/expected.json"
python3 "$HERE/seed.py" check "$URL" "$WORK/expected.json"

kill "$APP_PID" && wait "$APP_PID" || true
APP_PID=

# Plain SQL without psql commands and without settings that PostgreSQL 16 does not know,
# so that the test can run it over JDBC on the server version we support.
PGTZ=UTC pg_dump --no-owner --no-acl --inserts --rows-per-insert=100 "$DATABASE" \
    | sed -e '/^\\\(un\)\{0,1\}restrict /d' -e '/^SET transaction_timeout/d' >"$WORK/database.sql"
(cd "$WORK/data" && python3 -m zipfile -c "$WORK/blobs.zip" blobs)

# Nothing of the machine this ran on may be published.
if grep -nF -e "$HOME" -e "$WORK" -e "$(hostname)" "$WORK/database.sql" "$WORK/expected.json"; then
    echo "The snapshot contains the lines above, which belong to this machine. Not written." >&2
    exit 1
fi

VERSION=$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["version"])' "$WORK/expected.json")
mkdir -p "$RESOURCES/$VERSION"
cp "$WORK/database.sql" "$WORK/blobs.zip" "$WORK/expected.json" "$RESOURCES/$VERSION/"
echo "Wrote $(cd "$RESOURCES/$VERSION" && pwd)"
du -h "$RESOURCES/$VERSION"/*
