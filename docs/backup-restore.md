# MegaRepo Backup & Restore

MegaRepo keeps its data in two places, and a backup needs both:

| | What it contains | Where it is by default |
|---|---|---|
| **PostgreSQL** | Users, roles, repositories, the list of all artifacts, settings, audit log, generated JWT signing secret | Docker volume `megarepo-postgres-data` |
| **Data directory** | The artifacts themselves | Docker volume `megarepo-data`, mounted at `/opt/megarepo/data` |

Keep the database dump as private as a password: besides password hashes it contains the
credentials of upstream repositories, LDAP and S3.

**Not in the data directory** are blob stores with an absolute path of their own and
those on S3. The log names the directory of every blob store at startup
(`docker compose logs megarepo | grep "blob store"`). Back up such directories in the
same way; for S3 use versioning or replication of the bucket.

The examples use the Compose file for production. Once per terminal:

```bash
export COMPOSE_FILE=docker-compose.prod.yml
```

---

## 1. Backup

### With the script

```bash
./tools/backup.sh -c docker-compose.prod.yml -d /var/backups/megarepo -r 14
```

It writes both parts, and deletes backups older than 14 days (`-r`):

```
/var/backups/megarepo/
  db/megarepo-db-20260328-020000.sql.gz
  blobs/megarepo-blobs-20260328-020000.tar.gz
```

Without Docker leave out `-c` and say where the data directory and the database are.
`pg_dump` must not be newer than the server you want to restore to.

```bash
BLOB_DIR=/var/lib/megarepo/data PGHOST=localhost PGPASSWORD=... ./tools/backup.sh
```

Every night at 02:00, with cron:

```cron
0 2 * * * cd /opt/megarepo-deploy && ./tools/backup.sh -c docker-compose.prod.yml >> /var/log/megarepo-backup.log 2>&1
```

A failed backup ends with an exit code other than 0. Have that monitored, and copy the
backups to another machine, for example with `rsync -a /var/backups/megarepo/ backup-server:megarepo/`.

### By hand

```bash
docker compose exec -T db pg_dump -U megarepo --no-owner --no-acl megarepo \
  | gzip > megarepo-db.sql.gz
docker compose run -T --rm --no-deps --entrypoint tar megarepo \
  -cf - --exclude '*.tmp' -C /opt/megarepo/data . | gzip > megarepo-blobs.tar.gz
```

On Kubernetes, with the PostgreSQL of the chart and a release named `megarepo`:

```bash
kubectl exec megarepo-postgresql-0 -- \
  sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" pg_dump -U megarepo --no-owner --no-acl megarepo' \
  | gzip > megarepo-db.sql.gz
kubectl exec deploy/megarepo -- tar -cf - --exclude '*.tmp' -C /opt/megarepo/data . \
  | gzip > megarepo-blobs.tar.gz
```

### Do I have to stop MegaRepo?

No, if you save **the database first**, as above. `pg_dump` sees one moment. What is
published after it is then in the archive but not in the database, which does no harm.
In the other order the database would list artifacts that are missing in the archive.

An artifact that is *deleted* or replaced between the two steps does no harm either: its file
stays for 24 hours (`megarepo.storage.deletion-grace-period`). If your backup takes longer than
that, set more. Before 0.12.0 the file went at once, so stop MegaRepo during the backup you make
before the upgrade: `docker compose stop megarepo`, then `docker compose start megarepo`. The
commands above work either way.

---

## 2. Restore

Into a new, empty environment or over an existing one; the steps are the same. You need
the Compose file and the `.env` of the installation, and both files of **one** backup.

**1. Stop MegaRepo and start the database alone.** On a new server there is nothing to
stop.

```bash
docker compose stop megarepo
docker compose up -d --wait db
```

**2. Restore the database.** Empty it first: tables left behind by a newer version would
make the next upgrade fail. **This deletes what is in the database now.**

