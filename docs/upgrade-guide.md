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

MegaRepo itself does not change within a fixed version. The image of the current release is
rebuilt every week, though, with the latest packages of its base image, so `docker compose pull`
brings their security fixes without another version. Older releases are not rebuilt, and fixes in
MegaRepo come with a new one: please follow the releases.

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
| V22 | Unique component coordinates also without a namespace; merges duplicate components created by concurrent downloads (assets are kept) | 0.11.0 |
| V23 | npm dist-tags; write policy of existing hosted repositories set to what they do today | 0.11.0 |
| V24 | Lock for background tasks; task that deletes old audit log entries; index on `assets.blob_ref`; repair of user accounts with a status the login does not understand | 0.11.0 |
| V25 | Switch for repository permissions, off on existing installations; roles `nx-publisher` and `nx-repository-manager`; column `users.token_stamp` | 0.12.0 |
| V26 | Company networks: allowed private networks and trusted reverse proxies, see [below](#connections-to-other-servers); roles from LDAP groups; addresses accounts have logged in from. **Changes data:** certificates added in the UI have to be confirmed, existing S3 blob stores keep connecting without the outbound proxy | 0.12.0 |
| V27 | List of files to be deleted, kept by triggers on the table `assets`; results of the blob store check and the task for it | 0.12.0 |

Most migrations add tables, columns or default data. V3, V9, V18, V21 and V26 change data that
is already there. None of the above drops a table or a column. "Introduced" is the first
release with the migration; if you ran `latest` in between, you may have it already.

A migration never changes once it is released: Flyway compares checksums and refuses to
start if one differs.

V22 rebuilds the unique index of the `components` table. That takes about ten seconds
per million components, during which MegaRepo is still starting up.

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

### What Counts as a Download, and Which Versions Are Listed

*Since the release after 0.12.0.* Nothing has to be done for this, but figures and answers change:

- Requests with `HEAD` have the action `HEAD` in the audit log. They used to be recorded as `DOWNLOAD`,
  with the size of the file although nothing was sent. If you evaluate `GET /api/v1/audit` or its export,
  there are fewer downloads from the day of the upgrade on. Older entries stay as they are.
- `GET /api/v1/metrics/throughput` has no field `cacheHitRatio` any more. It was always 0.
- `maven-metadata.xml` of a hosted repository lists only versions that are there. If none is left, the
  answer is `404`. It used to go on listing versions that were deleted.
- A Maven group passes on the metadata of a single member as it is, and in the order of Maven if it
  merges several. `<release>` used to be a release candidate if there was one for the newest release.
- Deletions in the web UI and through `/api/v1/components` and `/api/v1/assets` are in the audit log now.

### Repository Permissions Can Be Enforced

*Since 0.12.0.* Roles and their privileges could always be managed, but nothing checked them:
every account could read, publish and delete in every repository. Now they can be enforced.
**An upgraded installation stays as it is until an administrator turns that on.** New
installations start with it.

Until then, every start logs `Repository permissions are not enforced`, and the web UI tells
administrators the same. **Security → Repository Permissions** shows which accounts would lose
something they have used in the last 30 days, and has the button. The
[admin guide](admin-guide.md#turning-repository-permissions-on) describes the way.

The upgrade adds two roles for it, `nx-publisher` and `nx-repository-manager`. If you have
roles with these names, they are not touched.

The answers of `/api/v1/repositories` have a new field `permissions`.

### Tokens End With Their Account

*Since 0.12.0*, whether or not repository permissions are enforced. Tokens, that is sessions of
the web UI and API keys for NuGet, npm and Maven, used to be valid until they expired, whatever
happened to the account, and could be renewed for ever. Now:

- **Changing the password of an account ends all of its tokens.** If a CI job uses a token of an
  account whose password you change, give it a new one. The web UI logs in again by itself.
- Locking, disabling or deleting an account ends its tokens, and a role that is taken away is
  gone for running sessions, both within half a minute.
- Thirty days after the login a token can no longer be renewed (`POST
  /api/v1/security/auth/refresh` answers `401`), and the password is needed again. A script that
  only ever renews its token has to log in from time to time, or you raise
  `megarepo.security.jwt.max-session`.
- An LDAP account with the status `DISABLED` stays locked out. Its next login used to make it
  active again. This includes [other spellings of its name](#ldap-accounts-have-one-name).
- **Sessions of LDAP accounts are renewed only if the directory still knows the account**, and with the
  roles its groups give then. If the directory does not answer, that ends 24 hours after its last
  answer. See [Roles From LDAP Groups](admin-guide.md#roles-from-ldap-groups).

Tokens issued before the upgrade keep working until they expire.

### Cleanup Policies Can Be Applied

*Since 0.12.0.* A cleanup policy had no way of being given a repository, neither in the web UI nor
in `/api/v1/cleanup-policies`, so it never deleted anything. Now it has. **Your policies still
delete nothing after the upgrade**: they have no repository until you choose one, and the page
shows beforehand how much a policy would delete. See the [admin guide](admin-guide.md#cleanup).

The one exception: where somebody has entered repositories into the table
`repository_cleanup_policies` of the database by hand, the policy has worked before and still does.
The list of policies shows these repositories now.

### Changes in the Management API

*Since 0.12.0.* Fields and parameters are only added, but some requests do more, or are refused:

- `DELETE /api/v1/components/{id}` of a Docker image deletes its tag. Before, only the entry in the
  list went, and the image could still be pulled. For the same reason such a component now lists its
  manifest in `assets`, which used to be empty.
- Whoever deletes the last file of a component, or a Docker tag, deletes the component as well. It used
  to stay in the list and in the search without files. Those that earlier versions left there stay, and
  can be [deleted](admin-guide.md#components-without-files) in the web UI.
- `GET /api/v1/search` finds all components, in pages of 50 (`continuationToken`, `total`), and looks
  for every word of `q` in group, name and version. It used to look at the names of the first 50
  components of each repository.
- `GET /api/v1/audit` applies all filters that are given. It used to apply one and ignore the others.
- `DELETE /api/v1/blobstores/{name}` answers `409` while a repository uses the blob store.
- A task with a schedule that is no Quartz expression, and a cleanup policy with a pattern that is no
  regular expression, are refused with `400`.
- `GET /actuator/health` returns `components` to administrators only, not to every account. If your
  monitoring reads them, give its account the role `nx-admin`, or use the
  [metrics](monitoring.md). The status without a login is unchanged.

### Files Are Deleted Later

*Since 0.12.0.* When an artifact is deleted or replaced, its file stays in the blob store for
24 hours. After that the task **Compact blob store** deletes it, which runs every night at 02:00
UTC, provided that no artifact uses it by then. Before, a deleted artifact lost its file at once,
and the file of a replaced artifact or of a deleted repository stayed for ever.

What you will notice:

- **Deleting something does not free disk space at once.** If you need the space now, set
  `megarepo.storage.deletion-grace-period` (`MEGAREPO_STORAGE_DELETION_GRACE_PERIOD`) to `0s`,
  restart, run the task under **System → Tasks**, and set it back.
- **Snapshots, metadata and other files that are replaced often** no longer pile up.
- **The first check reports what earlier versions have left behind.** An hour after the upgrade
  the task **Check blob stores** runs for the first time. It deletes nothing. How to look at the
  result and get the space back is described under
  [Disk Space and Orphaned Files](admin-guide.md#disk-space-and-orphaned-files).

The layout of the blob stores is the same, and no file is moved. Each blob store gets a directory
`installations`, by which MegaRepo recognizes that another installation uses the same one.
`metadata.properties` is no longer used and can be deleted.

If you have changed the blob store of a repository in the database by hand: artifacts are now read
from the blob store they were written to, which is part of their entry in the table `assets`
(`blob_ref`), not from the one the repository names today.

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

### Docker: Images That Earlier Versions Have Damaged

*Since 0.11.0.* Until now, deleting a tag or a layer could delete content that other images
still used, and the Docker garbage collection could delete layers of a push that was still
running. Both are fixed, but what is gone stays gone: such an image is still listed and
cannot be pulled. Find out after the upgrade whether you have any. This only reads, and it
covers the repositories of all formats:

```bash
MEGAREPO=http://localhost:8080
token=
while :; do
  page=$(curl -sf -H "Authorization: Bearer $TOKEN" \
    "$MEGAREPO/api/v1/admin/missing-blobs?continuationToken=$token") || { echo "failed" >&2; break; }
  jq -r '.items[] | [.repository, .path, (.missingParts | join(" "))] | @tsv' <<<"$page"
  token=$(jq -r '.continuationToken // empty' <<<"$page")
  [ -n "$token" ] || break
done
```

Each line is an artifact without content, or a Docker image followed by the digests it lacks.
No output means there is nothing to do. Otherwise:

- **Docker images:** push them again. That restores everything that is missing. If you do not
  need an image any more, delete it by its digest:
  `curl -X DELETE $MEGAREPO/repository/docker-hosted/v2/<image>/manifests/sha256:<digest>`.
  Until then, the garbage collection (`docker.gc`) may leave the repository alone and show
  `ERROR`, because it cannot tell which layers a manifest without content needs.
- **Other hosted repositories:** publish the artifact again.
- **Proxy repositories:** Docker images are fetched again by themselves. For other formats
  [empty the cache](#helm-artifacts-were-not-stored-on-the-volume), as described there.

### Docker: Cleanup Policies Do Not Delete Layers

*Since 0.11.0.* A cleanup policy used to look at every layer on its own. Downloads of layers
were never noted, so "last downloaded" deleted layers of images in daily use. Policies now
decide about tags and manifests only. **If you use one for a Docker repository, create a task
of the type "Docker Garbage Collection"** (System → Tasks), scheduled after the cleanup;
without it, layers are no longer deleted and no disk space is freed.

The garbage collection leaves layers alone for 24 hours after their upload. More about both in
the [admin guide](admin-guide.md#docker).

Deleting a tag now deletes just the tag, as the registry protocol says. The image behind it
stays until it is deleted by its digest or by a policy.

### Docker: Stricter Answers

*Since 0.11.0.* The registry follows the OCI Distribution Specification, which is what Docker,
containerd, Helm and others expect. Scripts that talk to it with `curl` may notice:

- Starting an upload and sending a chunk is answered with `202` instead of `201`, deleting
  with `202` instead of `200`.
- A manifest whose layers are not in the repository is refused with `400`
  (`MANIFEST_BLOB_UNKNOWN`). It used to be stored and could not be pulled.
- `tags/list` of an unknown image is a `404` instead of an empty list.

Passwords of Docker proxy repositories were ignored so far and are used now. If the password
stored there is wrong, images that are not cached fail with `502` and a message that says so.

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

**Run it before the upgrade, or within 24 hours after it.** From then on, audit log
entries older than 180 days are deleted, and with them the traces this query looks for;
see [above](#audit-log-entries-are-deleted-after-180-days).

### Hosted Repositories First in Groups

*Since 0.11.0.* The first member of a group that has a package delivers it. MegaRepo used
to create its default groups (`maven-public`, `npm-public`, `pypi-public`, `nuget-public`,
`docker-public`) with the proxy in front. In that order, somebody who publishes a package to
npmjs.org or pypi.org under the name of one of your internal packages gets it into your
builds. This is known as dependency confusion.

New installations have the hosted repositories first. **Your existing groups are not
changed**, because the order also decides what builds get today. Instead every start logs
one warning per group:

```
Group 'npm-public' asks a proxy before the hosted npm-hosted: a public package with the name of an internal one is delivered instead of it. …
```

To switch a group, open it in the web UI, choose *Edit Members*, then *Move hosted
repositories to the top*, and save. Or through the API, with all members in the new order:

```bash
curl -u admin:PASSWORD -X PUT -H 'Content-Type: application/json' \
  -d '["npm-hosted", "npm-proxy"]' \
  http://megarepo.example.com:8080/api/v1/repositories/npm-public/members
```

It takes effect with the next request; clients keep their URL. Before you switch, find out
which packages exist on both sides, because for these the answer changes:

```sql
SELECT DISTINCT h.format, h.namespace, h.name
FROM components h JOIN repositories hr ON hr.id = h.repository_id AND hr.type = 'HOSTED'
JOIN components p ON p.format = h.format AND p.name = h.name
  AND p.namespace IS NOT DISTINCT FROM h.namespace
JOIN repositories pr ON pr.id = p.repository_id AND pr.type = 'PROXY';
```

The query knows the public packages that somebody has already downloaded through a proxy.
A hit is either a name that is taken in the public registry, which is the very case the new
order protects against, or a copy of a public package in your hosted repository. In the
second case npm, pip and NuGet clients see
[only the versions of the hosted repository](#the-same-package-in-two-members-of-a-group)
after the switch: upload the missing versions there, or remove the copy.

### The Same Package in Two Members of a Group

What a client sees if two members have the same package under different versions:

| Document | Contains |
|---|---|
| `maven-metadata.xml`, NuGet version lists | the versions of all members |
| npm packument, PyPI index page, NuGet registrations and search | the versions of the first member that has the package |

That has not changed in 0.11.0: npm, PyPI and NuGet registrations were never merged, the
documents of the later members were fetched and then discarded. With all members reachable,
a group with an unchanged order gives the same versions as before. Two cases differ:

- **An earlier member does not have the package.** The first request for it used to get a
  404 from the group, and the package of the later member only appeared with the second
  request. Now the first request gets it.
- **An earlier member is a proxy that cannot be asked.** The group used to answer with an
  error. Now it delivers the document of the next member that has the package. If the proxy
  would have had it as well, a build sees other versions than usual until the upstream is
  back, or a version it needs is missing. Such a response carries
  `X-MegaRepo-Incomplete: <members>`, is not cached, and the log has a warning. Lock files
  (`package-lock.json`, hashes in `requirements.txt`) keep a build from silently taking
  another version.

### Upstream Logins Stay With the Upstream

*Since 0.11.0.* The login of a proxy repository is sent to the server in its remote URL only.
Before, every server that a PyPI index or a NuGet service index linked to received it as well.
So did servers the upstream redirected to, such as a CDN, if MegaRepo ran on an older Java 21.

You notice this only if the upstream knows itself under another address than the one you
configured, for example a remote URL `http://nexus.internal:8081/…` and links to
`https://nexus.example.com/…`. Downloads then fail with 502, and the log says:

```
https://nexus.example.com refuses access. The login of proxy repository 'nuget-private' was not sent there, because it is for the server in its remote URL. …
```

Set the remote URL to the address the upstream uses. If you suspect that a password has
reached a server that should not know it, change it.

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

### Connections to Other Servers

*Since 0.12.0.* MegaRepo checks which address it connects to whenever it fetches something for a
proxy repository, not only when the repository is saved. Until now a redirect or a changed DNS
entry could lead it to a service on its own machine or to the metadata service of the cloud, and
its answer to whoever asked.

**Upstreams in private networks keep working.** For 14 days after the upgrade, the private
network of every upstream that exists already is added to the allowed ones, for example
`10.0.0.0/8`, and the log says so:

```
The upstream 'nexus.corp.example' is in a private network (10.1.2.3). 10.0.0.0/8 was added to the allowed private networks, ...
```

It is the whole range, because registries send their clients on to storage servers nearby. Please
replace it under *System → HTTP → Networks* by the networks your upstreams are really in. Upstreams
MegaRepo has not been able to look up within the 14 days have to be allowed by hand, and so have
new ones. See [Which Addresses MegaRepo Connects To](admin-guide.md#which-addresses-megarepo-connects-to).

**Upstreams on the same machine stop working.** If a remote URL leads to `localhost`, `127.0.0.1`
or a link-local address, its proxy repository cannot fetch any more; what is cached is still
served. The log names it at the first start:

```
The upstream 'localhost' is at 127.0.0.1. MegaRepo does not connect to this machine, ...
```

Everything on that machine takes MegaRepo for a local process, so there is no setting to allow
this. Check before the upgrade whether you have one:

```sql
SELECT name, attributes->'proxy'->>'remoteUrl' FROM repositories
WHERE attributes->'proxy'->>'remoteUrl' ~* '//([^/@]*@)?(localhost|127\.|0\.0\.0\.0|\[::1\]|169\.254\.)';
```

Use the address of the machine in the network instead, or put both into the same container
network. An outbound HTTP proxy on the same machine, such as cntlm, is not affected.

What else changes:

- **Everything uses the outbound proxy** if one is set: also the NVD feed and the import from Nexus,
  which used to connect directly. If your proxy does not let them pass, add the host to the
  non-proxy hosts. S3 blob stores that exist keep connecting directly.
- **The HTTP proxy of a single repository** has to be at an allowed address, too. The ones in use
  are approved by the upgrade.
- **The import from Nexus** is checked in the same way: allow the network of your Nexus first.
- MegaRepo speaks HTTP/1.1 to upstreams, no longer HTTP/2.

### Certificates Added in the UI Have to Be Confirmed

*Since 0.12.0.* Certificates under *Security → SSL Certificates* were stored but never used. From now
on they count for all outgoing connections. **The ones you have already are not trusted until you
say so.** Nothing depends on them, since they never had an effect, and whoever has the key to one of
them could read the passwords MegaRepo sends to its upstreams. That should not start with an
update that nobody has looked at. Every start logs a warning while there are any.

Open the page, compare the fingerprints, click *Trust* for the certificates you need, and delete the
others. If you have worked around this with a trust store of your own
(`-Djavax.net.ssl.trustStore`), it keeps working; you can add your authority in the UI and remove it.

### Reverse Proxies Have to Be Trusted

*Since 0.12.0.* `X-Forwarded-*` headers count only from reverse proxies MegaRepo trusts. Before,
anybody could write another address into the audit log, or have links in npm and NuGet documents lead
somewhere else.

**Installations that follow our [nginx guide](nginx-docker-proxy.md) or use an ingress need no
change:** a proxy on the same machine, in the network of the container, or in the cluster is
trusted without a setting. For 14 days after the upgrade, a reverse proxy at any other private
address is added when it is seen for the first time, and the log says so. Look at
*System → HTTP → Networks* afterwards and remove what is not yours; once you save the list,
nothing is added any more. Only a proxy with a public address has to be entered by hand.

If your proxy is not trusted, you notice it like this: the audit log shows the address of the proxy
for everybody, `docker login` is sent to an `http://` address, and the log warns once per address:
`... sends X-Forwarded-* headers and is not a trusted reverse proxy`. See
[Behind a Reverse Proxy](admin-guide.md#behind-a-reverse-proxy).

`SERVER_FORWARD_HEADERS_STRATEGY` has no effect any more and can be removed. If you have set
`server.tomcat.remoteip.internal-proxies`, move the addresses to `megarepo.network.trusted-proxies`.

### Too Many Wrong Passwords Are Refused Everywhere

*Since 0.12.0.* The limit for wrong passwords used to apply to the login page only. It now covers
Basic authentication and `docker login` as well, with status 429. Right logins are not limited, and
an address an account has logged in from before is not either. After the upgrade no address is known
yet, so one successful login from each build server is what it takes. See
[Wrong Passwords](admin-guide.md#wrong-passwords).

### NVD API Key and Uploads in the API

*Since 0.12.0.* For scripts:

- `GET /api/v1/security/nvd-firewall` returns `apiKeySet` and no longer the key. In a `PUT`, a missing
  or empty `apiKey` keeps the stored one, `"removeApiKey": true` deletes it.
- An upload beyond the size limit is answered with 413, no longer with 500.
- Requests for an image that no member of a Docker group has are answered in the format of the
  Docker protocol.

### Routing Rules Take Effect Where They Are Assigned

*Since 0.12.0.* Until now, routing rules could be stored but were never applied. **The upgrade
does not change what your repositories deliver:** a rule applies only to the proxy repositories
it is assigned to, and no existing rule is. A rule that was written long ago and never tested
would otherwise start to block builds.

If you have routing rules, the log lists them at every start until they are used:

```
No repository uses these routing rules, so they have no effect: no-internal-names. ...
```

For each of them: check the patterns under *Repository → Routing Rules*, then assign the rule in
the settings of the proxy repositories. The patterns are compared with the whole path, starting
with a slash; a rule with a pattern that cannot match, such as `com/example/.*`, is refused with
an explanation until you correct it. Start with one repository, and look at the 403 and 404
answers of the next builds. Take the rule out again to undo it; that works at once. Delete the
rules you do not need.

For scripts: `POST` and `PUT /api/v1/routing-rules` now refuse such patterns with 400, and
`DELETE` answers 409 while a repository uses the rule. See
[Routing rules](admin-guide.md#routing-rules) in the admin guide.

### LDAP Groups Also Take Roles Away

*Since 0.12.0*, and only if LDAP groups are mapped to roles. A login used to replace all roles of an
account by those of its groups, including the ones assigned by hand, unless it had left all
groups: then it kept everything. If one of its groups had no role of that name, the login failed.
Now a role goes with the group it came from, roles assigned by hand stay, and other groups are
ignored. See [Roles From LDAP Groups](admin-guide.md#roles-from-ldap-groups).

Nobody has recorded where the roles of your existing LDAP accounts came from. So the first login
of each account after the upgrade sorts them: a role that one of its groups gives comes from the
group from now on. **All others are kept as if assigned by hand, so nobody loses a right by the
upgrade.** That includes roles left over from a group the account has left long ago. The log names
them, once per account:

```
'jdoe' has the roles [nx-admin], which its groups in the directory do not give. They are kept, ...
```

Look for these lines during the first days, or go through the LDAP accounts under *Security →
Users* and take away what is not marked with *(LDAP)* and not wanted. Start with `nx-admin`.

### Active Directory: Disabled Accounts Lose Their Sessions

*Since the release after 0.12.0*, and only with Active Directory. When a session is renewed, MegaRepo
also looks whether the account is disabled or has expired. If so, the session ends and the roles from
its groups are gone, as if the account had been deleted. That also ends tokens of technical accounts
that are disabled in the directory and still renew theirs.

Groups that never gave their role may do so now, because MegaRepo did not understand their names:
those with a comma, a plus or a quotation mark in it. Only a role with exactly the name of the group
is given, so look at your roles if you have one like that.

### LDAP Accounts Have One Name

*Since 0.12.0.* An LDAP directory finds `jdoe` also as `JDoe` or with a space behind it, and MegaRepo
made an account of its own for each spelling. So somebody whose account was locked got in with
another spelling of their name, with the roles of their LDAP groups. Now what counts is the entry the
directory finds, see [Accounts From LDAP](admin-guide.md#accounts-from-ldap).

- **Existing accounts keep their names and roles**, and everybody can go on using the name they are used
  to. If there is no account of exactly the name that is typed, an existing one of the same person is
  used, and no new one is created.
- **If one of several accounts of a person is locked, none can be used any more.** That is the only case
  in which somebody loses access by the upgrade.

Look for these lines after the first start. They name the accounts and say which are locked:

```
The names of the LDAP accounts 'JDoe' (ACTIVE), 'jdoe' (DISABLED) differ only in what most directories ignore, ...
```

Somebody whose account was locked may have used another one since. If a line names a locked account, the
audit log says what was done under the other names.

### Files Belong to Another User

*Docker, with an upgrade from 0.10.0-beta or older to 0.11.0 or newer.* MegaRepo runs as user 101 in the images since
December 2026, and ran as user 100 before. The files on the volume belong to the former user: downloads go on, but
**every upload fails** with 500, `/actuator/health` is `DOWN` and Docker calls the container unhealthy. Since the release
after 0.12.0 the log has the reason as well:

```
Nothing can be uploaded: MegaRepo runs as user 101 and must not write to 18 director(ies). [...]
  /opt/megarepo/data/blobs/default belongs to user 100
```

Give them to the new user, once, with MegaRepo stopped:

```bash
docker compose stop megarepo
docker compose run --rm --no-deps --user root --entrypoint chown megarepo -R 101:102 /opt/megarepo/data
docker compose up -d megarepo
```

The number does not change any more. Installations with the Helm chart are not affected, because the chart gives the
volume to a group that MegaRepo is in.

### Helm: PostgreSQL Is the Official Image

*Chart 0.3.0, since the release after 0.12.0.* The image of PostgreSQL that the chart used,
`bitnami/postgresql:17.0.0-debian-12-r9`, has been withdrawn from Docker Hub. An installation
whose node still has it goes on, until the pod is moved to another one; a new installation of an earlier chart
does not start at all. The chart uses the official image of PostgreSQL 17 now.

**You do not have to do anything:** `helm upgrade` with `--reset-then-reuse-values` as always. The database
starts on the data that is there, and keeps its password.

- **If the pod of the database hangs in `ImagePullBackOff` already**, Kubernetes does not replace it by itself.
  Upgrade, and delete it: `kubectl delete pod <release>-postgresql-0`.
- **If you have set `postgresql.image.repository`** to `bitnamilegacy/postgresql` to get around it, remove
  `postgresql.image` from your values. To keep that image, set its tag as well. The chart says so before it
  changes anything.
- **`helm rollback`** needs the old image, which cannot be pulled any more. Add
  `bitnamilegacy/postgresql:17.0.0-debian-12-r9` under the old name on your nodes or in your own registry
  before you rely on that way.
- `postgresql.architecture: replication`, `postgresql.tls` and `postgresql.ldap` only work with an image of Bitnami.

**The password of the database** was `megarepo` unless you had set one, and it is in our repository for
everybody to read. New installations get a random one. Yours stays as it is: the database can only be
reached from inside the cluster, but from every pod there, unless a network policy prevents it. To change it:

```bash
kubectl patch secret <release>-postgresql -p "{\"stringData\": {\"password\": \"$(openssl rand -hex 24)\"}}"
kubectl rollout restart statefulset/<release>-postgresql
kubectl rollout status statefulset/<release>-postgresql
kubectl rollout restart deployment/<name of the deployment of MegaRepo>
```

If you have set `postgresql.auth.password` in your values, change it there instead and run `helm upgrade`.

**Argo CD and `helm template`** cannot look into the cluster, so the chart cannot see your password and refuses to
make up another one. Set `postgresql.auth.existingSecret` to a Secret of your own with the keys `password` and
`postgres-password`, or both values, `postgresql.auth.password` and `postgresql.auth.postgresPassword`. The password is
`megarepo` if you never set one.

Three more changes to the chart:

- **MegaRepo runs with fewer rights**: not as root, with a read-only file system except for its volume and `/tmp`,
  as the pod security standard `restricted` wants it. If something of your own needs more, change
  `containerSecurityContext`.
- **`helm uninstall` leaves the volume with the artifacts**, as it always left that of the database. Delete it
  yourself if you do not need it any more.
- **The probes are different.** The pod is not restarted any more when only the database is away. If you have set
  your own values for `livenessProbe`, you can remove them.

### Compose Files With a Known Database Password

Some of our Compose files had a password for the database that everybody can read, and two of them opened port
5432 to the network as well. `docker-compose.prod.yml` was never affected, it has always asked for a password.

**The examples in the admin guide and on Docker Hub** used `megarepo` and `changeme`. If you copied one of them, your
installation still has that password; no upgrade changes it. Change it, and delete `ports: "5432:5432"` of the service `db`
if it is there:

```bash
echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)" >> .env
. ./.env
docker compose exec db psql -U megarepo -c "ALTER USER megarepo PASSWORD '$POSTGRES_PASSWORD'"
# In docker-compose.yml, in both places: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
docker compose up -d
```

**`app/docker-compose.yml`**, which builds MegaRepo from the source, creates a random password for a new database *since the
release after 0.12.0* and keeps it on a volume. An existing database keeps its password. The port can only be reached from
the machine itself.

### S3 Blob Stores Are Tried Before They Are Created

*Since the release after 0.12.0.* `POST /api/v1/blobstores/s3` stores, reads and deletes a small object, and answers
400 with the reason if that does not work. It used to answer 201, and the first upload failed. If a script creates the blob
store before the bucket, change the order.

### Passwords Are Not Checked With Every Request

*Since 0.12.0.* Build tools send their password with every request, and MegaRepo checked it every
time. Now it does so every few minutes, and asks an LDAP directory once a minute. The one difference
you can notice: a password that is changed **in the directory** keeps working for up to a minute. Set
`megarepo.security.ldap.password-check-interval` to `0` to have it as before. See
[Passwords of Build Tools](admin-guide.md#passwords-of-build-tools).

### Docker: A Line for Reverse Proxies With a Host Name per Repository

*Since the release after 0.12.0*, only if your reverse proxy maps `/v2/` of a host name to
`/repository/<name>/v2/`. Nothing gets worse without a change, but `docker push` from Docker 28 and older, or a
newer one with the image store `overlay2`, keeps failing with "unauthorized" there: these clients send their
login only below the address they were given. Add the `proxy_redirect` of the
[nginx guide](nginx-docker-proxy.md#more-than-one-docker-repository). One address for all images
(`megarepo.docker.default-repository`) needs no change.

### File Names Are Stored as They Are Meant

*Since the release after 0.12.0.* A hosted repository stored `release%20notes.txt` under exactly that name.
Now it is `release notes.txt`, and both spellings lead to it. What is stored already keeps its name and its
address, and uploading it again replaces it there or is refused, depending on the write policy. New files
appear in the web UI, in the API and in the audit log without percent signs. If a script looks for such names,
or a cleanup policy has one in its pattern, write them the same way.

## Tips

- **Always test upgrades in staging first.** Deploy the new image against a copy
  of your production database before upgrading production.
- **Monitor disk space.** The `flyway_schema_history` table is tiny, but new
  features may add tables that grow over time.
- **Check release notes.** Even if Flyway handles schema changes automatically,
  there may be configuration changes (new environment variables, changed defaults).
- **Keep backups.** Automated daily `pg_dump` is cheap insurance.
