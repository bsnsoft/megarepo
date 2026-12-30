# MegaRepo Administration Guide

## 1. Installation

### Docker Compose (Recommended)

Create a `docker-compose.yml`:

```yaml
services:
  megarepo:
    image: bsnsoft/megarepo:0.12.0
    ports:
      - "8080:8080"
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/megarepo?stringtype=unspecified
      SPRING_DATASOURCE_USERNAME: megarepo
      SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
      MEGAREPO_DATA_DIRECTORY: /opt/megarepo/data
    volumes:
      - megarepo-data:/opt/megarepo/data
    depends_on:
      db:
        condition: service_healthy
    restart: unless-stopped

  db:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: megarepo
      POSTGRES_USER: megarepo
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    volumes:
      - postgres-data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U megarepo"]
      interval: 5s
      timeout: 5s
      retries: 5
    restart: unless-stopped

volumes:
  megarepo-data:
  postgres-data:
```

Create a `.env` file alongside it, with a random password for the database. PostgreSQL takes it over at the
first start; to change it later, change it in the database as well.

```bash
echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)" > .env
```

Start with:

```bash
docker compose up -d
```

MegaRepo is available at `http://localhost:8080`. Log in as `admin` with the
password the first start has generated:

```bash
docker compose exec megarepo cat /opt/megarepo/data/admin.password
```

