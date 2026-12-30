# Migrating from Sonatype Nexus to MegaRepo

This guide covers migrating from Sonatype Nexus Repository Manager (OSS or Pro) to MegaRepo. MegaRepo is designed as a Nexus-compatible alternative, so many concepts map directly.

---

## 1. Concept Mapping

| Nexus Concept | MegaRepo Equivalent | Notes |
|---|---|---|
| Hosted repository | Hosted repository | Same concept, same behavior |
| Proxy repository | Proxy repository | Same concept; MegaRepo caches remotely fetched artifacts |
| Group repository | Group repository | Same concept; ordered member list, merged responses |
| Blob store (file) | Blob store (file) | Default blob store created automatically |
| Blob store (S3) | Blob store (S3) | Create it via the admin UI or `/api/v1/blobstores/s3` |
| Realms | JWT + RBAC | MegaRepo uses JWT tokens, not session-based auth |
| Roles | Roles | Privilege-based roles, nestable |
| Privileges | Privileges | The repository privileges, with the same names and meaning. See [4.3](#43-migrate-roles) |
| Content selectors | Not yet supported | Use repository-level privileges instead |
| Routing rules | Routing rules | Same modes and patterns. Not imported: create them and assign them to the proxies, see [admin-guide.md](admin-guide.md#routing-rules) |
| Cleanup policies | Cleanup policies | Available via `/api/v1/cleanup-policies` |
| Tasks (scheduled) | Scheduled tasks | Pre-configured for cleanup, compaction, cache purge |
| Docker Bearer Token | Docker V2 API | MegaRepo serves `/v2/` directly |
| Nexus REST API (`/service/rest/`) | MegaRepo API (`/api/v1/`) | Similar structure, different base path |
| Repository endpoint `/repository/{name}/` | `/repository/{name}/` | Same URL pattern |
| Anonymous access | Anonymous access | Enabled by default with browse/read privileges for all repositories |
| LDAP integration | LDAP integration | Available via `/api/v1/security/ldap` |

---

In the commands below, `<nexus-password>` is the administrator password of your old
Nexus and `<megarepo-password>` the one of MegaRepo (see
[Initial Admin Password](admin-guide.md#initial-admin-password)).

## 2. Repository Migration

### Import the Repository Definitions

MegaRepo can read the list of repositories from your Nexus and create the missing ones:
in the admin UI on the **Repositories** page, or with the API. The preview only shows what
would happen.

```bash
TOKEN=$(curl -s -X POST http://megarepo:8080/api/v1/security/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<megarepo-password>"}' | jq -r '.token')

for step in preview execute; do
  curl -X POST http://megarepo:8080/api/v1/admin/migrate/nexus/$step \
    -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' \
    -d '{"nexusUrl": "https://nexus.example.com", "username": "admin", "password": "<nexus-password>"}'
done
```

This covers names, types and upstream URLs of Maven, npm, PyPI, Docker and raw
repositories. Repositories that exist already are left alone, so `maven-releases` and the
other default names keep their MegaRepo settings. Still to be done by hand:

- the members of group repositories: check them, Nexus does not include them in this list
- NuGet repositories, which are skipped
- logins for upstream servers, see [Upstream credentials](admin-guide.md#upstream-credentials)
- artifacts (section 3), users and roles (section 4)

To copy the definitions of one MegaRepo to another, see
[Exporting and importing repositories](admin-guide.md#exporting-and-importing-repositories).
Sections 2.1 to 2.3 do the same step by step.

MegaRepo fetches the list the way it fetches everything, see
[Which Addresses MegaRepo Connects To](admin-guide.md#which-addresses-megarepo-connects-to): if your
Nexus is in a private network, allow that under *System → HTTP → Networks* first, together with the
networks of the upstreams your proxies have. If Nexus runs on the same machine, use the address of
the machine in the network, not `localhost`. A certificate of your own authority has to be added
under *Security → SSL Certificates*.

### 2.1 Inventory Your Nexus Repositories

List all repositories in Nexus:

```bash
curl -u 'admin:<nexus-password>' https://nexus.example.com/service/rest/v1/repositories | jq '.[].name'
```

Note each repository's format, type (hosted/proxy/group), remote URL (for proxies), and group members.

### 2.2 Create Matching Repositories in MegaRepo

MegaRepo creates 17 default repositories on first run (see the Admin Guide, Section 3). If your Nexus setup uses standard names, many will already exist. For additional repositories:

```bash
# Authenticate
TOKEN=$(curl -s -X POST http://megarepo:8080/api/v1/security/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<megarepo-password>"}' | jq -r '.token')

# Create a hosted repository
curl -X POST http://megarepo:8080/api/v1/repositories \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "name": "my-maven-releases",
    "format": "maven2",
    "type": "HOSTED",
    "online": true,
    "blobStoreName": "default",
    "attributes": {}
  }'

# Create a proxy repository
curl -X POST http://megarepo:8080/api/v1/repositories \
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

# Create a group repository. The members are asked in this order: hosted ones first.
curl -X POST http://megarepo:8080/api/v1/repositories \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "name": "maven-all",
    "format": "maven2",
    "type": "GROUP",
    "online": true,
    "blobStoreName": "default",
    "attributes": {
      "group": { "memberNames": ["my-maven-releases", "maven-central"] }
    }
  }'
```

New Maven, npm, PyPI and NuGet repositories do not let an upload replace a stored artifact
([write policy](admin-guide.md#write-policy) `ALLOW_ONCE`, "Disable redeploy" in Nexus). The
repository list the Nexus import reads does not include the deployment policy, so imported
repositories get the same default. If a repository allowed redeployment in Nexus, set it to
"Allow redeploy" after the import, or create it with
`"attributes": {"storage": {"writePolicy": "ALLOW"}}`.

### 2.3 Proxy Repositories

Proxy repositories do not need artifact migration. Once created with the same remote URL, MegaRepo will cache artifacts on first request. Just recreate the proxy with the same remote URL and clients will transparently populate the cache.

---

## 3. Artifact Migration (Hosted Repositories)

Hosted repositories contain your proprietary artifacts. These must be explicitly migrated.

### 3.1 Export from Nexus

**Option A: Download via Nexus API (recommended for small repos)**

```bash
# List all components in a Nexus hosted repo
NEXUS=https://nexus.example.com
REPO=maven-releases

# Page through all components
CONTINUATION=""
while true; do
  RESPONSE=$(curl -s -u 'admin:<nexus-password>' \
    "$NEXUS/service/rest/v1/components?repository=$REPO&continuationToken=$CONTINUATION")

  echo "$RESPONSE" | jq -r '.items[].assets[].downloadUrl' >> urls.txt

  CONTINUATION=$(echo "$RESPONSE" | jq -r '.continuationToken // empty')
  [ -z "$CONTINUATION" ] && break
done

# Download all artifacts preserving directory structure
while read -r url; do
  path="${url#$NEXUS/repository/$REPO/}"
  mkdir -p "export/$REPO/$(dirname "$path")"
  curl -s -u 'admin:<nexus-password>' -o "export/$REPO/$path" "$url"
done < urls.txt
```

**Option B: Copy the blob store directly (fastest for large repos)**

If you have file system access to the Nexus data directory:

```bash
# Nexus stores blobs in: <nexus-data>/blobs/<blob-store>/content/
# The internal structure uses volume/chapter/hash paths, not artifact paths.
# This approach requires using the Nexus export task or REST API instead.
```

Note: Nexus blob store internals use content-addressable storage. Direct file copy is not practical. Use the API approach or Nexus's built-in export task.

### 3.2 Import into MegaRepo

**Maven artifacts** -- deploy using `mvn deploy:deploy-file` or direct PUT:

```bash
# Upload a single Maven artifact via PUT
curl -u deployer:password -X PUT \
  "http://megarepo:8080/repository/maven-releases/com/example/mylib/1.0/mylib-1.0.jar" \
  --upload-file mylib-1.0.jar

# Upload a POM
curl -u deployer:password -X PUT \
  "http://megarepo:8080/repository/maven-releases/com/example/mylib/1.0/mylib-1.0.pom" \
  --upload-file mylib-1.0.pom
```

**Bulk upload script for Maven:**

```bash
#!/bin/bash
MEGAREPO=http://megarepo:8080
REPO=maven-releases
USER=admin
PASS='<megarepo-password>'

find export/maven-releases -type f | while read -r file; do
  path="${file#export/maven-releases/}"
  echo "Uploading: $path"
  curl -s -u "$USER:$PASS" -X PUT \
    "$MEGAREPO/repository/$REPO/$path" \
    --upload-file "$file"
done
```

**npm artifacts:**

```bash
# Publish a tarball
npm publish my-package-1.0.0.tgz --registry http://megarepo:8080/repository/npm-hosted/
```

**PyPI artifacts:**

```bash
# Upload with twine
twine upload --repository-url http://megarepo:8080/repository/pypi-hosted/ dist/*
```

**Raw artifacts:**

```bash
curl -u 'admin:<megarepo-password>' -X PUT \
  "http://megarepo:8080/repository/raw-hosted/path/to/file.zip" \
  --upload-file file.zip
```

---

## 4. User & Role Migration

### 4.1 Export Nexus Users

```bash
curl -s -u 'admin:<nexus-password>' \
  https://nexus.example.com/service/rest/v1/security/users | jq '.[] | {userId, firstName, lastName, emailAddress, roles, status}'
```

### 4.2 Create Users in MegaRepo

```bash
TOKEN=$(curl -s -X POST http://megarepo:8080/api/v1/security/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<megarepo-password>"}' | jq -r '.token')

curl -X POST http://megarepo:8080/api/v1/security/users \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "userId": "jdoe",
    "firstName": "Jane",
    "lastName": "Doe",
    "emailAddress": "jdoe@example.com",
    "password": "tempPassword123",
    "status": "CHANGE_PASSWORD",
    "roles": ["nx-viewer"]
  }'
```

`nx-viewer` downloads from every repository. Give CI accounts `nx-publisher`, or a role from
your Nexus (4.3).

Set `status` to `CHANGE_PASSWORD` so users are forced to set a new password on first login.

### 4.3 Migrate Roles

Create the roles before the users that have them. MegaRepo comes with `nx-admin`,
`nx-anonymous`, `nx-viewer` (read everything), `nx-publisher` (read, publish and replace
everywhere) and `nx-repository-manager`. Copy your own roles with their privileges:

```bash
curl -s -u 'admin:<nexus-password>' \
  https://nexus.example.com/service/rest/v1/security/roles |
jq -c '.[] | select(.source == "default" and (.id | startswith("nx-") | not))
       | {id, name, description: (.description // ""), privileges, roles}' |
while read -r role; do
  curl -X POST http://megarepo:8080/api/v1/security/roles \
    -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$role"
done
```

A role that contains another one has to come after it; if one is refused, run the command
again.

The privileges `nx-repository-view-{format}-{repo}-{action}` and
`nx-repository-admin-{format}-{repo}-{action}` have the same names and the same meaning as in
Nexus, `*` included, so a role allows the same as before if the repositories have kept their
names. What is different:

- **Publishing.** `add` publishes and `edit` replaces. Nexus asks for `edit` whenever a client
  uses `PUT`, as Maven and npm do, even for something new. A role with both works in both; one
  with `add` only can publish new versions with every client in MegaRepo.
- **Repositories that do not exist** are answered like those without permission, `403` or `401`.
  Nexus answers `404`.
- **Other privileges** (`nx-search-read`, `nx-component-upload`, `nx-users-all` and the like)
  are kept but have no effect. Searching and uploading need the permission for the repository
  only, and the administration needs the role `nx-admin`.
- **Content selectors** are not supported. A privilege based on one allows nothing.

A new MegaRepo enforces all this from the start. See
[Roles and Permissions](admin-guide.md#roles-and-permissions) in the admin guide.

### 4.4 LDAP

If your Nexus uses LDAP, configure MegaRepo's LDAP integration via the API (`/api/v1/security/ldap`) or the admin UI. LDAP groups can be mapped to MegaRepo roles of the same name, see [Roles From LDAP Groups](admin-guide.md#roles-from-ldap-groups).

MegaRepo keeps local and LDAP accounts apart. An account that exists locally signs in with its local password only, even if the directory has an entry of the same name; LDAP is used for accounts that came from LDAP and for user names MegaRepo does not know yet. So do not create local accounts (section 4.2) for users who are meant to sign in through LDAP: MegaRepo creates those at their first login.

---

## 5. Client Reconfiguration

### 5.1 Maven (`settings.xml`)

Replace Nexus URLs with MegaRepo URLs. The `/repository/{name}/` path pattern is the same.

```xml
<settings>
  <mirrors>
    <mirror>
      <id>megarepo</id>
      <mirrorOf>*</mirrorOf>
      <!-- Was: https://nexus.example.com/repository/maven-public/ -->
      <url>http://megarepo.example.com:8080/repository/maven-public/</url>
    </mirror>
  </mirrors>

  <servers>
    <server>
      <id>megarepo-releases</id>
      <username>deployer</username>
      <password>s3curePassw0rd</password>
    </server>
    <server>
      <id>megarepo-snapshots</id>
      <username>deployer</username>
      <password>s3curePassw0rd</password>
    </server>
  </servers>

  <!-- Without this, Maven does not even ask for SNAPSHOT versions -->
  <profiles>
    <profile>
      <id>snapshots</id>
      <repositories>
        <repository>
          <id>central</id>
          <url>https://repo.maven.apache.org/maven2</url>
          <snapshots><enabled>true</enabled></snapshots>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>snapshots</activeProfile>
  </activeProfiles>
</settings>
```

In your `pom.xml` `<distributionManagement>`:

```xml
<distributionManagement>
  <repository>
    <id>megarepo-releases</id>
    <url>http://megarepo.example.com:8080/repository/maven-releases/</url>
  </repository>
  <snapshotRepository>
    <id>megarepo-snapshots</id>
    <url>http://megarepo.example.com:8080/repository/maven-snapshots/</url>
  </snapshotRepository>
</distributionManagement>
```

### 5.2 Gradle (`build.gradle.kts`)

```kotlin
repositories {
    maven {
        url = uri("http://megarepo.example.com:8080/repository/maven-public/")
        isAllowInsecureProtocol = true // not needed with https
        // credentials if anonymous read is disabled
        credentials {
            username = "deployer"
            password = "s3curePassw0rd"
        }
    }
}

publishing {
    repositories {
        maven {
            name = "megarepo"
            url = uri("http://megarepo.example.com:8080/repository/maven-releases/")
            isAllowInsecureProtocol = true // not needed with https
            credentials {
                username = "deployer"
                password = "s3curePassw0rd"
            }
        }
    }
}
```

### 5.3 npm (`.npmrc`)

```ini
# Was: //nexus.example.com/repository/npm-public/:_authToken=...
registry=http://megarepo.example.com:8080/repository/npm-public/
//megarepo.example.com:8080/repository/npm-hosted/:_authToken=<your-jwt-token>
```

### 5.4 pip / PyPI (`pip.conf`)

```ini
[global]
index-url = http://megarepo.example.com:8080/repository/pypi-public/simple/
trusted-host = megarepo.example.com
```

For publishing (`.pypirc`):

```ini
[distutils]
index-servers = megarepo

[megarepo]
repository = http://megarepo.example.com:8080/repository/pypi-hosted/
username = deployer
password = s3curePassw0rd
```

### 5.5 Docker

```bash
# Docker insists on HTTPS, so this is the address of the reverse proxy in front of MegaRepo:
docker login megarepo.example.com
docker tag myimage:latest megarepo.example.com/myimage:latest
docker push megarepo.example.com/myimage:latest
```

For the reverse proxy see [nginx-docker-proxy.md](nginx-docker-proxy.md), and for a test without HTTPS
[insecure registries](tls-setup.md#option-b-configure-insecure-registries-development-only).

Docker has one address per server, and MegaRepo passes it to one repository: `docker-hosted` by
default, where your own images are. An image of Docker Hub such as `library/alpine` is not found
there. To pull those through the same address, as with a Nexus connector for a group, set up the
group `docker-public` for it first, see
[One address for all images](admin-guide.md#one-address-for-all-images). Then:

```bash
docker pull megarepo.example.com/library/alpine:latest
```

---

## 6. Verification

After migration, verify each format works end-to-end.

### Maven

```bash
# Resolve dependencies through the new repo
mvn clean install -s settings-megarepo.xml

# Deploy an artifact
mvn deploy -s settings-megarepo.xml
```

### npm

```bash
npm install --registry http://megarepo.example.com:8080/repository/npm-public/ lodash
npm publish --registry http://megarepo.example.com:8080/repository/npm-hosted/
```

### PyPI

```bash
pip install --trusted-host megarepo.example.com \
  --index-url http://megarepo.example.com:8080/repository/pypi-public/simple/ requests
twine upload --repository megarepo dist/*
```

### Docker

```bash
docker push megarepo.example.com/myimage:latest
docker pull megarepo.example.com/myimage:latest

# If the address leads to docker-public (section 5.5)
docker pull megarepo.example.com/library/alpine:latest
```

### Checklist

- [ ] All hosted artifacts are accessible in MegaRepo
- [ ] Proxy repositories cache artifacts from remotes
- [ ] Group repositories aggregate members correctly
- [ ] CI/CD pipelines build and deploy successfully
- [ ] All developers have updated their local client configs
- [ ] Docker builds resolve base images through MegaRepo

---

## 7. Rollback Plan

Do not decommission Nexus until MegaRepo is fully verified.

### Recommended Approach

1. **Run both in parallel.** Keep Nexus running (read-only if possible) during the migration window.
2. **Use DNS or reverse proxy switching.** Point `repo.example.com` to MegaRepo. If issues arise, switch back to Nexus.
3. **Set a migration window.** Typically 1-2 weeks of parallel operation is sufficient.
4. **Monitor build logs.** Watch CI/CD for failed dependency resolutions or deploy errors.

### Quick Rollback

If MegaRepo has issues:

1. Revert client configs (settings.xml, .npmrc, pip.conf) to Nexus URLs.
2. Or switch DNS/reverse proxy back to Nexus.
3. No data loss: Nexus still has all original artifacts.

### Point of No Return

Nexus can be decommissioned when:

- All builds have run successfully against MegaRepo for at least one full release cycle.
- No client still points to the old Nexus URL (check Nexus access logs).
- Backup of the Nexus data directory is archived, in case you ever need to recover an old artifact.
