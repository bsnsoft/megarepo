# MegaRepo Upgrade Guide

## How Upgrades Work

MegaRepo uses [Flyway](https://flywaydb.org/) for database schema management.
When the application starts, Flyway compares the database with the migrations that
belong to the version and applies the missing ones, in order. There is no manual
migration step and no separate tool. The downtime is the restart itself.

**To upgrade: back up, change the version, restart.**

The way back needs the backup: migrations only go forward. Since 0.11.0, a version of
MegaRepo refuses to start on a database that a newer one has migrated.

## Upgrade Procedure

The examples use the Compose file for production. For Kubernetes and bare metal see
[admin-guide.md](admin-guide.md#8-upgrading).

```bash
export COMPOSE_FILE=docker-compose.prod.yml
```

### 1. Read What Changes

Look at [Breaking Changes](#breaking-changes) below for every version between yours and
the new one. To see which one is running: `docker compose images megarepo`.

### 2. Back Up

Always, and both the database and the artifacts. Without a backup there is no way back.

```bash
docker compose stop megarepo
./tools/backup.sh -c docker-compose.prod.yml -d ./backup-before-upgrade
```

[backup-restore.md](backup-restore.md) explains what the script does and how to do the
same by hand.

### 3. Change the Version and Start

Set the version in `.env`, then:

```bash
# .env: MEGAREPO_VERSION=<new version>
docker compose pull megarepo
docker compose up -d megarepo
```

**Run a fixed version, not `latest`.** With `latest`, every `docker compose pull`
installs whatever is newest and migrates the database, whether or not you have a backup.
If your Compose file still uses that tag, replace it with a
[released version](https://hub.docker.com/r/bsnsoft/megarepo/tags), or take the
current `docker-compose.prod.yml`.

A fixed version does not change any more, and that includes the Alpine packages in the
image. Follow the releases to get security fixes.

### 4. Verify

```bash
docker compose logs megarepo | grep -iE "migrat|blob store|warn"
curl -f http://localhost:8080/actuator/health
```

The log names the migrations that were applied and the directory of every blob store.
Then log in, and download an artifact that you have published yourself.

## Rollback Procedure

1. **Stop the new version:**
   ```bash
   docker compose stop megarepo
   ```

2. **Restore the database** from the backup made before the upgrade:
   [backup-restore.md, step 2](backup-restore.md#2-restore). What was published since is
   not listed afterwards.

3. **Restore the artifacts** as well (step 3 there) if any were deleted or overwritten
   since the upgrade. Otherwise the data directory can stay as it is.

4. **Start the old version:** set `MEGAREPO_VERSION` back in `.env` and run
   `docker compose up -d megarepo`.

If you skip step 2, MegaRepo does not start and says so:

```
The database was last used by a newer version of MegaRepo. Its schema has version 26 (...),
but MegaRepo 0.11.0 knows only up to version 24. Nothing has been changed.
```

Versions before 0.11.0 do not check this. They start on the newer database, log
`Schema "public" has a version ... that is newer than the latest available migration`
and work with tables whose rules they do not know. Stop them and restore the backup.

## Migration History

| Migration | Description | Introduced |
|-----------|-------------|------------|
| V1 | Initial schema: repositories, components, assets, users, roles, privileges, blob stores, cleanup policies, scheduled tasks, routing rules | 0.1 |
| V2 | Seed default data: admin user, default blob store, built-in roles and privileges, scheduled tasks | 0.1 |
| V3 | Fix admin password hash (BCrypt re-encoding) | 0.1 |
| V4 | Audit log table with indexes on timestamp, repository, user, action | 0.1 |
| V5 | LDAP server configuration table | 0.2 |
| V6 | SSL/TLS certificate store | 0.2 |
| V7 | Role `nx-viewer`, the default for LDAP users without a mapped group | 0.9.0-beta |
| V8 | NVD firewall: settings, CVE mirror, whitelist, blocked downloads, sync task | 0.10.0-beta |
| V9 | **Changes data:** stored format `maven` becomes `maven2`. Requests to the default Maven repositories failed because of it | 0.11.0 |
| V10 | Settings of the outbound proxy (System → HTTP) | 0.11.0 |
| V11 | Repository firewall: policies, rules, mode per repository | 0.11.0 |
| V12 | Repository firewall: advisories of OSV and GitHub | 0.11.0 |
| V13 | Repository firewall: recorded violations | 0.11.0 |
| V14 | Index for looking up advisories by package name | 0.11.0 |
| V15 | Daily task for the advisory sync, 02:30 | 0.11.0 |
| V16 | Repository firewall: master switch (off) and the policy `Default` | 0.11.0 |
| V17 | Repository firewall: quarantine, exemptions, facts about components | 0.11.0 |
| V18 | **Changes data:** copies the whitelist of the NVD firewall (V8) into approved exemptions that do not expire. The whitelist itself stays | 0.11.0 |
| V19 | Tasks for quarantine, exemption expiry and component facts | 0.11.0 |
| V20 | Table for generated secrets (JWT signing secret) | 0.11.0 |
| V21 | Retire the published password hashes of V2/V3: `anonymous` can no longer log in with a password; `admin` is unchanged on existing installations | 0.11.0 |

Most migrations add tables, columns or default data. V3, V9, V18 and V21 change data that
is already there. None of the above drops a table or a column. "Introduced" is the first
release with the migration; if you ran `latest` in between, you may have it already.

A migration never changes once it is released: Flyway compares checksums and refuses to
start if one differs.

## Version Compatibility

You can upgrade from any version to any newer one directly, without the versions in
between: Flyway applies all missing migrations in order. Every build is tested against
the data of an installation of the previous release.

**Not supported:**

- Downgrading, that is, running an older version on a newer database. Restore the backup
  instead.
- Skipping major versions once there are several. Check the release notes then.

## Breaking Changes

Breaking changes are listed here and flagged in the release notes.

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

### The Data Directory Setting Takes Effect

*Since 0.11.0.* `megarepo.data-directory` (`MEGAREPO_DATA_DIRECTORY`) was documented as the
place for the artifacts, but MegaRepo wrote them to `data/blobs` below its working
directory, whatever the setting said. Now the setting decides.

**You do not have to do anything. Files that are already there are found and used where
they are.** The log says where that is:

| Your installation | After the upgrade |
|---|---|
| Docker Compose, with the documented volume at `/opt/megarepo/data` | Nothing changes, both are the same directory |
| Bare metal, setting not changed or left out | Nothing changes |
| The setting names another directory | Existing blob stores stay in the working directory, and a warning lists them. New ones are created in the configured directory |
| A blob store of your own with a relative path, for example `team` | It stays where it is. New ones with a relative path are created in the data directory, no longer in the working directory |

If you get the warning, check that your backup includes the directories it names. To
move them, stop MegaRepo, move each directory to the place the warning gives for it, and
start again. If a blob store exists in both places, MegaRepo uses the one that has the
files the database lists.

`megarepo.blob-stores.default-path` (`MEGAREPO_BLOB_STORES_DEFAULT_PATH`) is gone. It was
in every Compose file, but nothing except the health check ever read it. Remove it; if it
names a place where the files are not, a warning says so.

The health check now looks at the directories of all blob stores that a hosted or proxy
repository uses. If one of them is missing or not writable, `/actuator/health` reports
`DOWN`, where only the default blob store counted before.

`megarepo.security.jwt.refresh-token-expiry` is gone as well: MegaRepo issues no refresh
tokens. How long a login lasts is set with `megarepo.security.jwt.access-token-expiry`.

Two settings of the Helm chart change their effect:

- `externalDatabase.password` is used. So far you had to create the Secret
  `<release>-megarepo-db-secret` yourself, and the chart keeps using it as long as
  `externalDatabase.password` is empty.
- `image.tag` is empty by default and means the release the chart belongs to, instead of
  `latest`.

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
| another path you have set | below `data/` | Steps 2 to 4, with `--set persistence.mountPath=/opt/megarepo/data` in step 3 |
| `/opt/megarepo/data`, set by you | below `data/` | Nothing, they are on the volume |
| `/data` or another path | some below that path, created by you | Those are on the volume. Follow steps 2 to 4 for the others, then see "Blob stores of your own" |

If you have set `MEGAREPO_DATA_DIRECTORY` under `env`, remove it with the upgrade. It had no
effect so far, but [now decides](#the-data-directory-setting-takes-effect) where the
artifacts are stored.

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

## Tips

- **Always test upgrades in staging first.** Deploy the new image against a copy
  of your production database before upgrading production.
- **Monitor disk space.** The `flyway_schema_history` table is tiny, but new
  features may add tables that grow over time.
- **Check release notes.** Even if Flyway handles schema changes automatically,
  there may be configuration changes (new environment variables, changed defaults).
- **Keep backups.** Automated daily `pg_dump` is cheap insurance.
