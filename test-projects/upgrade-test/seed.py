#!/usr/bin/env python3
"""Use a running MegaRepo the way a team would, then record or check what is in it.

  seed.py fill  URL ADMIN_PASSWORD EXPECTED_JSON
      Changes the admin password, adds users, a role, repositories, a firewall policy
      and settings, publishes an artifact in every format, and writes down what the
      instance answers about all of it.

  seed.py check URL EXPECTED_JSON
      Asks again and reports everything that is missing or different. For any two
      versions; CI does the same in UpgradeFromReleaseTest, against the snapshot in
      app/megarepo-app/src/test/resources/upgrade.

Python 3 standard library only. "fill" needs internet access: one artifact is fetched
from Maven Central, through a proxy repository. All names and passwords are made up.
"""

import base64
import hashlib
import io
import json
import sys
import tarfile
import urllib.error
import urllib.request
import zipfile

ADMIN_PASSWORD = "upgrade-test-admin-changed"
USERS = {"deployer": "upgrade-test-deployer", "former-colleague": "upgrade-test-disabled"}

# What is recorded and compared. Values that change without an upgrade are left out.
ENDPOINTS = [
    "/api/v1/repositories",
    "/api/v1/blobstores",
    "/api/v1/security/users",
    "/api/v1/security/roles",
    "/api/v1/security/anonymous",
    "/api/v1/security/ldap",
    "/api/v1/system/http-proxy",
    "/api/v1/cleanup-policies",
    "/api/v1/routing-rules",
    "/api/v1/tasks",
    "/api/v1/admin/firewall/policies",
    "/api/v1/admin/firewall/enforcement",
    "/api/v1/admin/firewall/status",
]
SINCE_0_12 = [
    "/api/v1/security/repository-permissions",
    "/api/v1/system/network",
]
VOLATILE = {"availableSpaceInBytes", "capacityInBytes", "configuredTrustedProxies", "currentState", "ignoredProxies", "lastDownloaded",
            "lastRun", "lastRunResult", "message", "nextRun", "summary", "violations"}


class Client:
    def __init__(self, url, user, password):
        self.url = url.rstrip("/")
        self.authorization = "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()

    def send(self, method, path, body=None, content_type="application/json", accept="*/*"):
        """Status, headers and body; an HTTP error is an answer, not an exception."""
        if isinstance(body, (dict, list)):
            body = json.dumps(body).encode()
        request = urllib.request.Request(self.url + path, data=body, method=method)
        request.add_header("Authorization", self.authorization)
        request.add_header("Accept", accept)
        if body is not None:
            request.add_header("Content-Type", content_type)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status, response.headers, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.headers, error.read()

    def must(self, method, path, body=None, **options):
        status, headers, answer = self.send(method, path, body, **options)
        if not 200 <= status < 300:
            sys.exit(f"{method} {path} answered {status}: {answer[:500]!r}")
        return headers, answer

    def get(self, path):
        return json.loads(self.must("GET", path)[1])

    def pages(self, path):
        items, token = [], None
        while True:
            page = self.get(path + (f"&continuationToken={token}" if token else ""))
            items += page["items"]
            token = page.get("continuationToken")
            if not token:
                return items


# --- Artifacts: small, and the same bytes on every run -------------------------------


def zipped(files):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in files.items():
            archive.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), content)
    return buffer.getvalue()


def tarred(files):
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz", compresslevel=9) as archive:
        for name, content in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(content.encode())
            archive.addfile(info, io.BytesIO(content.encode()))
    return buffer.getvalue()


def pom(artifact, version):
    return (
        '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
        f"<groupId>com.example.upgrade</groupId><artifactId>{artifact}</artifactId>"
        f"<version>{version}</version></project>"
    ).encode()


