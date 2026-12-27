# MegaRepo Upgrade Guide

## How Upgrades Work

MegaRepo uses [Flyway](https://flywaydb.org/) for database schema management.
When the application starts, Flyway automatically compares the current database
state against the migrations bundled in the Docker image and applies any pending
ones. This means:

**To upgrade: pull the new image, restart, done.** Flyway handles the rest.

There is no manual migration step, no separate migration tool, and no downtime
window beyond the restart itself (typically a few seconds).

## Upgrade Procedure

### 1. Back Up the Database

Always take a backup before upgrading. This is your safety net.

```bash
# Using docker compose (recommended)
docker compose exec db pg_dump -U megarepo megarepo > megarepo-backup-$(date +%Y%m%d-%H%M%S).sql

# Or with a standalone PostgreSQL client
pg_dump -h localhost -U megarepo megarepo > megarepo-backup-$(date +%Y%m%d-%H%M%S).sql
```

Also back up the blob store volume if you want a complete snapshot:

```bash
# Find the volume mount path (default: /opt/megarepo/data)
docker compose exec megarepo ls -la /opt/megarepo/data

# Copy it out (while the container is stopped to avoid inconsistency)
docker compose stop megarepo
docker cp $(docker compose ps -q megarepo):/opt/megarepo/data ./megarepo-data-backup
```

### 2. Pull the New Image

```bash
# Docker Hub (public)
docker pull bsnsoft/megarepo:latest

# Or pin a specific version
docker pull bsnsoft/megarepo:0.2.42
```

### 3. Restart

```bash
docker compose up -d megarepo
```

Flyway runs on startup. Check the logs to confirm migrations applied:

```bash
docker compose logs megarepo | grep -i flyway
```

You should see output like:

```
Successfully applied N migration(s) to schema "public"
```

### 4. Verify

```bash
# Check the application is running
curl -s http://localhost:8080/api/v1/status | jq .

# Check Flyway migration status via the database
docker compose exec db psql -U megarepo -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"
```

## Rollback Procedure

Flyway migrations are forward-only. If an upgrade causes problems:

1. **Stop the new version:**
   ```bash
   docker compose stop megarepo
   ```

2. **Restore the database from backup:**
   ```bash
   docker compose exec -T db psql -U megarepo -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public;"
   docker compose exec -T db psql -U megarepo < megarepo-backup-YYYYMMDD-HHMMSS.sql
   ```

3. **Run the old image:**
   ```bash
   # Pin the old version explicitly
   docker compose up -d megarepo
   ```

Do not run an older version of MegaRepo against a database that has been
migrated to a newer schema -- the application will either fail or produce
undefined behavior. Always restore the backup first.

## Migration History

| Migration | Description | Introduced |
|-----------|-------------|------------|
| V1 | Initial schema: repositories, components, assets, users, roles, privileges, blob stores, cleanup policies, scheduled tasks, routing rules | 0.1 |
| V2 | Seed default data: admin user, default blob store, built-in roles and privileges, scheduled tasks | 0.1 |
| V3 | Fix admin password hash (BCrypt re-encoding) | 0.1 |
| V4 | Audit log table with indexes on timestamp, repository, user, action | 0.1 |
| V5 | LDAP server configuration table | 0.2 |
| V6 | SSL/TLS certificate store | 0.2 |
| V20 | Table for generated secrets (JWT signing secret) | 0.11.0 |
| V21 | Retire the published password hashes of V2/V3: `anonymous` can no longer log in with a password; `admin` is unchanged on existing installations | 0.11.0 |
| V24 | Lock for background tasks; task that deletes old audit log entries; index on `assets.blob_ref`; repair of user accounts with a status the login does not understand | 0.11.0 |

All migrations are additive (new tables, new columns, data fixes). No migration
drops tables or removes columns.

## Version Compatibility

MegaRepo supports upgrading from any previous version to any newer version.
Flyway applies all intermediate migrations in order, so you can skip versions
safely (e.g., upgrade directly from 0.1 to 0.2 without intermediate stops).

**Supported upgrade paths:**

- Any 0.1.x to any 0.2.x -- automatic
- Any 0.2.x to any later 0.2.x -- automatic
- Future: any version to any later version (Flyway guarantees sequential migration)

**Not supported:**

- Downgrading (run old image against newer schema) -- restore from backup instead
- Skipping major versions once 1.0+ ships -- check release notes

## Breaking Changes

Breaking changes are listed here and flagged in the release notes.

### Audit Log Entries Are Deleted After 180 Days

*Since 0.11.0.* The audit log used to grow forever. A daily task now deletes entries that
are older than 180 days, **including those written before the upgrade. They cannot be
restored except from a backup.**

The task runs for the first time 24 hours after the upgrade at the earliest. If you need the
older entries, do one of these before then, ideally together with the upgrade:

- Keep everything: set `MEGAREPO_AUDIT_RETENTION_DAYS=0` (`megarepo.audit.retention-days`)
  and restart.
- Keep more: set the number of days you need, for instance `730`.
- Export what will be deleted, and let the task do its work:

  ```bash
  docker compose exec -T db psql -U megarepo -c "\copy (SELECT * FROM audit_log WHERE timestamp < now() - INTERVAL '180 days') TO STDOUT CSV HEADER" > audit-log.csv
  ```

If you use `docker-compose.prod.yml`, take over the line `MEGAREPO_AUDIT_RETENTION_DAYS`
from the current version; without it, a value in `.env` does not reach the container.
The disk space is reused by new entries, but PostgreSQL gives it back to the system only
after `VACUUM FULL audit_log`, which locks the table while it runs.

### Background Tasks Answer Before They Have Finished

*Since 0.11.0.* `POST /api/v1/tasks/{id}/run` used to answer when the task had ended. It now
starts the task and answers at once, still with `204`, or with `409` if the task is already
running. A script that needs the result has to ask `GET /api/v1/tasks/{id}` until
`currentState` is `WAITING` again, and then look at `lastRunResult`. `POST
/api/v1/tasks/{id}/stop` really stops the task now; before, it only changed the state shown.

### Default Credentials Removed

*Since 0.11.0.* Earlier versions started with the password `admin123` and signed login
tokens with a key printed in the documentation. Both are public, so anyone who could
reach the server could become administrator. They are gone. The upgrade itself needs no
preparation and locks nobody out:

| Your installation | After the upgrade |
|---|---|
| You have changed the admin password | Nothing changes. The password is never touched. |
| `admin` still has `admin123` | It keeps working for the API and Basic Auth. The web UI asks for a new password before anything else, and every start logs a warning. |
| `admin` still has `admin123`, and `MEGAREPO_ADMIN_PASSWORD` (`megarepo.security.default-admin-password`) is set to something else | **The configured password now applies**, `admin123` stops working. Earlier versions ignored this setting. |
| The setting is `admin123`, as old Compose files pass it | It is ignored, with a warning. Remove it. |
| `MEGAREPO_JWT_SECRET` is not set or one of the documented placeholders | A random secret is generated and kept in the database. **Everyone logs in again once**, and API keys (NuGet, npm, Maven tokens) have to be copied again. |
| You have set your own JWT secret | Nothing changes. If it is shorter than 32 bytes, a warning asks for a longer one. |
| Somebody logs in as `anonymous` with `admin123` | No longer possible. Access without credentials works as before. |

What to do after the upgrade:

1. Log in to the web UI and choose a new admin password, if it asks for one.
2. Update everything that logs in as `admin`: build jobs, `settings.xml`, `.npmrc`,
   `pip.conf`, monitoring. If your `.env` sets `MEGAREPO_ADMIN_PASSWORD`, do this
   *before* the upgrade.
3. Compare your Compose file with the current `docker-compose.prod.yml`. Both settings
   can be left out now.

A new password must differ from the current one, and `admin123` is refused. This also
applies to `PUT /api/v1/security/users/{userId}/change-password`: a script that sets the
same password on every run now gets `400` when there is nothing to change.

## Tips

- **Always test upgrades in staging first.** Deploy the new image against a copy
  of your production database before upgrading production.
- **Monitor disk space.** The `flyway_schema_history` table is tiny, but new
  features may add tables that grow over time.
- **Check release notes.** Even if Flyway handles schema changes automatically,
  there may be configuration changes (new environment variables, changed defaults).
- **Keep backups.** Automated daily `pg_dump` is cheap insurance.