```bash
docker compose exec -T db psql -U megarepo -d megarepo -q \
  -c 'DROP SCHEMA public CASCADE' -c 'CREATE SCHEMA public'

gunzip -c megarepo-db-20260328-020000.sql.gz \
  | docker compose exec -T db psql -U megarepo -d megarepo -q -o /dev/null \
      --single-transaction -v ON_ERROR_STOP=1
```

If anything fails, nothing is restored, and `psql` says why.

**3. Restore the data directory.** If there are files already, move them aside, so that
the two states do not mix. Delete them when everything works.

```bash
docker compose run -T --rm --no-deps --entrypoint sh megarepo \
  -c 'mv /opt/megarepo/data/blobs /opt/megarepo/data/blobs-before-restore'

gunzip -c megarepo-blobs-20260328-020000.tar.gz \
  | docker compose run -T --rm --no-deps --entrypoint tar megarepo -xf - -C /opt/megarepo/data
```

> **Archives made by `backup.sh` before 0.11.0** have an additional directory level.
> Look at the first line of `tar tzf <archive>`: if it is `data/`, unpack with
> `-C /opt/megarepo` instead. The earlier instructions missed that, and the artifacts
> ended up in `data/data/blobs`, where MegaRepo does not find them.

**4. Start MegaRepo**, in the version the backup comes from or a newer one:

```bash
docker compose up -d --wait
```

**5. Check.** The log must not say that a blob store is empty although the database lists
artifacts in it, and an artifact you have published yourself must be downloadable:

```bash
docker compose logs megarepo | grep -i "blob store"
curl -f http://localhost:8080/actuator/health
curl -fO -u deployer http://localhost:8080/repository/maven-releases/com/example/app/1.0/app-1.0.jar
```

Then run the task **Check blob stores** under **System → Tasks**. It compares the two parts:
`assetsWithoutContent` should be 0, see
[Disk Space and Orphaned Files](admin-guide.md#disk-space-and-orphaned-files). If you restore the
database alone, files that are newer than it count as orphaned. Leave
`megarepo.storage.remove-orphaned-files` off until you are sure that you do not need them.

### Without Docker

The same steps, with the tools on the machine. On a new server, first create the user and
the database, see [admin-guide.md](admin-guide.md#bare-metal).

```bash
systemctl stop megarepo
psql -h localhost -U megarepo -d megarepo -q \
  -c 'DROP SCHEMA public CASCADE' -c 'CREATE SCHEMA public'
gunzip -c megarepo-db-20260328-020000.sql.gz \
  | psql -h localhost -U megarepo -d megarepo -q -o /dev/null --single-transaction -v ON_ERROR_STOP=1

mkdir -p /var/lib/megarepo/data          # megarepo.data-directory
tar xzf megarepo-blobs-20260328-020000.tar.gz -C /var/lib/megarepo/data
chown -R megarepo: /var/lib/megarepo/data
systemctl start megarepo
```

---

## 3. Which Situation Is It?

| Situation | What to do |
|---|---|
| **An upgrade went wrong** | Restore the backup from before the upgrade, both parts, and start the old version: [Rollback Procedure](upgrade-guide.md#rollback-procedure) |
| **The database is lost, the artifacts are not** | Steps 1, 2, 4 and 5. What was published since the backup is still on disk but no longer listed: publish it again |
| **The artifacts are lost, the database is not** | Steps 1, 3, 4 and 5. What was published since the backup answers 404: publish it again. Proxy repositories fetch their artifacts again on the next request |
| **Both are lost** | All steps |
| **Move to another server** | Make the backup with MegaRepo stopped, copy it together with the Compose file and `.env`, then all steps on the new server |
| **A copy for tests** | All steps, then give the copy its own signing secret, or logins of one are valid on the other: [JWT Authentication](admin-guide.md#jwt-authentication). If a blob store is on S3, copy the bucket as well and point the copy to it: what is deleted in the copy is otherwise deleted for both |

Try a restore before you need one.