def multipart(fields, file_field, filename, content):
    boundary = "upgrade-test-boundary"
    body = b""
    for name, value in fields.items():
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
    body += (
        f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; filename="{filename}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode()
    return body + content + f"\r\n--{boundary}--\r\n".encode(), f"multipart/form-data; boundary={boundary}"


# --- fill ----------------------------------------------------------------------------


def fill(url, initial_password):
    admin = Client(url, "admin", initial_password)
    admin.must("PUT", "/api/v1/security/users/me/change-password",
               {"currentPassword": initial_password, "password": ADMIN_PASSWORD})
    admin = Client(url, "admin", ADMIN_PASSWORD)

    add_users(admin)
    add_repositories(admin)
    downloads = publish(Client(url, "deployer", USERS["deployer"]))
    refused = add_firewall_rule(admin)
    change_settings(admin)
    if knows(admin, SINCE_0_12[-1]):
        refused += change_settings_since_0_12(admin)
    return record(admin, downloads, refused)


def knows(admin, path):
    """Whether this version has the endpoint. "fill" works with older ones as well."""
    return admin.send("GET", path)[0] == 200


def add_users(admin):
    admin.must("POST", "/api/v1/security/roles", {
        "id": "team-deployer", "name": "Team deployer", "description": "May publish",
        "privileges": [f"nx-repository-view-*-*-{action}" for action in ("browse", "read", "add", "edit")],
        "roles": ["nx-anonymous"]})
    for user, password in USERS.items():
        account = {"userId": user, "firstName": "Upgrade", "lastName": "Test", "emailAddress": f"{user}@example.com",
                   "password": password, "status": "ACTIVE", "roles": ["team-deployer"]}
        admin.must("POST", "/api/v1/security/users", account)
        if user == "former-colleague":
            admin.must("PUT", f"/api/v1/security/users/{user}", account | {"status": "DISABLED"})


def add_repositories(admin):
    """On top of the default ones: a blob store of our own, a proxy with a login, a group."""

    def create(name, format_, type_, attributes, store="team"):
        admin.must("POST", "/api/v1/repositories", {
            "name": name, "format": format_, "type": type_, "online": True,
            "blobStoreName": store, "attributes": attributes})

    central = "https://repo1.maven.org/maven2/"
    admin.must("POST", "/api/v1/blobstores/file", {"name": "team", "path": "data/blobs/team"})
    create("team-files", "raw", "HOSTED", {})
    create("team-releases", "maven2", "HOSTED", {"storage": {"writePolicy": "ALLOW_ONCE"}})
    create("partner", "maven2", "PROXY", {"proxy": {
        "remoteUrl": central, "username": "upgrade-test", "password": "upgrade-test-upstream"}})
    create("guarded", "maven2", "PROXY", {"proxy": {"remoteUrl": central}})
    create("team-maven", "maven2", "GROUP", {"group": {"memberNames": ["team-releases", "maven-central"]}})


def publish(client):
    """One artifact or more per format. Returns what can be downloaded where."""
    downloads = []

    def put(path, content, content_type="application/octet-stream", at=None):
        client.must("PUT", path, content, content_type=content_type)
        expect(at or path, content)

    def expect(path, content, accept=None):
        entry = {"path": path, "size": len(content), "sha256": hashlib.sha256(content).hexdigest()}
        downloads.append(entry | ({"accept": accept} if accept else {}))

    # Maven: a release, a snapshot, and one that has to come through a group
    for repository, version, file_version in [
        ("maven-releases", "1.0.0", "1.0.0"),
        ("maven-snapshots", "1.1.0-SNAPSHOT", "1.1.0-20260101.120000-1"),
        ("team-releases", "2.0.0", "2.0.0"),
    ]:
        base = f"/com/example/upgrade/library/{version}/library-{file_version}"
        jar = zipped({"META-INF/MANIFEST.MF": "Manifest-Version: 1.0\r\n\r\n", "version.txt": version})
        put(f"/repository/{repository}{base}.jar", jar)
        put(f"/repository/{repository}{base}.pom", pom("library", version), "application/xml")
        if repository == "team-releases":
            expect(f"/repository/team-maven{base}.jar", jar)

    # npm: with and without a scope
    for name, version in [("upgrade-library", "1.0.0"), ("upgrade-library", "1.1.0"), ("@upgrade/scoped", "1.0.0")]:
        file = f"{name.split('/')[-1]}-{version}.tgz"
        manifest = {"name": name, "version": version, "main": "index.js"}
        tarball = tarred({"package/package.json": json.dumps(manifest), "package/index.js": "module.exports = 1;\n"})
        package = "/repository/npm-hosted/" + name.replace("/", "%2f")
        client.must("PUT", package, {
            "_id": name, "name": name, "dist-tags": {"latest": version},
            "versions": {version: manifest | {"dist": {
                "shasum": hashlib.sha1(tarball).hexdigest(), "tarball": f"{client.url}{package}/-/{file}"}}},
            "_attachments": {file: {"content_type": "application/octet-stream", "length": len(tarball),
                                    "data": base64.b64encode(tarball).decode()}}})
        # The address MegaRepo hands out. It is in the lock files of the clients, so it has to stay valid.
        address = client.get(package)["versions"][version]["dist"]["tarball"]
        expect(address[address.index("/repository/"):], tarball)

    # PyPI, as twine sends it
    metadata = "Metadata-Version: 2.1\nName: upgrade-library\nVersion: 1.0.0\n"
    wheel = zipped({"upgrade_library/__init__.py": "", "upgrade_library-1.0.0.dist-info/METADATA": metadata})
    file = "upgrade_library-1.0.0-py3-none-any.whl"
    body, content_type = multipart(
        {":action": "file_upload", "name": "upgrade-library", "version": "1.0.0", "filetype": "bdist_wheel"},
        "content", file, wheel)
    client.must("POST", "/repository/pypi-hosted/", body, content_type=content_type)
    expect(f"/repository/pypi-hosted/packages/{file}", wheel)

    # NuGet, as "dotnet nuget push" sends it
    nuspec = ('<?xml version="1.0"?><package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">'
              "<metadata><id>Upgrade.Library</id><version>1.0.0</version><authors>upgrade-test</authors>"
              "<description>Upgrade test</description></metadata></package>")
    nupkg = zipped({"Upgrade.Library.nuspec": nuspec, "lib/netstandard2.0/_._": ""})
    body, content_type = multipart({}, "package", "package.nupkg", nupkg)
    client.must("PUT", "/repository/nuget-hosted/api/v2/package", body, content_type=content_type)
    expect("/repository/nuget-hosted/v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg", nupkg)

    # Raw, in the blob store of our own
    put("/repository/team-files/docs/every-byte.bin", bytes(range(256)))
    put("/repository/raw-hosted/hello.txt", "Grüße aus der alten Version\n".encode(), "text/plain")

    # Docker: two blobs, then the manifest that names them
    layer = tarred({"hello.txt": "layer\n"})
    config = json.dumps({"architecture": "amd64", "os": "linux", "rootfs": {"type": "layers", "diff_ids": []}}).encode()
    described = []
    for blob in (config, layer):
        digest = "sha256:" + hashlib.sha256(blob).hexdigest()
        headers, _ = client.must("POST", "/v2/team/app/blobs/uploads/", b"", content_type="application/octet-stream")
        location = headers["Location"]
        location = location[len(client.url):] if location.startswith(client.url) else location
        client.must("PUT", f"{location}{'&' if '?' in location else '?'}digest={digest}", blob,
                    content_type="application/octet-stream")
        expect(f"/v2/team/app/blobs/{digest}", blob)
        described.append({"size": len(blob), "digest": digest})
    manifest_type = "application/vnd.docker.distribution.manifest.v2+json"
    manifest = json.dumps({
        "schemaVersion": 2, "mediaType": manifest_type,
        "config": described[0] | {"mediaType": "application/vnd.docker.container.image.v1+json"},
        "layers": [described[1] | {"mediaType": "application/vnd.docker.image.rootfs.diff.tar.gzip"}]}).encode()
    client.must("PUT", "/v2/team/app/manifests/1.0", manifest, content_type=manifest_type)
    expect("/v2/team/app/manifests/1.0", manifest, accept=manifest_type)

    # Through the proxies, from Maven Central. In the public domain, which is why it is this one.
    for repository in ("maven-central", "partner"):
        path = f"/repository/{repository}/aopalliance/aopalliance/1.0/aopalliance-1.0.jar"
        expect(path, client.must("GET", path)[1])
    return downloads


def add_firewall_rule(admin):
    """Nothing gets through the repository "guarded". Returns a path that is refused."""
    policy = json.loads(admin.must("POST", "/api/v1/admin/firewall/policies", {
        "name": "Nothing unknown", "description": "Upgrade test", "makeDefault": False,
        "rules": [
            {"ruleType": "UNKNOWN_COMPONENT", "action": "BLOCK", "config": {}, "enabled": True},
            {"ruleType": "CVSS_THRESHOLD", "action": "WARN", "config": {"minScore": 7.5}, "enabled": False},
        ]})[1])
    guarded = next(r["repositoryId"] for r in admin.get("/api/v1/admin/firewall/status")["repositories"]
                   if r["repositoryName"] == "guarded")
    # What can break builds wants a phrase typed.
    admin.must("PUT", f"/api/v1/admin/firewall/repositories/{guarded}/policy",
               {"policyId": policy["id"], "failMode": "FAIL_CLOSED", "confirmation": "CHANGE POLICY guarded"})
    admin.must("PUT", f"/api/v1/admin/firewall/repositories/{guarded}",
               {"mode": "QUARANTINE", "confirmation": "QUARANTINE guarded"})
    admin.must("PUT", "/api/v1/admin/firewall/enforcement",
               {"enabled": True, "confirmation": "ENABLE ENFORCEMENT"})
    refused = "/repository/guarded/aopalliance/aopalliance/1.0/aopalliance-1.0.pom"
    status = admin.send("GET", refused)[0]
    if status != 403:
        sys.exit(f"The firewall rule is not in force: GET {refused} answered {status}")
    return [refused]


def change_settings(admin):
    admin.must("PUT", "/api/v1/security/anonymous",
               {"enabled": False, "userId": "anonymous", "realmName": "NexusAuthorizingRealm"})
    admin.must("PUT", "/api/v1/system/http-proxy", {
        "enabled": False, "host": "proxy.example.com", "port": 3129, "username": "upgrade-test",
        "password": "upgrade-test-proxy", "nonProxyHosts": "localhost,*.example.com"})
    admin.must("POST", "/api/v1/cleanup-policies", {
        "name": "old-snapshots", "format": "maven2", "notes": "Upgrade test", "criteria": {"lastDownloadedDays": 30}})
    admin.must("POST", "/api/v1/routing-rules", {
        "name": "no-internal", "description": "Upgrade test", "mode": "BLOCK", "matchers": ["^/com/example/.*"]})
    admin.must("POST", "/api/v1/security/ldap", {
        "name": "directory", "sortOrder": 0, "protocol": "ldaps", "hostname": "ldap.example.com", "port": 636,
        "searchBase": "dc=example,dc=com", "authScheme": "SIMPLE", "authUsername": "cn=upgrade-test",
        "authPassword": "upgrade-test-ldap", "connectionTimeout": 5, "retryDelay": 0, "maxRetries": 0,
        "userBaseDn": "ou=people", "userSubtree": True, "userObjectClass": "inetOrgPerson", "userIdAttribute": "uid",
        "userNameAttribute": "cn", "userEmailAttribute": "mail", "ldapGroupsAsRoles": False,
        "groupType": "STATIC", "groupSubtree": False, "enabled": False})


def change_settings_since_0_12(admin):
    """What could not be used before. Returns a path that the routing rule refuses."""
    admin.must("PUT", "/api/v1/system/network", {
        "allowedPrivateNetworks": ["10.20.0.0/16"], "approvedHttpProxies": [], "trustedProxies": ["10.20.30.40"]})
    admin.must("POST", "/api/v1/cleanup-policies", {
        "name": "unused-files", "format": "raw", "notes": "Upgrade test", "criteria": {"lastDownloaded": 365},
        "repositories": ["team-files"]})
    admin.must("PUT", "/api/v1/security/repository-permissions", {"enforced": True})
    partner = admin.get("/api/v1/repositories/partner")
    partner["attributes"]["proxy"] |= {"password": "upgrade-test-upstream", "routingRule": "no-internal"}
    admin.must("PUT", "/api/v1/repositories/partner", partner)
    refused = "/repository/partner/com/example/internal/1.0/internal-1.0.pom"
    status = admin.send("GET", refused)[0]
    if status != 403:
        sys.exit(f"The routing rule is not in force: GET {refused} answered {status}")
    return [refused]


# --- record and check ----------------------------------------------------------------


def record(admin, downloads, refused):
    return {
        "version": admin.get("/api/v1/status/check")["version"],
        "adminPassword": ADMIN_PASSWORD,
        "users": USERS,
        "downloads": downloads,
        "refused": refused,
        "answers": answers(admin),
    }


def answers(admin):
    paths = ENDPOINTS + [path for path in SINCE_0_12 if knows(admin, path)]
    result = {path: without_secrets(admin.get(path)) for path in paths}
    for repository in result["/api/v1/repositories"]:
        for kind in ("components", "assets"):
            if repository["type"] != "GROUP":
                path = f"/api/v1/{kind}?repository={repository['name']}"
                items = without_secrets(admin.pages(path))
                if items:
                    result[path] = items
    return result


def without_secrets(value):
    """A password must not be readable; that one is stored has to survive."""
    if isinstance(value, dict):
        cleaned = {k: without_secrets(v) for k, v in value.items() if k not in VOLATILE}
        if isinstance(cleaned.get("password"), str):
            cleaned["passwordSet"] = True
            del cleaned["password"]
        cleaned.pop("authPassword", None)
        return cleaned
    return [without_secrets(v) for v in value] if isinstance(value, list) else value


def missing(before, after, at=""):
    """Everything in "before" that "after" does not have. New fields and entries are fine."""
    if isinstance(before, dict):
        if not isinstance(after, dict):
            return [f"{at}: {before!r} became {after!r}"]
        return [m for k, v in before.items() for m in (
            missing(v, after[k], f"{at}.{k}") if k in after else [f"{at}.{k} is gone, was {v!r}"])]
    if isinstance(before, list) and before and isinstance(before[0], dict) and isinstance(after, list):
        key = next(k for k in ("id", "userId", "repositoryId", "name", "ruleType") if k in before[0])
        found = {entry.get(key): entry for entry in after}
        return [m for entry in before for m in (
            missing(entry, found[entry[key]], f"{at}[{entry[key]}]") if entry[key] in found
            else [f"{at}[{entry[key]}] is gone"])]
    if before == [] and isinstance(after, list):
        return []  # Whatever is in there now was not there before.
    return [] if before == after else [f"{at}: {before!r} became {after!r}"]


def check(url, expected):
    admin = Client(url, "admin", expected["adminPassword"])
    if admin.send("GET", "/api/v1/security/users/me")[0] != 200:
        return ["admin cannot log in any more"]
    problems = missing(expected["answers"], answers(admin))
    for download in expected["downloads"]:
        status, _, content = admin.send("GET", download["path"], accept=download.get("accept", "*/*"))
        if status != 200 or hashlib.sha256(content).hexdigest() != download["sha256"]:
            problems.append(f"GET {download['path']} answered {status} with {len(content)} bytes")
    for path in expected["refused"]:
        status = admin.send("GET", path)[0]
        if status != 403:
            problems.append(f"GET {path} is no longer refused, answered {status}")
    return problems


def main(arguments):
    if len(arguments) == 4 and arguments[0] == "fill":
        expected = fill(arguments[1], arguments[2])
        with open(arguments[3], "w", encoding="utf-8") as file:
            json.dump(expected, file, indent=1, ensure_ascii=False, sort_keys=True)
            file.write("\n")
        print(f"{len(expected['downloads'])} downloads recorded from {expected['version']}")
    elif len(arguments) == 3 and arguments[0] == "check":
        with open(arguments[2], encoding="utf-8") as file:
            expected = json.load(file)
        problems = check(arguments[1], expected)
        for problem in problems:
            print("LOST OR CHANGED  " + problem)
        print(f"{len(expected['downloads'])} downloads and {len(expected['answers'])} answers "
              f"compared with {expected['version']}: {len(problems)} problem(s)")
        sys.exit(1 if problems else 0)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
