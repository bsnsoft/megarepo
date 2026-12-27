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
| V23 | npm dist-tags; write policy of existing hosted repositories set to what they do today | 0.11.0 |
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
| Somebody logs in as `anonymous` with `admin123` | No longer possible. For access without credentials see [Anonymous Access Only Reads](#anonymous-access-only-reads). |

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

### Anonymous Access Only Reads

*Since 0.11.0.* While anonymous access was on, which is the default, a request without
credentials could not only download artifacts but also upload, overwrite and delete
them. While it was off, downloads were served without credentials all the same. Now:

| Anonymous access | Download without an account | Upload or delete without an account |
|---|---|---|
| on (default) | yes | no |
| off | no | no |

Accounts are not affected. After the upgrade you may notice:

- **A build that publishes without credentials fails with 401.** Give it an account
  ([Creating Users via API](admin-guide.md#creating-users-via-api)).
- **With anonymous access off, a client without credentials fails with 401 on
  downloads.** Give it an account, or switch anonymous access on if everybody who can
  reach the instance may read.
- **`docker push` needs `docker login`**, and `docker login` reports a wrong password.
  With anonymous access on it used to accept any, and pushes were recorded as
  `anonymous`.
- **`anonymous` cannot log in** to the web UI or the API any more, and cannot publish
  with its password. Remove the name from clients that are configured with it: while
  anonymous access was on, any password was accepted for it, now a wrong one is a 401.
- If you have pointed anonymous access at an account other than `anonymous` and have set
  a JWT secret of your own, tokens issued to guests before the upgrade still count as
  tokens of that account. Change the secret to end them.

Until now, everybody who could reach the instance could change artifacts, so check what
was uploaded and deleted without an account:

```sql
SELECT timestamp, action, repository, path, ip_address FROM audit_log
WHERE action IN ('UPLOAD', 'DELETE') AND user_id IN ('anonymous', 'anonymousUser')
ORDER BY timestamp;
```

**Run it before the upgrade, or within 24 hours after it.** From then on, audit log
entries older than 180 days are deleted, and with them the traces this query looks for;
see [above](#audit-log-entries-are-deleted-after-180-days).

### Helm: Artifacts Were Not Stored on the Volume

*Since 0.11.0.* The chart mounted its volume at `/data`, but MegaRepo writes to
`/opt/megarepo/data`, which is inside the container. The artifacts were deleted with
every restart of the pod, while the database, which lists them, stayed. The chart now
mounts the volume at `/opt/megarepo/data`.

**The upgrade replaces the pod, and with it whatever is stored there now. Save it
first, and until you have, avoid everything else that restarts the pod.**

The commands assume a release named `megarepo`; for any other name the deployment is
called `<release>-megarepo`.

**1. Find out what applies to you.** Where is the volume mounted, and where are the blob
stores?

```bash
kubectl get deploy megarepo \
  -o jsonpath='{range .spec.template.spec.containers[0].volumeMounts[*]}{.name}: {.mountPath}{"\n"}{end}'

curl -s http://localhost:8080/api/v1/blobstores -H "Authorization: Bearer $TOKEN" \
  | jq -r '.[] | "\(.name): \(.config.path)"'
```

A blob store path without a leading `/` is relative to `/opt/megarepo`. The stores
MegaRepo creates itself are all below `data/blobs/`, whatever
`MEGAREPO_DATA_DIRECTORY` and `MEGAREPO_BLOB_STORES_DEFAULT_PATH` say.

| Volume mounted at | Blob stores | What to do |
|---|---|---|
| `/data`, the old default | below `data/` | Steps 2 to 4 |
| another path you have set | below `data/` | Steps 2 to 4, with `--set persistence.mountPath=/opt/megarepo/data` in step 3. Remove the two variables above if you have set them; the health check looks at the path they name |
| `/opt/megarepo/data`, set by you | below `data/` | Nothing, they are on the volume |
| `/data` or another path | some below that path, created by you | Those are on the volume. Follow steps 2 to 4 for the others, then see "Blob stores of your own" |

**2. Save the artifacts.** Stop publishing first; what arrives after this copy is lost.
The two numbers must be the same.

```bash
kubectl exec deploy/megarepo -- tar cf - -C /opt/megarepo/data blobs > megarepo-blobs.tar

tar tf megarepo-blobs.tar | grep -vc '/$'
kubectl exec deploy/megarepo -- find /opt/megarepo/data/blobs -type f | wc -l
```

**3. Upgrade.** Not with `--reuse-values`, which would keep the old mount path.

```bash
helm upgrade megarepo ./helm/megarepo --reset-then-reuse-values   # Helm 3.14 or newer
kubectl rollout status deploy/megarepo
```

With an older Helm, pass your values with `-f values.yaml` instead. Then repeat the
first command of step 1: it must say `data: /opt/megarepo/data`.

**4. Copy the artifacts back** and restart, so that MegaRepo reads the counters of its
blob stores again:

```bash
kubectl exec -i deploy/megarepo -- tar xf - -C /opt/megarepo/data < megarepo-blobs.tar
kubectl rollout restart deploy/megarepo
```

Download an artifact you have published yourself, and keep the tar file until you have
checked.

**What an earlier restart has deleted** is not in the pod any more. It is still listed
but answers 404. Publish your own artifacts again. For a proxy repository, empty the
cache, and the artifacts are fetched again on the next request:

```bash
curl -X POST http://localhost:8080/api/v1/repositories/maven-central/cache/invalidate \
  -H "Authorization: Bearer $TOKEN"
```

**Blob stores of your own** on the volume, say `/data/releases`, are at
`/opt/megarepo/data/releases` once the mount path has changed. Tell the database, then
restart the pod:

```sql
UPDATE blob_stores SET config = jsonb_set(config, '{path}', '"data/releases"') WHERE name = 'releases';
```

If all your repositories use such stores, you can also keep `persistence.mountPath` as
it is. The chart prints a warning then, which you can ignore.

Two more changes to the chart:

- **`springConfig` takes effect.** It was mounted where MegaRepo does not look, so check
  that what you have written there is still what you want.
- **Upgrades stop the old pod first** (`strategy: Recreate`) and therefore interrupt the
  service for about a minute.

### Compose File From nginx-docker-proxy.md

*Since 0.11.0.* The example in [nginx-docker-proxy.md](nginx-docker-proxy.md) had the
same mistake: it mounted the volume at `/app/data`. If your file does, copy the artifacts
out of the running container, correct the path, and copy them back:

```bash
export COMPOSE_FILE=docker-compose.prod.yml
docker compose cp megarepo:/opt/megarepo/data/blobs ./megarepo-blobs
# now change the volume in the file to megarepo-data:/opt/megarepo/data
docker compose up -d megarepo
docker compose cp ./megarepo-blobs/. megarepo:/opt/megarepo/data/blobs
docker compose exec -u root megarepo chown -R megarepo:megarepo /opt/megarepo/data
docker compose restart megarepo
```

### Write Policy Is Applied

*Since 0.11.0.* A hosted repository could be given a write policy (`ALLOW`, `ALLOW_ONCE`,
`DENY`), but nothing ever checked it: a second `mvn deploy` of a release silently replaced the
first. The policy is applied now. **Existing repositories keep accepting everything they accept
today**, so no build starts to fail:

| Your hosted repository | After the upgrade |
|---|---|
| No write policy stored. This is every repository created by MegaRepo itself, the web UI, a preset or the Nexus import. | Set to `ALLOW`: uploads keep replacing. |
| A policy was set through the API | **It takes effect now.** |
| Created after the upgrade | Maven, npm, PyPI and NuGet: `ALLOW_ONCE`. Raw and Docker: `ALLOW`. |

If you provision repositories with scripts, check before the upgrade whether one of them asked
for a policy that now takes effect:

```bash
docker compose exec db psql -U megarepo -c \
  "SELECT name, attributes FROM repositories WHERE type = 'HOSTED' AND attributes::text ILIKE '%writePolicy%';"
```

**Protecting your releases.** We recommend switching release repositories to `ALLOW_ONCE`. Make
sure first that no build publishes the same version twice. Then choose **Repositories → your
repository → Edit → Write Policy → Disable redeploy**; it applies at once, without a restart, and
can be switched back the same way. The admin guide describes the
[policies and how to set them through the API](admin-guide.md#write-policy).

Scripts that create a repository and then upload the same file twice need `ALLOW` in the request:
`"attributes": {"storage": {"writePolicy": "ALLOW"}}`.

### Repository Firewall: Every Upload Is Judged

*Since 0.11.0.* Only relevant if you use enforcement, that is, the master switch is on and a
hosted repository is in `QUARANTINE` mode. The firewall was meant to judge uploads there, but only
did for `mvn deploy` and `PUT`s to raw repositories. Now it judges every one: `npm publish`,
`twine upload`, NuGet pushes, the Upload page and `POST /api/v1/components/upload`.

**Uploads that were accepted until now can be refused with `403`.** The rules are the ones that
already decided about the downloads, so a component refused now is one that could be uploaded but
not downloaded. If a publishing job fails after the upgrade, its log names the component, the rule
and the advisory. Request an exemption for the component, or set the repository to `AUDIT` until
the policy fits. Versions stored before you switched enforcement on can still be published again
where the write policy allows it.

A refused upload now leaves the repository unchanged. Before, it removed an artifact of the same
name that was already there.

### npm Packages Are Served With Their Dependencies

*Since 0.11.0.* Packages in hosted npm repositories were served without `dependencies`, `bin`,
`engines` and the rest of their manifest, so `npm install` left the dependencies out. Nothing has
to be published again: after the start MegaRepo reads the manifests from the stored tarballs in
the background and writes one line to the log when it is done:

```
Read the manifests of npm versions published before this release from their tarballs: 411 stored, 2 with an unreadable tarball, 0 with a tarball that could not be loaded
```

A version whose tarball is damaged is named in a warning and served as before.

What you may notice:

- `npm install` brings in dependencies that were missing until now. A lock file written with an
  earlier version does not list them; run `npm install <package>` again to update it.
- `latest` is no longer the version published last. For packages that already exist it is the
  highest version that is not a prerelease, until the next publish or `npm dist-tag add` sets it.
- Deleting the tarball of a version also removes the version from **Browse**.

### npm and NuGet Groups Link to Themselves

*Since 0.11.0.* The metadata of a group named the member that has the package as the download
address: a client configured for `npm-public` was sent to `/repository/npm-hosted/…`. Clients
that send their credentials only to the repository they are configured with, pnpm among them, got a
401 there once anonymous access was off. The addresses point to the group now. NuGet registrations,
search results and the V2 feed had the same mistake. Checksums do not change, and the members can
still be used directly. The audit log lists these downloads under the group, like those of the
other formats.

Lock files written before contain the old addresses. They stay valid, so nothing has to be done
**while anonymous access is on**. With anonymous access off, `pnpm install` still fails with a 401
for an old `pnpm-lock.yaml` if the client only has credentials for the group. Either replace the
names of the members in the lock file with the name of the group

```bash
sed -E 's#/repository/(npm-hosted|npm-proxy)/#/repository/npm-public/#' pnpm-lock.yaml > new.yaml && mv new.yaml pnpm-lock.yaml
```

or give the client credentials for all repositories in `.npmrc`:
`//megarepo.example.com/repository/:_auth=…`

## Tips

- **Always test upgrades in staging first.** Deploy the new image against a copy
  of your production database before upgrading production.
- **Monitor disk space.** The `flyway_schema_history` table is tiny, but new
  features may add tables that grow over time.
- **Check release notes.** Even if Flyway handles schema changes automatically,
  there may be configuration changes (new environment variables, changed defaults).
- **Keep backups.** Automated daily `pg_dump` is cheap insurance.