The web UI then asks for a password of your own, and the file is deleted. See
[Initial Admin Password](#initial-admin-password) for setting it yourself.

### Helm / Kubernetes

MegaRepo ships a Helm chart with a bundled PostgreSQL subchart (Bitnami).

```bash
helm install megarepo ./helm/megarepo \
  --set postgresql.auth.password=<db-password>
```

`helm status megarepo` shows how to read the generated password of `admin`. The
file is in the pod, not on the persistent volume, so read it before the pod is
replaced. To set the password yourself, add
`--set env.MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD=<password>`.

Key values in `values.yaml`:

| Value | Default | Description |
|---|---|---|
| `image.repository` | `bsnsoft/megarepo` | Container image |
| `image.tag` | `""` | Image tag. Empty: the release the chart belongs to. Avoid `latest`, see [Upgrading](#8-upgrading) |
| `image.pullPolicy` | `""` | Empty: the default of Kubernetes, `Always` for `latest` and `IfNotPresent` otherwise |
| `persistence.enabled` | `true` | Enable PVC for blob storage |
| `persistence.size` | `20Gi` | Blob store PVC size |
| `persistence.mountPath` | `/opt/megarepo/data` | Mount path inside the container. With any other path the artifacts are not on the volume |
| `podSecurityContext.fsGroup` | `101` | Group that gets write access to the volume; `null` where the platform assigns it (OpenShift) |
| `postgresql.enabled` | `true` | Deploy bundled PostgreSQL |
| `postgresql.auth.password` | `megarepo` | DB password (change this!) |
| `externalDatabase.host` | `""` | External DB when subchart disabled |
| `externalDatabase.password` | `""` | Its password. Empty: read from the Secret `<release>-megarepo-db-secret`, key `password`, which you create |
| `ingress.enabled` | `false` | Enable Ingress resource |
| `resources.requests.memory` | `256Mi` | Memory request |
| `resources.limits.memory` | `1Gi` | Memory limit |

For TLS with Ingress:

```yaml
ingress:
  enabled: true
  className: nginx
  annotations:
    cert-manager.io/cluster-issuer: letsencrypt-prod
  hosts:
    - host: megarepo.example.com
      paths:
        - path: /
          pathType: Prefix
  tls:
    - secretName: megarepo-tls
      hosts:
        - megarepo.example.com
```

Health probes are pre-configured against `/actuator/health`.

`springConfig` takes any property from the configuration reference below and mounts it as a Spring profile; an environment variable under `env` wins over it.

An upgrade stops the old pod before it starts the new one (`strategy: Recreate`), because the volume can be attached to one node only and two running instances would both execute the scheduled tasks. Expect a downtime of about a minute.

### Bare Metal

Requirements: Java 21+, PostgreSQL 16+.

1. Create a PostgreSQL database:
   ```sql
   CREATE USER megarepo WITH PASSWORD '<password>';
   CREATE DATABASE megarepo OWNER megarepo;
   ```

2. Download the MegaRepo JAR or build from source:
   ```bash
   ./gradlew :megarepo-app:bootJar
   ```

3. Run (JDK 21.0.13.1 or newer; on an older JDK add `-XX:-UseBASE64Intrinsics`
   to mitigate CVE-2026-114938):
   ```bash
   java -jar megarepo.jar \
     --spring.datasource.url='jdbc:postgresql://localhost:5432/megarepo?stringtype=unspecified' \
     --spring.datasource.username=megarepo \
     --spring.datasource.password=<password> \
     --megarepo.data-directory=/var/lib/megarepo/data
   ```

4. Read the initial password of `admin` from
   `/var/lib/megarepo/data/admin.password` and log in.

---

## 2. Configuration Reference

All properties can be set via `application.yml`, environment variables, or CLI flags. Environment variables use uppercase with underscores (e.g. `MEGAREPO_SECURITY_JWT_SECRET`).

### Database

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/megarepo?stringtype=unspecified
    username: megarepo
    password: megarepo
```

### Initial Admin Password

```yaml
megarepo:
  security:
    default-admin-password: ""          # Empty: generate a random one
```

There is no default password. On a new installation:

- **Property set** (`MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD`): `admin` gets this
  password and can use it right away. At most 72 bytes.
- **Property empty**: a random password is written to
  `<data-directory>/admin.password`, readable only by the user MegaRepo runs as.
  The log names the file, never the password. The web UI insists on a new password
  at the first login; the API and Basic Auth accept the generated one until then.
  The file is deleted once the password has been changed.

The property is only used while nobody has chosen a password. It never replaces
one, so it can stay in the configuration.

**The file is gone, and nobody has changed the password yet?** That happens when a
container without a volume for the data directory is replaced. Set the property and
restart; it replaces a generated password that has not been changed.

**Several instances** on one database agree on one password. Only the instance that
generated it has the file, unless they share the data directory.

`admin123`, the default of earlier versions, is refused as a new password and
ignored as a value of the property. For installations that still use it see the
[upgrade guide](upgrade-guide.md#default-credentials-removed).

### JWT Authentication

```yaml
megarepo:
  security:
    jwt:
      secret: ""                        # Empty: generate one and keep it in the database
      access-token-expiry: 12h          # UI session token lifetime (work-day friendly)
      max-session: 30d                  # How long tokens can be renewed after a login
    ldap:
      password-check-interval: 60s      # How long a password is not checked again; 0: every time
```

**Signing secret**: whoever knows it can issue an administrator token, so there is
no default. If the property is empty, MegaRepo generates a random secret on the
first start and keeps it in the database (table `instance_secrets`). Restarts do not
log anybody out, and all instances on the same database accept each other's tokens.

- Set `megarepo.security.jwt.secret` if you want to keep the secret out of the
  database and its backups: at least 32 random bytes, e.g. from
  `openssl rand -base64 48`, the same for all instances. A shorter one works, with a
  warning in the log.
- The placeholders from earlier versions of this documentation, such as
  `change-me-in-production`, count as empty.
- To replace a generated secret, run
  `DELETE FROM instance_secrets WHERE name = 'jwt-signing-secret';` and restart all
  instances. Do the same in a copy of the database that you use for another
  installation, e.g. staging: otherwise tokens of one are valid on the other.
- A new secret, however it comes about, ends all sessions and invalidates all API
  keys. Users log in again.

**UI sessions**: the web UI renews its token automatically every 15 minutes
while it is open (sliding session), so an active session never expires
mid-work; `access-token-expiry` is the maximum idle time before a new login
is required. After `max-session` the password is needed again in any case, also by a
script that renews its token with `POST /api/v1/security/auth/refresh`. A token says who
somebody is, not what they may do: the roles are read from the account, so a role that is
taken away is gone for running sessions as well. When a session does expire, the UI redirects to its own login
screen — the `WWW-Authenticate: Basic` challenge (and with it the browser's
native credentials popup) is only sent on the repository endpoints
(`/repository/**`, `/v2/**`), where Maven, npm, pip and Docker clients need it.

In the Helm chart the lifetime is exposed as `auth.accessTokenExpiry`.

### Data Directory and Blob Stores

The data directory holds the artifacts and, on a new installation, `admin.password`. Each
default repository has a blob store of its own, `blobs/<repository>` in the data
directory.

The path of a blob store is stored in the database, not in the configuration. When you
create one:

- A **relative path** belongs to the data directory. A leading `data/` stands for the data
  directory itself, so `data/blobs/team` and `blobs/team` are the same place.
- An **absolute path** is used as it is. In a container it has to be on a volume.

At startup the log names the absolute path of every blob store:

```
Initialized blob store 'maven-releases' (type=File, directory=/opt/megarepo/data/blobs/maven-releases)
```

It also warns when a blob store is empty although the database lists artifacts in it,
which usually means that the data directory or its volume is not the one it was before.
Installations from before 0.11.0 may have blob stores in the working directory instead,
see the [upgrade guide](upgrade-guide.md#the-data-directory-setting-takes-effect).

```yaml
megarepo:
  data-directory: ./data     # Relative to the working directory; better use an absolute path
```

### Disk Space and Orphaned Files

An artifact is an entry in the database and a file in a blob store. When it is deleted or
replaced, or its repository is deleted, only the entry goes at once. The file follows:

| Task | When | What it does |
|---|---|---|
| **Compact blob store** | daily at 02:00 | Deletes the files of artifacts that were deleted or replaced more than 24 hours ago, unless another artifact uses the same file, as Docker images do |
| **Check blob stores** | Sundays at 05:00 | Compares the files with the database, in both directions, and reports. Removes what is left of transfers that broke off |

The 24 hours are `megarepo.storage.deletion-grace-period`. They let a download finish that is
running, and they are the reason why a database backup made before the files still matches them:
do not make them shorter than your backup takes.

**Orphaned files** are files no artifact uses and no task is going to delete. Before 0.12.0 they
were left behind whenever an artifact was replaced; now it takes a crash in the middle of an
upload. The check counts them:

```bash
curl -s http://localhost:8080/api/v1/admin/blob-store-checks -H "Authorization: Bearer $TOKEN"
```

```json
[{
  "blobStore": "maven-snapshots",
  "checkedAt": "2027-01-10T05:00:04Z",
  "report": {
    "blobs": 48210, "bytes": 96420000000,
    "orphanedBlobs": 31877, "orphanedBytes": 61200000000,
    "orphanedExamples": ["vol-12/chap-345/0f8d…"],
    "orphanedBlobsRemoved": false, "removalPreventedBy": null,
    "assetsWithoutContent": 0,
### Blob Stores on S3

Artifacts can be in a bucket, at Amazon or on a server of your own that speaks S3. Create the
bucket and a key for it, then the blob store: *Repository → Blob Stores → Create Blob Store*, type
S3, or

```bash
curl -X POST http://localhost:8080/api/v1/blobstores/s3 \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name": "team", "bucket": "megarepo", "region": "eu-central-1", "prefix": "team/",
       "accessKeyId": "...", "secretAccessKey": "...", "endpoint": "https://s3.example.com"}'
```

- **Endpoint** is the address of your own server; leave it out for Amazon. MegaRepo puts the bucket
  into the path then (`https://s3.example.com/megarepo/...`). A server that only knows buckets as
  host names (`https://megarepo.s3.example.com/...`) cannot be used.
- **Region** has to be the one that the server is configured with, also if it is your own.
- **Prefix** is put in front of every key, so that several blob stores can share a bucket.
- MegaRepo stores, reads and deletes a small object before it creates the blob store. If that does
  not work, the answer has the reason, and nothing is created.
- The server may be in a private network. If its certificate is from an authority of your own, add
  that under *Security → SSL Certificates* first, see [below](#certificates-of-other-servers).
- An upload passes through a temporary file, because S3 wants to know the size in advance. The
  JVM's temporary directory (`-Djava.io.tmpdir`, `/tmp` by default) needs space for the largest
  artifacts, several at the same time.

**Permissions.** The key needs these, no more:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    { "Effect": "Allow",
      "Action": ["s3:ListBucket", "s3:ListBucketMultipartUploads"],
      "Resource": "arn:aws:s3:::megarepo" },
    { "Effect": "Allow",
      "Action": ["s3:GetObject", "s3:PutObject", "s3:DeleteObject",
                 "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"],
      "Resource": "arn:aws:s3:::megarepo/*" }
  ]
}
```

| Without | |
|---|---|
| `s3:PutObject` | Nothing can be uploaded |
| `s3:GetObject` | Nothing can be downloaded, and nothing larger than 100 MB uploaded |
| `s3:DeleteObject` | Files that are no longer used stay in the bucket |
| `s3:ListBucket` | The task **Check blob stores** fails |
| `s3:ListBucketMultipartUploads`, `s3:ListMultipartUploadParts`, `s3:AbortMultipartUpload` | Parts that a killed upload leaves behind stay, see below; the log has a warning |

Without one of the first three, no blob store can be created.

**Another key.** The settings of a blob store cannot be changed in the web UI yet. To replace its
key, change it in the database. MegaRepo uses it after at most 30 seconds, without a restart:

```sql
UPDATE blob_stores SET config = config || '{"accessKeyId": "...", "secretAccessKey": "..."}'
WHERE name = 'team';
```

**If the server is away**, requests for artifacts in the bucket are answered with 500, after about half
a minute if it accepts connections and does not answer. Everything else goes on, and MegaRepo continues by
itself when the server is back.

**Which servers.** MegaRepo is tested with SeaweedFS 4.59, Garage 2.6.0, versitygw 1.12.0 and RustFS
1.1.0. Tests with Amazon itself are not part of that. These are known limits there:

- MegaRepo needs an access key. It does not use the role of an EC2 instance or a pod.
- In a bucket with versioning, a deleted object stays as an old version and still costs money. Let a
  lifecycle rule remove old versions (`NoncurrentVersionExpiration`) after a few days.
- If the bucket encrypts with a key of your own in KMS, the access key needs permissions for that as well.

#### Large Objects on S3

S3 takes at most 5 GB in one request, so objects of more than 100 MB are uploaded in parts. The
object appears in the bucket when all parts are there, and not before. If an upload fails, its
parts are removed at once. If MegaRepo is killed during one, they stay behind: S3 lists them
nowhere among the objects, and still charges for them. The task **Check blob stores** removes
them, once they are older than the grace period. A lifecycle rule of the bucket
(`AbortIncompleteMultipartUpload`) does the same job.

    "remainsRemoved": 2, "remainsBytes": 1048576,
    "foreignFiles": 0, "foreignBytes": 0, "foreignExamples": []
  },
  "waiting": { "blobs": 12, "bytes": 24000000 }
}]
```

`waiting` are the files the first task will delete. The log of the check has the same numbers, and so
has *Repository → Blob Stores* in the web UI. To have the orphaned files deleted as well:

1. Look at the numbers. If they are much higher than you can explain, do not go on; the database
   may not be the one that belongs to the files.
2. Make a backup.
3. Set `megarepo.storage.remove-orphaned-files: true` (`MEGAREPO_STORAGE_REMOVE_ORPHANED_FILES=true`)
   and restart. The next check notes them for deletion, and **Compact blob store** deletes them
   after the 24 hours. You can leave the setting on.

Two situations prevent it, whatever the setting says, and `removalPreventedBy` tells: another
MegaRepo installation uses the same directory or bucket, or none of the files belongs to an
artifact in this database. Files younger than the grace period are not counted, and **files that
MegaRepo has not written are never deleted**; they are listed as `foreignFiles`.

> **A copy of your installation**, for a test for example, must not use the bucket or directory of
> the original. It does not know what the original stores, and it cannot be told apart from it
> either if its database is a copy.

`assetsWithoutContent` is the opposite: artifacts whose file is missing.
`GET /api/v1/admin/missing-blobs` [lists them](#finding-damaged-images), for repositories of every
format.

### Audit Log

```yaml
megarepo:
  audit:
    retention-days: 180   # 0 keeps all entries
    queue-capacity: 10000 # entries that may wait to be written
```

Downloads, uploads, deletions and proxy fetches are recorded in the table `audit_log`. The
task "Purge old audit log entries" deletes entries older than `retention-days`
(`MEGAREPO_AUDIT_RETENTION_DAYS`) every day at 04:00 UTC, and not before 24 hours have
passed since the installation or upgrade that introduced it.

Entries are written in the background, so they appear a moment after the request. When the
queue is full, requests wait for their entry to be written instead; entries are not
dropped. An orderly shutdown writes what is waiting. If the process is killed, the entries
of the last moment are lost.

*System → Audit Log* and `GET /api/v1/audit` filter by `repository`, `user`, `action`, `path`
(a part of it), `from` and `to`. All filters that are given apply together.

`GET /api/v1/audit/export?format=csv|json` takes the same filters and returns up to 10,000 entries.
In the CSV file, values that a spreadsheet would take for a formula have a single quote in front,
for example `'@acme/ui`. The JSON file contains them as they are; use it for further processing.

### Background Tasks

```yaml
megarepo:
  tasks:
    lease-duration: 5m  # at least 10s
```

A task runs in one instance at a time, also if several instances share the database. While
it runs, its state is `RUNNING`. If the instance dies, the task stays locked for up to
`lease-duration` and then starts again; a longer task extends its lock itself.

Name, schedule and state of a task can be changed under *System → Tasks* or with
`PUT /api/v1/tasks/{id}`. Schedules are Quartz expressions with seconds, such as
`0 0 3 * * ?` for every day at 03:00; anything else is refused with 400.

A task that fails shows `ERROR` with the reason, and runs again at its next scheduled time.
Tasks of the same type exclude each other. "Run" and `POST /api/v1/tasks/{id}/run` start a
task in the background and answer at once, with `409` if it is running already. "Stop" asks
the task to end; until it has, its state is `STOPPING`.

### Proxy Settings

```yaml
megarepo:
  proxy:
    user-agent: MegaRepo/1.0
    connect-timeout: 5s
    read-timeout: 30s            # longest silence, before and during the download
    retry-on-timeout: 1
    coalesced-wait-timeout: 5m   # wait for an artifact another request is fetching
    unreachable-pause: 30s       # skip an unreachable upstream, then one request tries again
    group-wait-timeout: 10s      # how long a group waits for one proxy to start answering
```

### Running Behind a Corporate Proxy

If MegaRepo itself has no direct internet access and all egress traffic must go
through a corporate forward proxy (often with authentication), configure the
global outbound proxy. It applies to **everything MegaRepo fetches**: the upstreams
of proxy repositories (Maven Central, PyPI, npmjs, Docker Hub, ...), the vulnerability
feeds (NVD, OSV, GitHub), the import from Nexus, looking up the certificate of a server,
and S3 blob stores created with 0.12.0 or later. LDAP does not use it.

```yaml
megarepo:
  outbound-proxy:
    enabled: true
    host: proxy.corp.example.com
    port: 3128
    # Optional: proxy authentication (Basic)
    username: megarepo
    password: change-me
    # Optional: hosts that bypass the proxy ('*' wildcard supported)
### Several Instances

Several instances of MegaRepo can work with one database, behind a load balancer, so that one can
fail. They share the work, and what one changes counts for the others at once or after at most 30
seconds: accounts, roles, repositories, blob stores, certificates, routing rules. A login is valid
on all of them, and a background task runs on one.

What they need:

- **Storage they all use.** Either the same data directory for all, on a file system that several
  machines can write to, or every blob store [on S3](#blob-stores-on-s3). The default repositories
  are in the data directory; with S3, create repositories of your own.
- **A load balancer that sends a client to the same instance every time**, by its address. A
  `docker push` sends a layer in several requests, and the instance that got the first one
  keeps it until the last. On another one the push fails.
- **An upgrade at the same time.** Stop all of them, then start the new version: one migrates the
  database, the others wait. An old version must not go on, it does not know the changes.

What each of them does for itself: it counts [wrong passwords](#wrong-passwords), so that an attacker has
as many attempts on each; it finds out which upstreams [cannot be reached](#when-an-upstream-cannot-be-reached);
and it reads the license when it starts. On the first start, the generated password of `admin` is in the
data directory of one of them; the logs tell which.

With the Helm chart:

```yaml
replicaCount: 2
persistence:
  accessMode: ReadWriteMany      # needs a storage class that can do that
service:
  sessionAffinity: ClientIP
```

The chart refuses more than one replica on a volume that only one node can use. An ingress controller has to
be told as well, because it does not go through the Service: with ingress-nginx, for example, by the annotation
`nginx.ingress.kubernetes.io/upstream-hash-by: "$binary_remote_addr"`.

This is tested with two instances, with a shared directory on one machine and with S3. It has not been tested
with NFS and other network file systems.

    non-proxy-hosts:
      - localhost
      - "*.internal.example.com"
```

The same settings via environment variables (e.g. for Docker, Kubernetes, or
Helm `values.yaml` → container env):

```bash
MEGAREPO_OUTBOUNDPROXY_ENABLED=true
MEGAREPO_OUTBOUNDPROXY_HOST=proxy.corp.example.com
MEGAREPO_OUTBOUNDPROXY_PORT=3128
MEGAREPO_OUTBOUNDPROXY_USERNAME=megarepo
MEGAREPO_OUTBOUNDPROXY_PASSWORD=change-me
MEGAREPO_OUTBOUNDPROXY_NONPROXYHOSTS=localhost,*.internal.example.com
```

With the bundled Helm chart, use the `outboundProxy` block in `values.yaml` —
it maps onto exactly these environment variables:

```yaml
outboundProxy:
  enabled: true
  host: proxy.corp.example.com
  port: 3128
  username: megarepo
  # Either inline (ends up in the pod spec) ...
  password: change-me
  # ... or preferably from an existing Kubernetes Secret:
  # existingSecret: megarepo-proxy-credentials
  # passwordKey: proxy-password
  nonProxyHosts:
    - localhost
    - "*.internal.example.com"
```

Notes:

- **Proxy login.** Sent to the proxy with every request, also for `https://` upstreams. The JVM
  property `jdk.http.auth.tunneling.disabledSchemes` no longer matters.
- **UI configuration takes precedence.** The values above are the
  *deployment-side defaults*. An administrator can override them at runtime under
  **System → HTTP** (see below); once saved, the UI configuration wins. If the UI
  has never been used, the deployment-side configuration here remains
  authoritative — so env-only installs are unaffected.
- **Legacy JVM properties keep working.** With `enabled: false` (the default),
  behavior is unchanged: `JAVA_TOOL_OPTIONS="-Dhttp.proxyHost=... -Dhttp.proxyPort=...
  -Dhttps.proxyHost=... -Dhttps.proxyPort=..."` is still honored. Note that this
  legacy path cannot carry proxy credentials — for authenticated proxies use
  `megarepo.outbound-proxy.*`.
- **Startup log**: when enabled, MegaRepo logs one INFO line
  `Outbound proxy enabled: <host>:<port> (auth: yes/no, ...)`. The password is
  never logged.
- Per-repository HTTP proxy settings (repository attribute `proxy.httpProxy`)
  take precedence over the global outbound proxy for that repository. Such a proxy has to be
  at an address MegaRepo [may connect to](#which-addresses-megarepo-connects-to), be the
  outbound proxy itself, or be listed under *Approved HTTP proxies of single repositories*
  (System → HTTP). The outbound proxy can be anywhere, also on the same machine.
- **S3.** `useOutboundProxy: false` in `POST /api/v1/blobstores/s3` keeps a blob store out of the
  proxy, for example for a MinIO in your own network; an entry in the non-proxy hosts does the
  same. Blob stores from before 0.12.0 keep connecting without it.
- **Two logins.** A repository can log in at its upstream while the forward proxy wants a
  login of its own. The proxy password goes to the proxy only and the upstream password to
  the upstream only. For `http://` upstreams the proxy can read the whole request, the
  upstream login included; use `https://` upstreams.

#### Configuring the proxy in the UI (System → HTTP)

The outbound proxy can also be configured at runtime in the web UI under
**System → HTTP** — useful when you cannot redeploy to change proxy settings, or
when the proxy details are not known at deployment time.

- Toggle **Route upstream traffic through a forward proxy**, then fill in
  **Host**, **Port**, optional **Username/Password**, and optional
  **Non-proxy hosts** (comma-separated, `*` wildcard supported).
- **Save** applies the change **immediately** — no restart. The live upstream
  HTTP client is rebuilt in place, so the next proxy-repository fetch uses the
  new configuration.
- **Precedence and fallback.** As soon as you save here, the UI configuration
  takes precedence over `megarepo.outbound-proxy.*` (Helm/env). A badge on the
  page shows whether the active configuration comes from the UI
  (*Managed in UI*) or from the deployment-side defaults (*Using environment
  defaults*). Installs that never touch this page keep using their env/Helm
  configuration exactly as before.
- **Password handling.** The proxy password is **write-only**: it is stored in
  the database and never sent back to the browser. Leave the password field
  blank when editing to keep the stored password unchanged; type a new value to
  replace it. As with LDAP bind passwords and SSL key material, MegaRepo stores
  this secret as a database column (there is no encryption-at-rest layer);
  protect the database accordingly.

### Certificates of Other Servers

MegaRepo accepts the certificates the Java runtime accepts, that is, those of the public
certificate authorities. If an upstream, your LDAP or S3 server, or a proxy that opens TLS
connections has a certificate of your own certificate authority, add it under
**Security → SSL Certificates**: paste it as PEM, or let MegaRepo show what the server sends and
compare the fingerprint. It counts at once, without a restart, for every outgoing connection:
upstreams of all formats, Docker registries, `ldaps://`, S3, the vulnerability feeds and the
import from Nexus.

- Add the certificate of the **authority**, usually the last one of the chain. It stays the same
  when the server gets a new certificate.
- An added certificate does not stand for other host names: the name in the certificate still has
  to match the one MegaRepo connects to.
- The page shows which certificates are trusted. One that has expired is not used any more; the
  log says so when that happens.
- With the API: `GET`/`POST /api/v1/security/ssl/truststore` (`{"pem": "..."}`),
  `PUT …/{id}` (`{"trusted": false}`), `DELETE …/{id}`.
- A trust store set with `-Djavax.net.ssl.trustStore` keeps working. It replaces the public
  authorities, the certificates added here come on top.

### Which Addresses MegaRepo Connects To

Whoever may create a repository decides what MegaRepo fetches, and an upstream can redirect it
elsewhere. So every connection for an upstream is checked at the moment it is made, each redirect
included, by the address it really goes to:

| Address | |
|---|---|
| Public | allowed |
| Private networks (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `100.64.0.0/10`, `fc00::/7`, …) | only if listed |
| This machine, link-local addresses, metadata services of cloud providers | never |

List the private networks your upstreams are in under **System → HTTP → Networks**, or for the
deployment:

```yaml
megarepo:
  network:
    allowed-private-networks: ["10.1.0.0/16", "192.168.1.5"]
```

As an environment variable: `MEGAREPO_NETWORK_ALLOWED_PRIVATE_NETWORKS=10.1.0.0/16,192.168.1.5`.
Both lists apply together. A request to an address that is not allowed is answered with 502, and
the log names the host. Remember the servers an upstream redirects to, such as the object storage
behind a registry.

**Behind an outbound proxy** it is the proxy that looks up names and connects. MegaRepo then judges
the name: addresses like above, and names that always mean this machine or a metadata service, such
as `localhost` or `metadata.google.internal`, are refused. Which other internal servers can be
reached is up to the rules of the proxy.

LDAP and S3 servers are not checked, only administrators can set them.

### Behind a Reverse Proxy

nginx, an ingress or a load balancer in front of MegaRepo tells in `X-Forwarded-*` headers who the
client is and which address it used. MegaRepo needs that for the audit log, for
[limiting wrong passwords](#wrong-passwords), for the links in npm and NuGet documents and for the
Docker login. Anybody can send these headers, so they count only from trusted proxies and are
removed from all other requests.

| MegaRepo runs | Trusted without a setting |
|---|---|
| on a server | proxies on the same machine |
| in a container | also the network of the container: nginx in the same Compose file, or on the host in front of a published port |
| in a container with the network of the host | proxies on the same machine |
| in Kubernetes | private addresses, where the pods of an ingress are |

**A proxy on another machine has to be listed**, under *System → HTTP → Networks* or for the
deployment. The latter replaces the defaults in the table:

```yaml
megarepo:
  network:
    trusted-proxies: ["10.0.0.5", "10.0.0.6"]   # MEGAREPO_NETWORK_TRUSTED_PROXIES
```

If a proxy that is not trusted sends such headers, the log and the page name its address. With
several proxies in a row, list all of them. `X-Forwarded-For`, `-Proto`, `-Host` and `-Port` are
read; `Forwarded` is not. `server.forward-headers-strategy` and `server.tomcat.remoteip.*` have no
effect any more.

### TLS

```yaml
server:
  ssl:
    enabled: true
    key-store: file:/path/to/keystore.p12
    key-store-password: changeit
    key-store-type: PKCS12
```

In production, TLS termination at a reverse proxy (nginx, Traefik, cloud LB) is usually preferable, see [Behind a Reverse Proxy](#behind-a-reverse-proxy).

### Upload Limits

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 1GB
      max-request-size: 1GB
```

### License

```yaml
megarepo:
  license:
    path: /etc/megarepo/megarepo.license   # or set MEGAREPO_LICENSE_PATH
```

---

## 3. Default Setup

On first run (empty database), MegaRepo automatically creates:

**Blob stores:** `default`, and one per repository with the same name (file-based, in the [data directory](#data-directory-and-blob-stores))

**Repositories (17 total):**

| Name | Format | Type | Remote URL |
|---|---|---|---|
| `maven-releases` | maven2 | hosted | -- |
| `maven-snapshots` | maven2 | hosted | -- |
| `maven-central` | maven2 | proxy | https://repo1.maven.org/maven2/ |
| `maven-public` | maven2 | group | maven-releases, maven-snapshots, maven-central |
| `npm-hosted` | npm | hosted | -- |
| `npm-proxy` | npm | proxy | https://registry.npmjs.org/ |
| `npm-public` | npm | group | npm-hosted, npm-proxy |
| `pypi-hosted` | pypi | hosted | -- |
| `pypi-proxy` | pypi | proxy | https://pypi.org/simple/ |
| `pypi-public` | pypi | group | pypi-hosted, pypi-proxy |
| `nuget-hosted` | nuget | hosted | -- |
| `nuget-proxy` | nuget | proxy | https://api.nuget.org/v3/index.json |
| `nuget-public` | nuget | group | nuget-hosted, nuget-proxy |
| `raw-hosted` | raw | hosted | -- |
| `docker-hosted` | docker | hosted | -- |
| `docker-hub-proxy` | docker | proxy | https://registry-1.docker.io/ |
| `docker-public` | docker | group | docker-hosted, docker-hub-proxy |

**Users:**

| User | Role | Initial Password |
|---|---|---|
| `admin` | `nx-admin` (full access) | generated or configured, see [Initial Admin Password](#initial-admin-password) |
| `anonymous` | `nx-anonymous` (read/browse) | none, cannot log in; used for requests without credentials |

**Scheduled tasks:**
- Cleanup repositories: daily at 01:00
- Compact blob store: daily at 02:00, see [Disk Space and Orphaned Files](#disk-space-and-orphaned-files)
- Check blob stores: Sundays at 05:00
- Purge negative cache: every 15 minutes
- Purge old audit log entries: daily at 04:00, see [Audit Log](#audit-log)

All times are UTC.

---

## 4. User Management

### Roles and Permissions

A user has one or more **roles**. A role consists of **privileges** and can contain other
roles. Both work as in Nexus and have the same names.

A privilege for a repository is called
`nx-repository-view-<format>-<repository>-<action>`. `*` stands for all formats,
repositories or actions. The formats are `maven2`, `npm`, `pypi`, `nuget`, `docker` and
`raw`. There is no list of privileges to maintain: any name of this form is valid, also for
a repository you create later.

| Action | Allows |
|---|---|
| `browse` | see the repository in the web UI and the API, and search it |
| `read` | the same, and download |
| `add` | publish, as long as nothing is replaced |
| `edit` | replace what is published: a file, a Docker tag, an npm dist-tag or deprecation |
| `delete` | delete artifacts |

Whoever publishes usually needs `browse`, `read`, `add` and `edit`; many clients look up what
is there before they upload. SNAPSHOT versions, `maven-metadata.xml` and checksums are written
again with every deployment and need `add` only.

`nx-repository-admin-<format>-<repository>-<action>` is about the repository itself:
`add` creates it, `edit` changes its settings and members, `delete` deletes it with everything
in it, `read` shows its settings. Everything else in the administration needs the role
`nx-admin`, which may do everything.

Built-in roles, which cannot be changed:

| Role | For | Privileges |
|---|---|---|
| `nx-admin` | administrators | everything |
| `nx-viewer` | people and builds that only download; LDAP users without a mapped group get it | `browse` and `read` for all repositories |
| `nx-publisher` | CI | `browse`, `read`, `add` and `edit` for all repositories |
| `nx-repository-manager` | people who set up repositories | all of `nx-repository-admin`, `browse` and `read` for all repositories |
| `nx-anonymous` | [requests without an account](#anonymous-access) | `browse` and `read` for all repositories |

Some rules to know:

- **Groups.** The permission on the group decides. Whoever may read a group can download what
  its members hold, those of groups inside it included, without any permission for the members
  themselves; the same goes for uploads that a group passes on to a member. Therefore only
  somebody who may read a repository can put it into a group, and only somebody who may add
  and edit there can make it the writable member. Permission to change the settings of that
  repository is enough for both. Messages and headers do not name members to somebody who has no
  permission for them; the log does.
- **Anonymous access comes first for reading.** While it is on, everybody can download what the
  role of `anonymous` allows, whatever their own role says: Maven, for example, asks without
  credentials first. To keep a repository from being read, restrict that role as well, or
  switch anonymous access off.
- **What is not allowed is not shown.** Lists, search and dashboard leave out repositories
  without `browse` or `read`. A request to one gets `403`, or `401` without an account, and so
  does a request to a repository that does not exist. The body and the log name the missing
  permission.
- **Changes take effect within half a minute**, for people who are logged in and for tokens
  too. On the instance where the change is made it is immediate.

### Turning Repository Permissions On

A new installation enforces permissions. **One that existed before 0.12.0 does not** until an
administrator says so: every account can read, publish and delete in every repository, as
before, and only `nx-admin` makes a difference. A warning at startup and in the web UI points
that out.

1. Open **Security → Repository Permissions**. The table shows which accounts have downloaded,
   published or deleted something in the last 30 days that their roles do not allow.
2. Give them a role that does, under **Users**. For CI that is usually `nx-publisher`, or
   [a role of your own](#creating-custom-roles) for single repositories. The table does not know
   who creates or changes repositories through the API, because the audit log does not contain
   it. Those accounts need `nx-repository-manager`.
3. When nobody is left in the table who should not be there, choose **Turn permissions on**.

If a build fails with `403` afterwards, the message says which permission is missing. Turning
permissions off again takes effect within half a minute.

The same with the API:

```bash
curl -H "Authorization: Bearer $TOKEN" \
  http://localhost:8080/api/v1/security/repository-permissions/preview | jq '.losses'

curl -X PUT http://localhost:8080/api/v1/security/repository-permissions \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"enforced": true}'
```

`certain: false` in the preview marks uploads that may still work: the role has one of `add` and
`edit`, and the audit log does not say whether something was replaced.

### Wrong Passwords

After 10 different wrong passwords for an account from one address within 15 minutes, further
ones from there are not checked any more but answered with **429** and `Retry-After`. This covers
every way to send a password: the login page, Basic authentication (Maven, npm, pip, `curl`) and
`docker login`. If an address tries many accounts, or an account is tried from many addresses, 3
A license that is uploaded in the web UI is stored as `megarepo.license` in the data directory. It
can be somewhere else:

are enough.

- **Nobody can lock an account.** Other addresses are not affected. An address the account has
  logged in from during the last 90 days is not limited for this account at all, so somebody who
  guesses behind the same gateway does not stop your builds.
- **Another spelling of the name is not another account.** `jdoe`, `JDoe` and `jdoe` with a space behind
  it are counted together.
- **Repeating the same wrong password counts once.** A forgotten job with an old password does no
  harm to others.
- Right passwords never count, however many logins there are at the same time.

Behind a reverse proxy that is not [trusted](#behind-a-reverse-proxy), all clients have one
address. The counts are kept in memory, for each instance.

### Passwords of Build Tools

Build tools such as Maven and pip send name and password with every request. MegaRepo checks a
password once and then takes it as right for a while, so a build is not slower with a password than
with a token. What it remembers is no password and of no use outside the running process.

- **Changes count as they do for tokens.** A new password, a locked account and a role that is taken
  away have an effect at once on the instance where they are made, and within half a minute on others.
- **Passwords of LDAP accounts** are checked with the directory once a minute. A password that was
  changed there works for that long afterwards. Set
  `megarepo.security.ldap.password-check-interval` to change the time, or to `0` to ask the
  directory with every request.

### Active Directory

Tested with a domain controller of Samba 4.22, which speaks the same protocol as Windows Server.
What Windows does differently is marked below.

1. **An account for MegaRepo.** Create an ordinary user in the domain, for example `svc-megarepo`, with a
   password that does not expire. It needs no rights beyond those of every user: MegaRepo only
   reads.

2. **The certificate.** Domain controllers have one from the certificate authority of the company.
   Get the certificate of that authority as a PEM file and paste it under **Security → SSL
   Certificates**, see [Certificates of Other Servers](#certificates-of-other-servers). MegaRepo can also
   show what the server sends, but only if its network is allowed under *System → HTTP → Networks*,
   which logging in with LDAP does not need.

3. **The server.** Under **Security → LDAP**, choose *Add Server* and *Fill in for Active Directory*, then
   enter:

   | Field | Value |
   |---|---|
   | Name | as you like |
   | Hostname | the full name of a domain controller, as it is in the certificate: `dc1.corp.example.com` |
   | Search Base | the root of the domain: `DC=corp,DC=example,DC=com` |
   | Login Name | `svc-megarepo@corp.example.com` |
   | Login Password | its password |

4. **Verify.** The button in the list logs in, looks for users and groups, and says what is missing.

5. **Roles.** To give roles by groups, create a role in MegaRepo with exactly the name of the group in
   Active Directory (its `cn`), and tick *Map LDAP Groups as Roles*. See
   [Roles From LDAP Groups](#roles-from-ldap-groups).

The same with the API:

```bash
curl -X POST http://localhost:8080/api/v1/security/ldap \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
    "name": "Corporate directory", "sortOrder": 1, "enabled": true,
    "protocol": "ldaps", "hostname": "dc1.corp.example.com", "port": 636,
    "searchBase": "DC=corp,DC=example,DC=com",
    "authScheme": "simple", "authUsername": "svc-megarepo@corp.example.com", "authPassword": "<password>",
    "connectionTimeout": 10, "retryDelay": 0, "maxRetries": 0,
    "userSubtree": true, "userObjectClass": "user", "userIdAttribute": "sAMAccountName",
    "userNameAttribute": "displayName", "userEmailAttribute": "mail",
    "ldapGroupsAsRoles": true, "groupType": "dynamic", "userMemberOfAttribute": "memberOf",
    "groupSubtree": true, "groupObjectClass": "group", "groupIdAttribute": "cn",
    "groupMemberAttribute": "member", "groupMemberFormat": "${dn}"
  }'
curl -X POST "http://localhost:8080/api/v1/security/ldap/Corporate%20directory/verify" \
  -H "Authorization: Bearer $TOKEN"
```

**What people type.** The name before the `@`, in any case: `jdoe`. `jdoe@corp.example.com` and
`CORP\jdoe` are refused. With `userPrincipalName` as *User ID Attribute*, it is `jdoe@corp.example.com` and
nothing else. Decide at the beginning, because the account in MegaRepo is called after it.

**Groups inside groups.** Active Directory lists only the groups that somebody is in directly, and not the
primary group (*Domain Users*). To count those above them as well, change the group mapping:

| Field | Value |
|---|---|
| Group Type | Static |
| Group Base DN | the unit with your groups, to keep the search short |
| Group Member Attribute | `member:1.2.840.113556.1.4.1941:` |
| Group Member Format | `${dn}` |

The number is a rule by which Active Directory follows the groups itself. With a group of 1,700
members, a login took as long as without it. Windows Server may need longer in a large domain.

**Accounts that nobody may use.** One that is disabled or has expired in Active Directory cannot log in. A
session that is open ends when it is renewed, which the web UI does every 15 minutes, and the roles from
groups are gone for all tokens of the account then. An account that Active Directory has locked
because of wrong passwords cannot log in either, but its sessions go on, because anybody could end them
otherwise. For this, the account of MegaRepo has to be allowed to read `userAccountControl` and
`accountExpires`. In a domain that has restricted that, *Verify* says so.

**Several domains.** MegaRepo looks for people and groups in the domain of the controller only. Add a
server for each domain, or use port `3269` instead of `636`: that is the global catalog, which has the
users of all domains of the forest, but not every group. It has been tested with one domain.

**Not possible:** StartTLS, and logging in with Kerberos or NTLM. Without TLS (`ldap`, port 389) a
domain controller refuses the password; Samba does so always, Windows if signing is required.

**Not tested, because it takes a Windows Server:** accents in names, which Windows ignores (`muller`
finds `müller`), and more than 1,500 groups of one account, which it returns in several pieces. MegaRepo
is prepared for both.

### Roles From LDAP Groups

With *Map LDAP Groups as Roles* (*Security → LDAP*), every login gives an account the roles that
have the same name as one of its groups in the directory. Groups without a role of their name are
ignored. An account whose groups give no role gets `nx-viewer`.

Roles you assign in MegaRepo are kept beside those:

| The role was … | The account leaves the group |
|---|---|
| given by the group | the next login takes the role away |
| assigned by hand | nothing changes |
| assigned by hand, and the group gives it as well | the account keeps it |

*Security → Users* marks the roles that come from a group with *(LDAP)*, and the API lists them in
`externalRoles`. Taking such a role away in MegaRepo lasts until the next login; remove the
account from the group instead. While the mapping is switched off, logins change no roles.

MegaRepo asks the directory when somebody logs in with name and password, and when a session or token
is renewed; an open web UI does that every 15 minutes. A role that is taken away then is gone for all
sessions and tokens of the account at once. For the renewal MegaRepo looks the account up as it does
before a login, with the user name and password in the settings of the LDAP server, if there are any.

- **The account is no longer in the directory, or Active Directory has it as disabled or expired:** it
  loses the roles of its groups, and its sessions are not renewed.
- **The directory does not answer:** sessions go on, but only until 24 hours after it last confirmed
  the account. Then the password is needed.
- **The account is only disabled in another directory** but still there with its groups: nobody can log
  in with it, but MegaRepo does not see that when it renews a session. How that is noted differs from
  one product to the next; so far MegaRepo only knows it for [Active Directory](#active-directory).
- **The directory does not say which groups the account is in:** the roles stay as they are. If it
  reports an error, a timeout or a limit for example, that is no answer, and nobody can log in until
  it is solved. If it shows no groups at all, logins go on, and the log says so: the account in the
  settings of the LDAP server may not be allowed to see them. If only some of the groups are hidden from
  it, MegaRepo cannot tell that from having left them.

A token that is not renewed is valid until it expires, for 12 hours unless configured otherwise. If
somebody has to lose access at once, lock the account in MegaRepo.

### Accounts From LDAP

The first login of somebody from the directory creates an account. A directory finds its entries
under many spellings: most ignore upper and lower case and spaces at the ends, Active Directory
ignores accents as well. All of them lead to the same account. It has the name from the attribute in
*User ID Attribute*, whatever was typed.

- **Lock an account to keep somebody out, do not delete it.** An account with the status `LOCKED` or
  `DISABLED` stays locked. **A deleted one comes back** with the next login as long as the
  directory accepts the password. It has the roles of its groups then, those assigned by hand are gone.
- **An entry with several names**, that is several values of the attribute, is one person. A new account
  gets the name that is in the DN, or else the first in the order of the alphabet.
- **A name should lead to one entry only.** If it leads to several, for example in different branches of the
  directory, nobody gets into the account of that name with another spelling, and a lock counts for all
  of them.
- **If the directory changes the name of somebody**, that is a new account for MegaRepo. Lock the old
  and the new one if the person has to stay out.
- **The account in the settings of the LDAP server must be allowed to read the attribute with the user
  name.** Otherwise existing accounts can log in, but no new ones are created.
- **Local accounts are never used for LDAP.** If the name of somebody in the directory leads to a local
  account, they cannot log in with their password from there. Delete the local account if it is meant to
  be the same person.

#### Several Accounts of One Person

Versions before 0.12.0 created an account for each spelling, so `jdoe` and `JDoe` can both exist. They
stay as they are, each with its roles, and whoever types one of the names uses that account. But they
are one person: **if one of them is locked, none can be used**, and the sessions and tokens of the others
end as well.

The log names such accounts at every start, and `GET /api/v1/security/users` lists for each account
the others in `sameNameAs`. Both go by the names alone. Accounts for different names of one entry are
named in the log when one of them logs in.

To clean up, give one account the roles it needs and **lock** or delete the others. Mind the
difference: a locked one keeps the person out altogether, so delete those that are only superfluous,
and delete the locked one last if you want to let somebody in again.

### Creating Users via API

```bash
# Authenticate first
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/security/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<password>"}' | jq -r '.token')

# Create a user
curl -X POST http://localhost:8080/api/v1/security/users \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "userId": "deployer",
    "firstName": "CI",
    "lastName": "Deployer",
    "emailAddress": "deployer@example.com",
    "password": "s3curePassw0rd",
    "status": "ACTIVE",
    "roles": ["nx-publisher"]
  }'
```

This is a user for CI: it can download, publish and replace artifacts in all repositories, but
not delete any or change a repository.

The status is one of `ACTIVE`, `CHANGE_PASSWORD` (has to choose a new password in the web
UI), `LOCKED` and `DISABLED` (both cannot log in). Upper and lower case do not matter; an
unknown status is refused with `400`.

Locking, disabling or deleting an account and changing its password also end its sessions and
tokens (API keys) for good, within half a minute.

### Creating Custom Roles

In the web UI, **Security → Roles** has a table to tick what a role may do in which
repository. With the API, a role for a team that publishes to its own Maven repository and
reads everything through the group:

```bash
curl -X POST http://localhost:8080/api/v1/security/roles \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "id": "team-a",
    "name": "Team A",
    "description": "Publishes to team-a-releases, reads through maven-public",
    "privileges": [
      "nx-repository-view-maven2-team-a-releases-browse",
      "nx-repository-view-maven2-team-a-releases-read",
      "nx-repository-view-maven2-team-a-releases-add",
      "nx-repository-view-maven2-team-a-releases-edit",
      "nx-repository-view-maven2-maven-public-browse",
      "nx-repository-view-maven2-maven-public-read"
    ],
    "roles": []
  }'
```

### Anonymous Access

Anonymous access is enabled by default. It lets everybody who can reach the instance download without an account: from every repository, or, where [repository permissions](#roles-and-permissions) are enforced, from those that the roles of the account `anonymous` allow (`nx-anonymous`: all). Uploading, overwriting and deleting always need an account, and so does the management API under `/api/v1`. Switched off, downloads need an account as well: a request without credentials gets a 401 with a challenge, which makes Maven, npm, pip, NuGet and Docker send the credentials they are configured with.

To switch it off:

```bash
curl -X PUT http://localhost:8080/api/v1/security/anonymous \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"enabled": false, "userId": "anonymous", "realmName": "NexusAuthorizingRealm"}'
```

The change takes effect immediately.

The account `anonymous` stands for these requests and is nobody's login: the web UI and the API reject it, and a client that sends its password can do no more than one that sends nothing.

Docker clients can pull without `docker login` while anonymous access is on. `docker push` always needs a login.

---

## 5. Repository Management

### Repository Types

- **Hosted**: stores artifacts uploaded directly (deploys, uploads).
- **Proxy**: caches artifacts fetched from a remote repository (Maven Central, npmjs.org, etc.). Subsequent requests are served from the local cache.
- **Group**: merges multiple hosted and proxy repositories under one URL. Clients configure one URL; MegaRepo searches member repos in order. The metadata links to the group as well, so a client needs credentials for the group only.

### How a Group Resolves a Request

Members are asked in their configured order, and the first one that has the artifact
answers. What happens at the others depends on why they do not:

| A member … | The group … |
|---|---|
| does not have the artifact (404) | asks the next member |
| is a proxy whose upstream fails, times out or is unreachable | asks the next member |
| is a proxy whose upstream does not start to answer within `megarepo.proxy.group-wait-timeout` (10 seconds) | asks the next members, and returns to the proxy if none of them has the artifact. It then gets the full read timeout |
| is a proxy whose [routing rule](#routing-rules) keeps the path back | asks the next member |
| refuses it (repository firewall, proxy blacklist: 403) | stops and answers 403 |

If no member has the artifact, the answer is **404** when every member could be asked and
**502** when one could not. Build tools remember a 404, some of them for a day, so a group
only sends it when it is certain.

- **Order hosted repositories before proxies.** Otherwise a package that somebody publishes
  to a public registry under the name of an internal one is delivered instead of it
  (dependency confusion). It also means that internal artifacts are found without asking
  the upstream: faster, also while the upstream is down, and without telling a public
  registry the names of internal packages. The groups of a new installation are set up
  this way. For others, MegaRepo logs a warning at every start, and the web UI points it
  out while you edit the members. See the
  [upgrade guide](upgrade-guide.md#hosted-repositories-first-in-groups) for how to switch.
- **Metadata.** `maven-metadata.xml` and NuGet version lists are merged from all members. npm
  packuments, PyPI index pages, NuGet registrations and NuGet search come from the first
  member that has them. If a proxy could not be asked, the document is still served, with
  the header `X-MegaRepo-Incomplete: <members>` and `Cache-Control: no-store`, and MegaRepo
  logs a warning: it may be missing versions. The header counts members that the caller may not know
  instead of naming them.
- **Groups in groups** are resolved. An inner group stands for its members at its position,
  a repository reachable twice is asked once, and groups that contain each other do no harm.

### Format-Native Endpoints

Clients access repositories at their native protocol endpoints:

| Format | Endpoint |
|---|---|
| Maven | `http://megarepo:8080/repository/{name}/` |
| npm | `http://megarepo:8080/repository/{name}/` |
| PyPI | `http://megarepo:8080/repository/{name}/` |
| NuGet | `http://megarepo:8080/repository/{name}/index.json` (V3 service index) |
| Raw | `http://megarepo:8080/repository/{name}/` |
| Docker | `http://megarepo:8080/v2/` (uses `megarepo.docker.default-repository` config) |

### Manual Uploads (Web UI / REST)

Besides the format-native publish mechanisms (`mvn deploy`, `npm publish`, `twine upload`, raw `PUT`), artifacts can be uploaded manually into **hosted** repositories — via the **Upload** page in the Web UI or via `POST /api/v1/components/upload` (multipart/form-data, authenticated). Proxy and group repositories are read-only.

| Format | Upload input | Notes |
|---|---|---|
| Maven | File(s) + groupId/artifactId/version, optional classifier/extension per file | Coordinates can alternatively be read from an uploaded `.pom`; a minimal POM can be generated (`generatePom=true`). `maven-metadata.xml` is regenerated automatically after upload. |
| npm | Package tarball (`.tgz`, from `npm pack`) | Name/version are read from the embedded `package.json`; registry metadata is generated dynamically. |
| PyPI | Distribution file (`.whl` / `.tar.gz`) + optional `name`/`version` | Name/version are derived from the standard distribution filename if omitted. |
| NuGet | Package (`.nupkg`, from `dotnet pack`) | Id/version/metadata are read from the embedded `.nuspec`; service index, version lists, registrations and search are generated dynamically. |
| Raw | File(s) + optional `directory` or `path` | Equivalent to a direct `PUT`. |
| Docker | — | Not supported: images consist of manifests + layers and must be pushed via `docker push` (Registry V2 API). |

```bash
# Maven: upload a JAR with coordinates, generate a POM, regenerate metadata
curl -X POST "http://localhost:8080/api/v1/components/upload?repository=maven-internal" \
  -H "Authorization: Bearer $TOKEN" \
  -F "groupId=com.example" -F "artifactId=my-lib" -F "version=1.0.0" \
  -F "generatePom=true" \
  -F "asset0=@my-lib-1.0.0.jar"

# npm: upload a tarball created with `npm pack`
curl -X POST "http://localhost:8080/api/v1/components/upload?repository=npm-internal" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@my-pkg-1.2.3.tgz"

# NuGet: upload a package created with `dotnet pack`
curl -X POST "http://localhost:8080/api/v1/components/upload?repository=nuget-hosted" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@MyPackage.1.0.0.nupkg"
```

Per-file attributes for Maven use the `<field>.<attribute>` convention, e.g. `-F "asset1=@my-lib-1.0.0-sources.jar" -F "asset1.classifier=sources" -F "asset1.extension=jar"`.

The answer contains `componentId`, the component the upload has become, for
`GET /api/v1/components/{id}`.

### Cleanup

A cleanup policy deletes the files that meet all of its criteria:

| Criterion | Deletes |
|---|---|
| `lastBlobUpdated` | what was stored more than this many days ago |
| `lastDownloaded` | what has not been downloaded for this many days, or was never downloaded and is that old |
| `releaseType` | only `RELEASES` or only `PRERELEASES` |
| `retainNVersions` | what is not among this many newest versions of a component. Selects nothing in Docker repositories |
| `regex` | files whose whole path matches the regular expression |

A policy applies to the repositories chosen in it, under *Repository → Cleanup Policies* or as
`repositories` in the API. If the policy has a `format`, they must have the same, also when a request
changes the format and leaves `repositories` out to keep them. **Without a repository it deletes nothing.** That is the state of all
policies from before 0.12.0, since there was no way to choose one. The page shows which files a
policy would delete at the moment, before it is saved; `POST /api/v1/cleanup-policies/preview`
does the same. The preview selects exactly what the task would.

```bash
curl -X POST http://localhost:8080/api/v1/cleanup-policies \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name": "old-snapshots", "format": "maven2",
       "criteria": {"lastDownloaded": 90}, "repositories": ["maven-snapshots"]}'
```

The task "Cleanup repositories" applies the policies, every day at 01:00. A policy with a
criterion that MegaRepo does not know, for instance one copied from Nexus, deletes nothing
and is marked in the list (`unknownCriteria`).

### npm Tags, Deprecation and Unpublishing

Hosted npm repositories answer `npm dist-tag add|rm|ls`, `npm deprecate` and `npm unpublish`.
`latest` follows npm: a publish moves it unless you pass `--tag`, and the first version of a
package always gets it. It can be moved (`npm dist-tag add pkg@1.2.3 latest`) but not removed.
A tarball uploaded through the web UI or REST carries no tag; it moves `latest` only to a higher
release version. When the version tagged `latest` is deleted, the highest remaining release
takes its place.

### Write Policy

The write policy of a hosted repository decides what an upload may do. It applies to every way
in: the native upload of the format, the Upload page and `POST /api/v1/components/upload`. Set
it when you create the repository or later under **Repositories → Edit**.

| Web UI | API value | Effect |
|---|---|---|
| Disable redeploy | `ALLOW_ONCE` | A stored artifact is never replaced. |
| Allow redeploy | `ALLOW` | An upload replaces what is stored. |
| Read-only | `DENY` | Uploads are refused. |

New Maven, npm, PyPI and NuGet repositories start with `ALLOW_ONCE`, raw and Docker
repositories and Maven repositories with `versionPolicy: SNAPSHOT` with `ALLOW`.

What `ALLOW_ONCE` means in detail:

- **Maven**: SNAPSHOT versions, `maven-metadata.xml` and checksums can always be written again.
  A file that a release does not have yet, such as a signature or a sources JAR, can be added.
- **npm**: dist-tags and deprecations can change, a published version cannot.
- **PyPI**: per file, so another wheel of the same version can be added.
- **Docker**: a tag cannot be moved to another image. Pushing the same image again is fine.
- **NuGet**: a version is never replaced, whatever the policy (`409`, which
  `dotnet nuget push --skip-duplicate` handles).

A refused upload gets `400` with the reason in the body, worded as in Nexus: `Repository does not
allow updating assets: <name>` or `Repository is read only: <name>`. npm and Maven 3.9 print it,
and `twine upload --skip-existing` recognizes it.

**Repeating an interrupted deployment.** A file whose transfer broke off is not stored and can
simply be sent again. If some files of a release had already arrived, the next `mvn deploy` stops
at the first of them, as it does with Nexus: delete the version (**Browse**, or
`DELETE /api/v1/components/{id}`) and deploy again. Deleting is not subject to the write policy.

```bash
# Change the policy of an existing repository. The request replaces all attributes,
# so read them first and send them back with the change.
curl -s http://localhost:8080/api/v1/repositories/maven-releases -H "Authorization: Bearer $TOKEN" \
  | jq '{online, attributes: (.attributes * {storage: {writePolicy: "ALLOW_ONCE"}})}' \
  | curl -X PUT http://localhost:8080/api/v1/repositories/maven-releases \
      -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d @-
```

An update that does not mention the write policy leaves it as it is.

### Creating a Repository via API

```bash
curl -X POST http://localhost:8080/api/v1/repositories \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "name": "maven-internal",
    "format": "maven2",
    "type": "HOSTED",
    "online": true,
    "blobStoreName": "default",
    "attributes": {}
  }'
```

For a proxy repository, include `attributes.proxy.remoteUrl`:

```bash
curl -X POST http://localhost:8080/api/v1/repositories \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "name": "jcenter-proxy",
    "format": "maven2",
    "type": "PROXY",
    "online": true,
    "blobStoreName": "default",
    "attributes": {
      "proxy": { "remoteUrl": "https://jcenter.bintray.com/" }
    }
  }'
```

#### Routing rules

A routing rule decides which paths a proxy may ask its upstream for. The usual reason is to keep
the names of internal packages inside: without a rule, a request for a version of
`com.example:billing` that does not exist yet goes on to Maven Central.

1. **Create the rule** (*Repository → Routing Rules*, or `POST /api/v1/routing-rules`):

   | Mode | The upstream is asked for |
   |------|---------------------------|
   | `BLOCK` | everything but the paths that match a pattern |
   | `ALLOW` | only the paths that match a pattern |

2. **Assign it** in the settings of each proxy repository it is meant for
   (`attributes.proxy.routingRule`). **A rule that no repository uses has no effect**; the list
   of rules shows by which it is used. Whoever may change the settings of a repository may
   assign one or take it out. Rules themselves are for `nx-admin`, so others have to know the name.

```bash
curl -X POST http://localhost:8080/api/v1/routing-rules \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name": "no-internal-names", "mode": "BLOCK",
       "matchers": ["/com/example/.*", "/@example/.*", "/simple/example-.*"]}'
```

A pattern is a Java regular expression for the **whole path** within the repository, starting with
a slash, as in Nexus: `/com/example/.*`, not `com/example`. Paths are compared in the spelling the
format uses itself, however a client writes them:

| Format | Path of a package |
|--------|-------------------|
| Maven, raw | `/com/example/app/1.0/app-1.0.jar` |
| npm | `/@example/app`, `/@example/app/-/app-1.0.0.tgz` |
| PyPI | `/simple/example-app/` with the normalised name and a slash at the end, `/packages/example_app-1.0.tar.gz` |
| NuGet | `/v3-flatcontainer/example.app/…`, `/v3/registrations/example.app/…`, in lower case |
| Docker | `/v2/example/app/manifests/1.0`, `/v2/example/app/blobs/sha256:…` |

What a rule keeps back is not looked up in the cache of the proxy either. A request to the proxy
itself is answered with 403. In a group the proxy counts as one that does not have the path: the
next member is asked, and if there is none, the answer is 404.

MegaRepo refuses to store a pattern that is no regular expression, that can never match, or that
takes too long. Should one take too long for some path nevertheless, it is left out for that path
and the log names it: a bad pattern lets a request through, it does not stop the builds. Rules
judge paths, not search terms, so what somebody types into `npm search` still reaches an upstream
that may be asked for `/-/v1/search`.

#### Upstream credentials

The login is sent to the server in `remoteUrl` and to no other: same scheme, host and port,
or `https` on port 443 instead of `http` on port 80. If the upstream redirects to another
server, or its metadata links to one, as PyPI indexes and NuGet service indexes may, that
request goes without the login. If such a server refuses access, the log names it. If it is
the same server under another name, use that address as `remoteUrl`.


If the upstream needs a login, add `username` and `password` to `attributes.proxy`
(or fill in **Upstream Authentication** when you edit the repository in the web UI).
The same two fields in `attributes.proxy.httpProxy` are for the HTTP proxy of a single
repository.

Passwords are **write-only**. No response contains them; `passwordSet: true` in their
place says that one is stored. When you update a repository with
`PUT /api/v1/repositories/{name}`:

| You send | Result |
|---|---|
| `password` missing, empty or `********` | the stored password is kept |
| a `password` | it replaces the stored one |
| `username` missing | the stored user name is kept as well |
| `username` empty (`""`) | user name and password are removed |

Leaving out the whole `httpProxy` block removes that proxy together with its password.

A stored password is only kept for the server it was entered for. If the scheme, host or
port of `remoteUrl` changes, or a different `httpProxy` is set, the request is answered
with 400 unless it contains the password again or removes the credentials.

Do not put credentials into the URL (`https://user:password@host/`): MegaRepo does not
use them for the login, and leaves them out of responses, logs and audit entries.

#### Exporting and importing repositories

**Export YAML** on the repository list (`GET /api/v1/admin/export-repos`, administrators
only) writes name, format, type, upstream URL and group members of every repository. The
file can be imported again with **Import** (`POST /api/v1/admin/import-repos`), which
creates the repositories that do not exist yet and leaves existing ones alone.

The export contains no credentials, because such a file is easily mailed or checked in. A
comment at the top names the repositories that have some, so you know where to enter them
again after an import into another instance. To move an installation including its
credentials, use a [database backup](backup-restore.md).

### NuGet

MegaRepo implements the **NuGet V3 protocol** (service index, flat container, registrations, search). The legacy V2/OData API is not provided — only the push endpoint uses the traditional `api/v2/package` path, as all NuGet clients do.

**Register the source** (hosted, proxy, or group repository — the URL always points at the repository's `index.json`):

```bash
dotnet nuget add source http://megarepo:8080/repository/nuget-public/index.json \
  --name megarepo
```

**API key = MegaRepo token.** `dotnet nuget push` authenticates via the `X-NuGet-ApiKey` header; MegaRepo accepts its standard JWT there (the same token used for `Authorization: Bearer`):

```bash
TOKEN=$(curl -s -X POST http://megarepo:8080/api/v1/security/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"deployer","password":"…"}' | jq -r '.token')

dotnet nuget push MyPackage.1.0.0.nupkg \
  --source megarepo --api-key "$TOKEN"
```

**Getting and resetting the API key in the UI.** Each user's API key is simply
their personal access token, so it is available without any API scripting on the
**Account** page (top-right user menu → *Account* → *NuGet API Key*):

- **Access** — the key is hidden behind a password prompt (Sonatype-style):
  enter your account password and click *Reveal key* before it is shown
  (masked by default; then use *Show* / *Copy*, or *Lock* to hide it again).
  Paste it as the `--api-key` value for `dotnet nuget push`, or as the bearer
  token / password for npm and Maven. The password is re-checked server-side via
  `POST /api/v1/security/users/me/verify-password`; LDAP-backed accounts have no
  local password and cannot use this reveal flow (use the login API to mint a
  token instead).
- **Reset** — *Reset API key* issues a fresh token for the account
  (`POST /api/v1/security/auth/regenerate-token`). Use this if a key may have
  leaked or as part of routine rotation; update any tooling that used the old
  key afterwards.

> **Note on revocation.** A reset does **not** invalidate the previous key — the old
> token keeps working until it expires (`megarepo.security.jwt.access-token-expiry`,
> default 12h). To end all keys of an account at once, change its password; locking or
> deleting the account does the same. A persistent, individually revocable
> personal-access-token model is planned; see the changelog.

Pushing an already existing version returns `409 Conflict` — NuGet versions are immutable, whatever the write policy of the repository. `1.0`, `1.0.0` and `1.0.0+build.7` are the same version, and so are `1.0.0-Beta` and `1.0.0-beta`. A version can be removed with `dotnet nuget delete MyPackage 1.0.0 --source megarepo --api-key "$TOKEN"` (this deletes the package version; MegaRepo does not keep unlisted-but-restorable versions).

**Restore** works against the same source:

```bash
dotnet restore   # uses the configured source
# or explicitly:
dotnet restore --source http://megarepo:8080/repository/nuget-public/index.json
```

Notes:

- All flat-container paths are **lowercase** (`v3-flatcontainer/{id}/{version}/…`), matching the dotnet client's URL construction. Mixed-case requests are tolerated and normalized.
- Proxy repositories are configured with the upstream **service index URL** as remote URL (default `https://api.nuget.org/v3/index.json`). The upstream resource map is cached using the repository's metadata TTL; packages and version lists are cached like every other proxy format.
- Group repositories serve their own service index and merge member version lists; package downloads, registrations and search are answered by the first member that has the package.

#### Legacy NuGet V2 (OData) clients

Hosted NuGet repositories also expose the older **V2 (OData) read API**, for
clients configured with a `.../api/v2`-style source or tools that still speak the
OData/Atom protocol (older `nuget.exe`, some CI tasks, legacy Visual Studio
package sources). Point such a client at the repository root
(`http://megarepo:8080/repository/<nuget-hosted>`); the following endpoints are
served as Atom/OData XML:

| Endpoint | Purpose |
|---|---|
| `GET $metadata` | OData EDMX schema for the `V2FeedPackage` entity |
| `GET FindPackagesById()?id='X'` | all versions of package `X` (Atom feed) |
| `GET Packages(Id='X',Version='Y')` | one package version (Atom entry) |
| `GET Search()?searchTerm='X'` | search, latest version per id (Atom feed) |

Package **content** is served by the same stored `.nupkg` as V3 — the V2 Atom
entries link to the V3 flat-container download URL, so one upload serves both
protocols. **Push is unchanged** (`PUT .../api/v2/package` with the API key /
bearer token); V3 remains the primary, recommended protocol.

Scope/limitations of the V2 layer: it is **hosted-only** (proxying a remote V2
feed is not supported — use a V3 proxy upstream), and it implements the read
functions clients actually call rather than the full OData query grammar
(`$filter` / `$orderby` / `$top` / `$skip` are not interpreted). For new setups,
prefer the V3 endpoints.

### Docker

Where [repository permissions](#roles-and-permissions) are enforced, `docker login` and
`helm registry login` need `read` on the repository behind the address, and pushing needs
`read` and `add`. Pointing an existing tag at another image needs `edit`.

#### Deleting images

| Request | Effect |
|---|---|
| `DELETE /v2/<image>/manifests/<tag>` | Deletes the tag. The image can still be pulled by its digest and by other tags. |
| `DELETE /v2/<image>/manifests/<digest>` | Deletes the image and all its tags. |

Neither deletes layers, because other images can use them. That is what the task type
`docker.gc` (**System → Tasks**, "Docker Garbage Collection") is for: it deletes layers and
configs no manifest of the repository refers to. It is not set up by default. Create it with
a schedule if you delete images or use cleanup policies; otherwise no disk space is freed.

- An image without a tag, for instance the previous `latest`, still counts as an image and
  keeps its layers until it is deleted by its digest or by a cleanup policy.
- A push uploads the layers first and the manifest last, so layers without a manifest are
  left alone for `megarepo.docker.gc.grace-period` (`MEGAREPO_DOCKER_GC_GRACEPERIOD`,
  default `24h`). Set it to more than your longest push takes. An upload that has received
  nothing for that long is given up.
- If a manifest cannot be read, the task deletes nothing from that repository and shows
  `ERROR` with the name of the manifest. Push that image again or delete the manifest.

#### Cleanup policies

[Policies](#cleanup) apply to tags and manifests, never to layers. A manifest stays while a tag that
stays points to it, while an index (multi-platform image) lists it, or while it is attached
to an image, as signatures are. "Last downloaded" counts every request for a tag or its
digest, also from a client that has the image already and only checks for a new version. An
index and its platforms may take two runs to go. The layers go with the next `docker.gc`, and
their files [24 hours later](#disk-space-and-orphaned-files).

#### Proxy repositories

- **Upstream login.** With `proxy.username` and `proxy.password`, MegaRepo logs in at the
  registry. Use it for private images, and for Docker Hub also because its pull limit is
  lower without an account.
- **Where the password goes.** Only to the host of the remote URL and, for Docker Hub, to its
  token server `auth.docker.io`. Some registries let another host issue the tokens. MegaRepo
  then asks that host for a token without the password and logs a warning with both names.
  If the host is the right one, allow it:

  ```yaml
  megarepo:
    docker:
      proxy:
        token-servers:
          - registry.gitlab.com=gitlab.com
  ```

  or `MEGAREPO_DOCKER_PROXY_TOKENSERVERS=registry.gitlab.com=gitlab.com`. The token server
  has to use `https`.
- **Tags** are checked again when they are older than `proxy.metadataMaxAge` (default 5
  minutes), with a request that Docker Hub does not count as a pull. If the upstream does not
  answer, has reached its limit or refuses the login, the cached tag is served and the log
  says so. An image that is not cached is answered with `429` or `502` then.
- **Official images** of Docker Hub can be pulled by their short name (`nginx` instead of
  `library/nginx`).

#### One address for all images

Docker sends every request to `/v2/` at the root of the server, and MegaRepo passes them to one
repository, `docker-hosted` by default. Images of Docker Hub are not in there. To push your own
images and pull public ones through the same address, use a group:

1. Give the group a member that takes uploads: *Uploads to this group* in its settings, or
   read the repository, add `"writableMember": "docker-hosted"` to `attributes.group`, and send
   it back:

   ```bash
   curl -s http://localhost:8080/api/v1/repositories/docker-public -H "Authorization: Bearer $TOKEN" \
     | jq '{online, attributes: (.attributes | .group.writableMember = "docker-hosted")}' \
     | curl -X PUT http://localhost:8080/api/v1/repositories/docker-public \
         -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d @-
   ```

2. Set `MEGAREPO_DOCKER_DEFAULT_REPOSITORY=docker-public` (`megarepo.docker.default-repository`)
   and restart.

```bash
docker login megarepo.example.com
docker pull megarepo.example.com/library/alpine      # from Docker Hub, cached
docker push megarepo.example.com/team/app:1.0        # into docker-hosted
```

A group of Docker repositories works [like every other group](#how-a-group-resolves-a-request):
the first member that has the image answers, hosted ones first. The lists of tags and images cover
all members. A push goes to the writable member; without one it is refused with 405. Layers of a
base image that only another member has are copied into that repository, so an image is always
complete where it was pushed.

With [permissions per repository](#roles-and-permissions), those on the group count, also for
`/v2/`: give accounts that push `read`, `add` and `edit` for `docker-public`. Permissions for
`docker-hosted` alone are no longer enough after step 2.

Before it uploads something, a client asks whether it is there already. If a proxy in the group cannot
reach its upstream then, the answer to somebody who may push is what the other members have, so a push
does not depend on Docker Hub. A pull is answered with 502 in that case, see
[above](#how-a-group-resolves-a-request). This is tested with `helm push`. A client that asks for the
manifest in another way may still be answered with 502; it can push to `docker-hosted` directly.

#### Finding damaged images

```bash
curl -s http://localhost:8080/api/v1/admin/missing-blobs?repository=docker-hosted \
  -H "Authorization: Bearer $TOKEN"
```

lists artifacts whose content is missing from the blob store, for repositories of every
format, and Docker images that lack a layer (`missingParts`). It only reads. A response covers
as many artifacts as can be checked in 20 seconds; `continuationToken` leads to the next. See the
[upgrade guide](upgrade-guide.md#docker-images-that-earlier-versions-have-damaged) for a
script and for what to do about the results.

### Proxy Cache Behavior

Proxy repositories cache remote artifacts locally. Cached artifacts are stored in the configured blob store. MegaRepo includes a scheduled task to purge negative cache entries every 15 minutes (configurable). The proxy connects with:

- Connect timeout: 5s (configurable via `megarepo.proxy.connect-timeout`). A connection
  attempt that times out is not repeated.
- Read timeout: 30s (configurable via `megarepo.proxy.read-timeout`). This is the longest
  silence MegaRepo accepts from an upstream, until the response starts and between any two
  pieces of the body. It does not limit how long a large download takes.
- 1 retry on timeout (configurable via `megarepo.proxy.retry-on-timeout`), for the time until
  the response starts

Artifacts are streamed from the upstream into the blob store and served from there; they are
never held in memory. A transfer that breaks off is not cached. Those for an S3 blob store pass through
a [temporary file](#blob-stores-on-s3).

#### When an Upstream Cannot Be Reached

After a failed connection or a timeout, MegaRepo skips that upstream for
`megarepo.proxy.unreachable-pause` (30 seconds) instead of letting every request wait for the
same timeout. After that, a single request tries it again while the others go on skipping it.
Any answer ends the outage, including 401, 403, 404, 429 and 5xx: the upstream is there.

During an outage

- cached artifacts and metadata are served, also after they have expired;
- a group goes straight to its next member;
- everything else gets **502** at once, with the reason and the time of the next try in the
  body: `The upstream of proxy repository 'maven-central' is unavailable: it does not accept
  connections (timeout). Next try in 21 s.`

The log has a warning when an outage begins and an entry when it ends. The page of the
repository in the web UI shows the reason. For administrators, the dashboard lists every
upstream that does not work, which includes errors, refused logins and exhausted limits, and
*Check now* on the page of the repository asks at once instead of after the pause. There are
[metrics](monitoring.md#custom-megarepo-metrics). Each instance finds out for itself, and a
restart or a change of the repository's proxy settings starts from scratch.

For a single repository, set `attributes.proxy.unreachablePauseSeconds` through the REST API;
`0` turns the pause off. Docker proxies use their own connection and are not covered.

#### Requests for the Same Artifact

Requests for an artifact that is already being fetched wait for that fetch instead of
starting their own. After `megarepo.proxy.coalesced-wait-timeout` (5 minutes) they are
answered with 503 and `Retry-After`.

### Repository Firewall — CPE vs. purl comparison report

Phase 1 of the repository firewall replaces CPE product-name guessing with purl
identity. Before anything starts enforcing, the change can be measured against
your own components: the report runs both matching methods over every component
in the instance and lists where they disagree.

It is **read-only** — it writes nothing, blocks nothing, and makes no network
call; both methods answer from local tables. It is a full scan of `components`
plus several indexed advisory queries per component, so run it deliberately
rather than on a schedule.

Requires the `nx-admin` role.

```bash
# human-readable
curl -u admin -o report.md \
  'https://megarepo.example.com/api/v1/admin/firewall/cpe-purl-comparison/markdown'

# machine-readable
curl -u admin -H 'Accept: application/json' -o report.json \
  'https://megarepo.example.com/api/v1/admin/firewall/cpe-purl-comparison'
```

Optional query parameters (all have defaults; out-of-range values are clamped,
not rejected):

| Parameter | Default | Meaning |
|---|---|---|
| `repositoryId` | all | Repeat to restrict the scan to specific repositories |
| `pageSize` | 500 | Components compared per batch; each batch is one short read-only transaction |
| `maxComponents` | 100000 | Hard stop; the report says when it truncated |
| `maxSamplesPerKind` | 25 | Worked examples kept per case class — counts are always complete |
| `includeAgreementSamples` | false | Also keep examples where both methods agree |

Run it only after both the NVD sync and the advisory ingest have completed at
least once. The report states the row counts of both stores before any of its
own numbers, and refuses to draw a conclusion when one side is empty.

### Repository Firewall — turning enforcement on

Blocking is off until you switch it on, and it takes **two** switches:

1. **The global master switch.** Ships off. While it is off, nothing is ever
   blocked, whatever a single repository is set to. Set
   `megarepo.firewall.enforcement.enabled` (env
   `MEGAREPO_FIREWALL_ENFORCEMENT_ENABLED`) for a deployment-side default; once
   the switch has been set through the API/UI, the stored value wins and the
   property is ignored — the same layering `megarepo.outbound-proxy.*` uses.
   Flipping it takes effect **without a restart**.
2. **The repository's mode**, in `firewall_repository_config.mode`:
   * `OFF` — not looked at.
   * `AUDIT` — violations are recorded, every download is served.
   * `QUARANTINE` — violations are recorded **and** blocking rules are honoured,
     but only while the master switch is on.

The master switch exists so that one mistyped repository mode cannot break every
build against that repository, and so that "turn it off" is a single step when a
policy turns out to be too strict.

**Components already in the repository are never blocked.** When enforcement is
switched on for the first time, MegaRepo records the moment. Anything stored
before it — proxy cache entries, uploaded artifacts — is recorded as a violation
but still served; only content pulled in afterwards is denied. Turning
enforcement off and on again does not move that mark.

**What the default policy blocks.** A repository with no policy assigned uses the
policy named `Default`, which blocks a component when either applies:

| Rule | Blocks when |
|---|---|
| `CVSS_THRESHOLD` | an advisory scores CVSS ≥ 9.0 (critical) |
| `KNOWN_MALICIOUS` | an advisory flags the package as malicious (OSV `MAL-…`) |

Both act only on advisories that named the package by purl (OSV, GHSA). NVD
matches derived from a CPE product name are recorded but never block on their
own, because two unrelated packages can share a product name. Set
`"minConfidence": "HEURISTIC"` in a rule's `config` to change that. Rules with
action `WARN` record and never block. The rule types `LICENSE`, `MIN_AGE`,
`UNKNOWN_COMPONENT`, `TYPOSQUAT` and `NAMESPACE_CONFUSION` are not part of the default
policy; the policy editor explains each of them.

**A blocked download** answers `403` with a readable body naming the component,
the rule and the advisory ids, so the reason is visible in a Maven/npm build log
rather than only in MegaRepo. The same facts are repeated in the
`X-MegaRepo-Firewall-*` response headers for clients that hide error bodies.

**An upload is judged like a download**, whichever way it takes into a hosted
repository in `QUARANTINE` mode: the native client, the Upload page or
`POST /api/v1/components/upload`. Through a group, the writable member's mode and
policy decide. A refused upload answers the same `403` and changes nothing; an
artifact it would have replaced stays. Exemptions and releases from quarantine count
for uploads as well. `maven-metadata.xml` and checksums are not judged, and neither
are Docker images, which no advisory names by package.

**If the firewall cannot answer in time** (`megarepo.firewall.enforcement.evaluation-timeout`,
default 2s), the repository's `fail_mode` decides: `FAIL_OPEN` (the default)
serves the artifact, `FAIL_CLOSED` denies it. Evaluation only reads the local
database — no advisory feed is contacted on the download path.

---

## 6. Backup & Restore

### Backup

Two things to back up:

1. **PostgreSQL database**: users, roles, repositories, the list of artifacts, and the
   generated JWT signing secret. Keep the dump as private as a password.
2. **Data directory**: the artifacts themselves.

```bash
./tools/backup.sh -c docker-compose.prod.yml -d /var/backups/megarepo
```

### Restore

Both parts, from the same backup. [backup-restore.md](backup-restore.md) has the commands
for Docker, Kubernetes and bare metal, and says what to do when only one part is lost.

---

## 7. Monitoring

### Health Endpoint

MegaRepo exposes Spring Boot Actuator at:

```
GET /actuator/health
```

Response when healthy:

```json
{ "status": "UP" }
```

This endpoint is used by Kubernetes liveness/readiness probes and Docker health checks. It needs no
login. With the login of an administrator (`nx-admin`), the answer also contains `components`: the
database, the blob stores with their directories, and the disks. All other accounts get the same as
without a login.

### Logging

MegaRepo logs to stdout (standard for containers). Key log messages:

- `MegaRepo started on port 8080` -- successful startup
- `Initialized blob store 'default' (type=file, directory=/opt/megarepo/data/blobs/default)` -- blob store ready, and where it is
- `Created default repository: maven-central (maven2/PROXY)` -- first-run setup
- `Failed to initialize blob store` -- blob store misconfiguration

In Docker Compose, view logs with:

```bash
docker compose logs -f megarepo
```

### Metrics

The `/api/v1/metrics` endpoint provides repository and system metrics for monitoring dashboards.
For Prometheus and Grafana, see [monitoring.md](monitoring.md).

---

## 8. Upgrading

### Docker Compose

Make a backup, set `MEGAREPO_VERSION` in `.env` to the new version, then:

```bash
docker compose -f docker-compose.prod.yml pull megarepo
docker compose -f docker-compose.prod.yml up -d megarepo
```

Pending database migrations are applied at startup. The [upgrade guide](upgrade-guide.md) has the whole procedure, the way back, and what changes in each version.

### Kubernetes / Helm

Recommended — pin the new release tag explicitly (tags are listed on
[Docker Hub](https://hub.docker.com/r/bsnsoft/megarepo/tags)):

```bash
helm upgrade megarepo ./helm/megarepo --set image.tag=<new-version> --reset-then-reuse-values
```

`--reset-then-reuse-values` (Helm 3.14 or newer) keeps the values you have set and takes everything else from the new chart. Do not use `--reuse-values`: it keeps the defaults of the old chart too, and corrections to them never reach your installation. With an older Helm, pass your values with `-f values.yaml`.

**Upgrading to 0.11.0:** earlier versions of the chart did not store the artifacts on the volume, and the upgrade deletes them with the old pod. Save them first, see [upgrade-guide.md](upgrade-guide.md#helm-artifacts-were-not-stored-on-the-volume).

Without `image.tag` the chart installs the release it belongs to, so an upgrade of the
chart is an upgrade of MegaRepo. Earlier charts installed `latest`. If your values still
say so, remove `image.tag` and `image.pullPolicy`: with `latest`, a pod that is merely
rescheduled may come back as a new version and migrate the database, without a backup.

### Bare Metal

Replace the JAR file and restart the service. Flyway handles migrations on startup.

### Pre-Upgrade Checklist

1. Back up the database and blob store (see Section 6).
2. Check the release notes for any breaking changes.
3. Test the upgrade in a staging environment first.
4. Ensure the application starts and `/actuator/health` returns UP.

---

## 9. Troubleshooting

### Port 8080 Already in Use

```
Web server failed to start. Port 8080 was already in use.
```

Change the port: `server.port=9090` or `SERVER_PORT=9090`.

### Database Connection Refused

```
Unable to obtain connection from database
```

- Verify PostgreSQL is running: `pg_isready -h localhost -p 5432`
- Check `SPRING_DATASOURCE_URL` points to the correct host/port
- In Docker Compose, ensure `depends_on` with `service_healthy` is set (it is by default)

### Flyway Migration Conflicts

```
Migration checksum mismatch
```

This means a migration file was modified after being applied. Never edit applied migrations. Contact support if this occurs after an upgrade.

### Database Was Used by a Newer Version

```
The database was last used by a newer version of MegaRepo.
```

MegaRepo has been started in an older version than before. Start the newer one again, or restore the backup from before the upgrade: [Rollback Procedure](upgrade-guide.md#rollback-procedure).

### Cannot Write the Initial Administrator Password

```
Cannot write the initial administrator password to /opt/megarepo/data/admin.password
```

Only on a new installation: the start stops here, because nobody would know the
password otherwise. Make `megarepo.data-directory` writable for the user MegaRepo runs
as, or set `megarepo.security.default-admin-password`. The next start continues where
this one stopped.

### Upstream Refused: "is in a private network", "never connects to those"

The upstream, or a server it redirects to, has an address MegaRepo does not connect to. See
[Which Addresses MegaRepo Connects To](#which-addresses-megarepo-connects-to). For an upstream on
the same machine, use the address of the machine in the network instead of `localhost`, and allow
that. In a Compose file, use the name of the service and allow the network of the containers.

### Upstream Refused: "PKIX path building failed"

The server has a certificate of an authority Java does not know. See
[Certificates of Other Servers](#certificates-of-other-servers).

### Proxy Timeout to Remote Repository

```
Read timed out ... for remote repository maven-central
```

- Increase `megarepo.proxy.read-timeout` (default 30s)
- Check network/firewall rules from the MegaRepo host to the remote URL
- Verify DNS resolution works inside the container

### Blob Store Path Not Writable

```
Failed to initialize blob store 'default'
```

- Ensure the data directory exists and is writable by the application user
- In Docker, check the volume mount: `megarepo-data:/opt/megarepo/data`
- On bare metal, check the permissions of `megarepo.data-directory`. The log names the directory of every blob store, and `/actuator/health` lists them for administrators

### Out of Memory

Increase JVM heap:
```bash
JAVA_OPTS="-Xmx1g" docker compose up -d
```
Or in Helm: `env.JAVA_OPTS: "-Xmx768m"`.

### Large File Upload Fails

If uploads fail for large artifacts, check the multipart limits:
```yaml
spring.servlet.multipart.max-file-size: 1GB
spring.servlet.multipart.max-request-size: 1GB
```
Also check any reverse proxy limits (e.g. nginx `client_max_body_size`).
