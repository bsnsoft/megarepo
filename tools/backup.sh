#!/usr/bin/env bash
#
# backup.sh - Back up the PostgreSQL database and the data directory of MegaRepo.
#
# Usage:
#   ./tools/backup.sh -c docker-compose.prod.yml   # MegaRepo runs with Docker Compose
#   ./tools/backup.sh                              # Bare metal, with the defaults below
#   ./tools/backup.sh -d /backups -r 7             # Other directory, 7 days retention
#   PGHOST=db.prod ./tools/backup.sh               # Other PostgreSQL connection
#
# Environment variables (all optional):
#   BACKUP_DIR      Where to store backups       (default: /var/backups/megarepo)
#   RETENTION_DAYS  Days to keep old backups     (default: 14)
#   COMPOSE_FILE    Same as -c; Docker Compose reads it itself
#
# Without Docker Compose also:
#   BLOB_DIR        megarepo.data-directory      (default: /opt/megarepo/data)
#                   "none" if all blob stores are on S3
#   PGHOST, PGPORT, PGUSER, PGDATABASE           (default: localhost, 5432, megarepo, megarepo)
#   PGPASSWORD      Password                     (or use ~/.pgpass)
#
# The database is saved first. Whatever is published in the meantime is then at worst a
# file that the database does not know, and never an entry without its file.
#
# Blob stores outside the data directory (an absolute path, or S3) are not included. The
# log of MegaRepo names the directory of every blob store at startup.
#
# See docs/backup-restore.md for restoring.

set -euo pipefail

# --- Configuration -----------------------------------------------------------

BACKUP_DIR="${BACKUP_DIR:-/var/backups/megarepo}"
BLOB_DIR="${BLOB_DIR:-/opt/megarepo/data}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
COMPOSE_FILE="${COMPOSE_FILE:-}"

# --- Parse args --------------------------------------------------------------

while getopts "c:d:r:h" opt; do
  case "$opt" in
    c) [[ -f "$OPTARG" ]] || { echo "Compose file '$OPTARG' not found." >&2; exit 1; }
       export COMPOSE_FILE="$OPTARG" ;;
    d) BACKUP_DIR="$OPTARG" ;;
    r) RETENTION_DAYS="$OPTARG" ;;
    h)
      echo "Usage: $0 [-c compose_file] [-d backup_dir] [-r retention_days]"
      echo "  -c  Compose file of the running installation (default: none, bare metal)"
      echo "  -d  Backup directory (default: /var/backups/megarepo)"
      echo "  -r  Retention in days (default: 14)"
      exit 0
      ;;
    *) exit 1 ;;
  esac
done

TIMESTAMP=$(date +%Y%m%d-%H%M%S)
DB_BACKUP_FILE="${BACKUP_DIR}/db/megarepo-db-${TIMESTAMP}.sql.gz"
BLOB_BACKUP_FILE="${BACKUP_DIR}/blobs/megarepo-blobs-${TIMESTAMP}.tar.gz"

# --- Helpers -----------------------------------------------------------------

log() { echo "[$(date '+%H:%M:%S')] $*"; }
fail() { log "ERROR: $*" >&2; exit 1; }

check_command() {
  command -v "$1" >/dev/null 2>&1 || fail "'$1' is required but not installed."
}

# An interrupted backup must not look like a complete one.
trap 'rm -f "${DB_BACKUP_FILE}.part" "${BLOB_BACKUP_FILE}.part"' EXIT

DUMP_OPTIONS=(--no-owner --no-acl)

dump_database() {
  if [[ -n "$COMPOSE_FILE" ]]; then
    docker compose exec -T db pg_dump -U megarepo -d megarepo "${DUMP_OPTIONS[@]}"
  else
    pg_dump -h "${PGHOST:-localhost}" -p "${PGPORT:-5432}" -U "${PGUSER:-megarepo}" \
      -d "${PGDATABASE:-megarepo}" "${DUMP_OPTIONS[@]}"
  fi
}

archive_data_directory() {
  if [[ -n "$COMPOSE_FILE" ]]; then
    # A container of its own with the same volume, so it works whether MegaRepo runs or not.
    docker compose run -T --rm --no-deps --entrypoint tar megarepo \
      -cf - --exclude '*.tmp' -C /opt/megarepo/data .
  else
    local status=0
    tar -cf - --exclude '*.tmp' -C "$BLOB_DIR" . || status=$?
    # GNU tar: 1 means that a file changed while it was read, which is normal in a running
    # system. Artifacts never change once they are written.
    if [[ $status -eq 1 && "$(tar --version)" == *GNU* ]]; then
      status=0
    fi
    return "$status"
  fi
}

# --- Preflight ---------------------------------------------------------------

check_command gzip
if [[ -n "$COMPOSE_FILE" ]]; then
  check_command docker
else
  check_command pg_dump
  check_command tar
  [[ "$BLOB_DIR" == none || -d "$BLOB_DIR" ]] || fail "Data directory '${BLOB_DIR}' not found, so the backup would \
have no artifacts. Set BLOB_DIR to megarepo.data-directory, use -c for Docker Compose, or set BLOB_DIR=none if all \
blob stores are on S3."
fi

mkdir -p "${BACKUP_DIR}/db" "${BACKUP_DIR}/blobs"

# --- Database backup ---------------------------------------------------------

log "Backing up the database..."
dump_database | gzip > "${DB_BACKUP_FILE}.part"
mv "${DB_BACKUP_FILE}.part" "$DB_BACKUP_FILE"
log "Database backup complete: ${DB_BACKUP_FILE} ($(du -h "$DB_BACKUP_FILE" | cut -f1))"

# --- Data directory backup ---------------------------------------------------

if [[ -z "$COMPOSE_FILE" && "$BLOB_DIR" == none ]]; then
  log "BLOB_DIR=none, no artifacts in this backup."
else
  log "Backing up the data directory..."
  archive_data_directory | gzip > "${BLOB_BACKUP_FILE}.part"
  mv "${BLOB_BACKUP_FILE}.part" "$BLOB_BACKUP_FILE"
  log "Data directory backup complete: ${BLOB_BACKUP_FILE} ($(du -h "$BLOB_BACKUP_FILE" | cut -f1))"
fi

# --- Cleanup old backups -----------------------------------------------------

log "Removing backups older than ${RETENTION_DAYS} days..."
find "${BACKUP_DIR}/db"    -name "megarepo-db-*.sql.gz"    -mtime +"$RETENTION_DAYS" -delete 2>/dev/null || true
find "${BACKUP_DIR}/blobs" -name "megarepo-blobs-*.tar.gz" -mtime +"$RETENTION_DAYS" -delete 2>/dev/null || true

REMAINING_DB=$(find "${BACKUP_DIR}/db" -name "megarepo-db-*.sql.gz" | wc -l | tr -d ' ')
REMAINING_BLOBS=$(find "${BACKUP_DIR}/blobs" -name "megarepo-blobs-*.tar.gz" | wc -l | tr -d ' ')
log "Backup complete. Retained: ${REMAINING_DB} database, ${REMAINING_BLOBS} data directory."
