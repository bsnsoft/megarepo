"""A team at work: builds, publications, people in the web UI. Runs until it is stopped.

    load.py run     BASE_URL WORK_DIRECTORY
    load.py verify  BASE_URL WORK_DIRECTORY

"run" writes to WORK_DIRECTORY

    ledger.jsonl    every publication and deletion that was acknowledged, and those of which
                    nobody knows because the answer never came
    load.jsonl      every ten seconds: requests, errors and response times by kind
    problems.jsonl  every answer that is wrong at any time, whatever is going on: other content
                    than announced, a file of somebody without permission, ...

"verify" downloads everything the ledger says is there and compares it.
"""

import base64
import collections
import hashlib
import http.client as http_client
import itertools
import json
import os
import random
import re
import sys
import threading
import time
import urllib.parse

import artifacts as a

LOCAL = {"ci": "soak-ci-password", "reader": "soak-reader-password", "stranger": "soak-stranger-password"}
DIRECTORY = {f"dev{n}": f"soak-dev{n}-password" for n in range(8)}
ADMIN = ("admin", "soak-admin-password")
KEEP_VERSIONS = 5  # as in the cleanup policies that soak.py creates

stop = threading.Event()


# --- HTTP --------------------------------------------------------------------------------------


class Failure(Exception):
    """No answer, or one that nobody expects here."""


class Http:
    """One connection that is kept open, like that of a build tool."""

    def __init__(self, url, authorization=None):
        parts = urllib.parse.urlsplit(url)
        self.host, self.port = parts.hostname, parts.port or 80
        self.authorization = authorization
        self.connection = None
        self.used = 0

    @staticmethod
    def basic(user, password):
        return "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()

    def send(self, kind, method, path, body=None, headers=None, expected=(200,)):
        """Status, headers and body. Raises a Failure for a broken connection and any other status."""
        headers = dict(headers or {})
        if self.authorization and "Authorization" not in headers:
            headers["Authorization"] = self.authorization
        if time.monotonic() - self.used > 10:
            self.close()  # The server hangs up after a while, and that could be just now.
        started = time.monotonic()
        try:
            if self.connection is None:
                self.connection = http_client.HTTPConnection(self.host, self.port, timeout=90)
            self.connection.request(method, path, body=body, headers=headers)
            response = self.connection.getresponse()
            data = response.read()
        except (OSError, http_client.HTTPException) as error:
            self.close()
            STATISTICS.add(kind, time.monotonic() - started, type(error).__name__)
            raise Failure(f"{method} {path}: {error!r}") from error
        self.used = time.monotonic()
        if response.will_close:
            self.close()
        status = response.status
        failed = status not in expected
        STATISTICS.add(kind, time.monotonic() - started, str(status) if failed else None,
                       f"{method} {path}: {data[:300]!r}" if failed else None)
        if failed:
            raise Failure(f"{method} {path} answered {status}")
        return status, response.headers, data

    def close(self):
        if self.connection is not None:
            self.connection.close()
            self.connection = None


# --- What is written down ----------------------------------------------------------------------


class Lines:
    """A file with one JSON object per line."""

    def __init__(self, path):
        self.file = open(path, "a", encoding="utf-8", buffering=1)
        self.lock = threading.Lock()

    def write(self, **values):
        with self.lock:
            self.file.write(json.dumps({"at": round(time.time(), 3)} | values) + "\n")


class Statistics:
    def __init__(self):
        self.lock = threading.Lock()
        self.out = None
        self.reset()

    def reset(self):
        self.times = collections.defaultdict(list)
        self.errors = collections.defaultdict(collections.Counter)
        self.examples = {}

    def add(self, kind, seconds, error=None, example=None):
        with self.lock:
            self.times[kind].append(seconds)
            if error:
                self.errors[kind][error] += 1
                if example:
                    self.examples[f"{kind} {error}"] = example

    def flush(self):
        with self.lock:
            times, errors, examples = self.times, self.errors, self.examples
            self.reset()
        kinds = {}
        for kind, values in times.items():
            values.sort()
            kinds[kind] = {"n": len(values), "p50": pick(values, 0.5), "p95": pick(values, 0.95),
                           "p99": pick(values, 0.99), "max": pick(values, 1)}
            if errors.get(kind):
                kinds[kind]["errors"] = dict(errors[kind])
        self.out.write(kinds=kinds, examples=examples)


def pick(values, share):
    return round(1000 * values[min(len(values) - 1, int(len(values) * share))], 1)


STATISTICS = Statistics()
PROBLEMS = None


class Ledger:
    """What has to be there. An entry is "stored", "deleted", or "unknown" if no answer came."""

    def __init__(self, path):
        self.entries = {}
        self.lock = threading.Lock()
        if os.path.exists(path):
            with open(path, encoding="utf-8") as file:
                for line in file:
                    entry = json.loads(line)
                    self.entries[entry["path"]] = entry
        self.out = Lines(path)

    def note(self, path, state, sha256=None, accept=None):
        entry = {"path": path, "state": state, "sha256": sha256, "accept": accept}
        with self.lock:
            before = self.entries.get(path)
            # Nobody knows which of the two is there after a replacement without an answer.
            if state == "unknown" and before:
                entry["or"] = [before["sha256"], *before.get("or", [])] if before["state"] != "deleted" else []
            self.entries[path] = entry
            self.out.write(**entry)

    def count(self, prefix):
        with self.lock:
            return sum(1 for e in self.entries.values() if e["state"] == "stored" and e["path"].startswith(prefix))

    def some(self, r, prefix):
        with self.lock:
            return self._some(r, prefix)

    def take(self, r, prefix):
        """Something to delete, which nobody else gets then."""
        with self.lock:
            entry = self._some(r, prefix)
            if entry:
                entry["state"] = "being deleted"
            return entry

    def _some(self, r, prefix):
        candidates = [e for e in itertools.islice(reversed(self.entries.values()), 4000)
                      if e["state"] == "stored" and e["path"].startswith(prefix)]
        return r.choice(candidates) if candidates else None


LEDGER = None


def problem(what, **details):
    PROBLEMS.write(what=what, **details)


def check_download(path, headers, data, expected=None):
    """Whatever happens around it, a 200 comes with the right content."""
    digest = hashlib.sha256(data).hexdigest()
    announced = headers.get("X-Checksum-Sha256")
    if announced and announced != digest or expected and expected != digest:
        problem("wrong content", path=path, size=len(data), sha256=digest, announced=announced, expected=expected)


# --- Builds ------------------------------------------------------------------------------------


def skewed(r, number):
    """Some dependencies are in every project, most are rare."""
    return min(number - 1, int(number * r.random() ** 3))


def maven_build(http, r):
    group = "/repository/maven-all/"
    for _ in range(r.randint(10, 40)):
        number, version = skewed(r, a.MAVEN_ARTIFACTS), skewed(r, a.VERSIONS)
        for path in a.maven_paths(number, version):
            _, headers, data = http.send("maven proxied", "GET", group + path)
            check_download(path, headers, data, a.sha256("maven/" + path))
        if r.random() < 0.2:
            http.send("maven sha1", "GET", group + path + ".sha1")
        if r.random() < 0.1:
            http.send("maven HEAD", "HEAD", group + path)
        own = LEDGER.some(r, "/repository/team-maven/")
        if own and r.random() < 0.5:
            status, headers, data = http.send("maven hosted", "GET", own["path"].replace("team-maven", "maven-all"),
                                              expected=(200, 404))
            if status == 200:
                check_download(own["path"], headers, data)
    number = skewed(r, a.MAVEN_ARTIFACTS)
    http.send("maven metadata", "GET", f"{group}org/upstream/g{number % 40}/library-{number}/maven-metadata.xml")
    http.send("maven missing", "GET", f"{group}com/nobody/has/this/{r.randint(1, 500)}/this.pom", expected=(404,))


def npm_build(http, r):
    group = "/repository/npm-all/"
    for _ in range(r.randint(5, 25)):
        name, version = f"up-{skewed(r, a.NPM_PACKAGES)}", f"1.{skewed(r, a.VERSIONS)}.0"
        _, _, data = http.send("npm document", "GET", group + name,
                               headers={"Accept": "application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8, */*"})
        address = json.loads(data)["versions"][version]["dist"]["tarball"]
        if "/repository/npm-all/" not in address:
            problem("link past MegaRepo", path=group + name, link=address)
        path = f"{name}/-/{name}-{version}.tgz"
        _, headers, data = http.send("npm proxied", "GET", group + path)
        check_download(path, headers, data, a.sha256("npm/" + path))
    own = LEDGER.some(r, "/repository/npm-hosted/")
    if own:
        status, headers, data = http.send("npm hosted", "GET", own["path"].replace("npm-hosted", "npm-all"),
                                          expected=(200, 404))
        if status == 200:
            check_download(own["path"], headers, data)


def pip_build(http, r):
    group = "/repository/pypi-all/"
    for _ in range(r.randint(3, 12)):
        number = skewed(r, a.PYPI_PACKAGES)
        _, _, page = http.send("pypi page", "GET", f"{group}simple/up-{number}/")
        link = r.choice(re.findall(rb'href="([^"#]+)', page)).decode()
        path = urllib.parse.urljoin(f"{group}simple/up-{number}/", link)
        _, headers, data = http.send("pypi proxied", "GET", path)
        check_download(path, headers, data, a.sha256("pypi/" + path.rsplit("/", 1)[1]))
    own = LEDGER.some(r, "/repository/pypi-hosted/")
    if own:
        name = own["path"].rsplit("/", 1)[1].split("-")[0].replace("_", "-")
        http.send("pypi hosted page", "GET", f"{group}simple/{name}/", expected=(200, 404))


def nuget_restore(http, r):
    group = "/repository/nuget-all/"
    http.send("nuget index", "GET", group + "index.json")
    for _ in range(r.randint(3, 12)):
        name, version = f"up.{skewed(r, a.NUGET_PACKAGES)}", f"1.{skewed(r, a.VERSIONS)}.0"
        http.send("nuget versions", "GET", f"{group}v3-flatcontainer/{name}/index.json")
        if r.random() < 0.3:
            http.send("nuget registration", "GET", f"{group}v3/registrations/{name}/index.json")
        path = f"{name}/{version}/{name}.{version}.nupkg"
        _, headers, data = http.send("nuget proxied", "GET", f"{group}v3-flatcontainer/{path}")
        check_download(path, headers, data, a.sha256("nuget/flat/" + path))


def docker_pull(http, r):
    """As the Docker client does it: a token first, then the tag with HEAD, then what it lacks."""
    _, _, answer = http.send("docker token", "GET", "/v2/token?service=megarepo&scope=repository:up/app:pull")
    bearer = {"Authorization": "Bearer " + json.loads(answer)["token"], "Accept": a.MANIFEST_TYPE}
    for _ in range(r.randint(1, 4)):
        image, tag = f"up/app-{skewed(r, a.DOCKER_IMAGES)}", str(r.randrange(a.VERSIONS))
        own = LEDGER.some(r, "/v2/team/") if r.random() < 0.4 else None
        if own:
            image, tag = own["path"][len("/v2/"):].split("/manifests/")
        base = f"/v2/{image}" if own else f"/repository/docker-all/v2/{image}"
        status, headers, _ = http.send("docker HEAD", "HEAD", f"{base}/manifests/{tag}", headers=bearer, expected=(200, 404))
        if status == 404:
            if not own:
                problem("image is gone", path=f"{base}/manifests/{tag}")
            continue
        digest = headers["Docker-Content-Digest"]
        status, _, manifest = http.send("docker manifest", "GET", f"{base}/manifests/{digest}", headers=bearer,
                                        expected=(200, 404))
        if status == 404:
            continue  # Deleted in between.
        if "sha256:" + hashlib.sha256(manifest).hexdigest() != digest:
            problem("wrong content", path=f"{base}/manifests/{digest}")
        document = json.loads(manifest)
        for part in [document["config"], *document["layers"]]:
            if r.random() < 0.5:
                continue  # The client has it already.
            status, _, blob = http.send("docker blob", "GET", f"{base}/blobs/{part['digest']}", headers=bearer,
                                        expected=(200, 404))
            if status == 200 and "sha256:" + hashlib.sha256(blob).hexdigest() != part["digest"]:
                problem("wrong content", path=f"{base}/blobs/{part['digest']}")
            if status == 404 and (not own or LEDGER.entries[own["path"]]["state"] == "stored"):
                problem("layer is missing", path=f"{base}/blobs/{part['digest']}")


# --- Publications ------------------------------------------------------------------------------


class Publisher:
    """Publishes under names that nobody else uses, so that it knows what has to be there."""

    def __init__(self, http, r, number):
        self.http, self.r, self.number = http, r, number
        self.count = itertools.count(int(time.time()))
        self.formats = [self.maven, self.snapshot, self.npm, self.pypi, self.nuget, self.docker, self.raw,
                        self.raw_again, self.web_upload]

    def __call__(self, http, r):
        r.choice(self.formats)(next(self.count))

    def payload(self, *name):
        return a.content("own/" + "/".join(map(str, (self.number, *name))))

    def upload(self, kind, method, path, body, content_type, stored, expected=(200, 201)):
        """@param stored: address and content of what can be downloaded afterwards"""
        state = "unknown"
        try:
            answer = self.http.send(kind, method, path, body, {"Content-Type": content_type}, expected)
            state = "stored"
            return answer
        finally:
            for address, content, accept in stored:
                LEDGER.note(address, state, hashlib.sha256(content).hexdigest(), accept)

    def maven(self, n):
        self.deploy("team-maven", f"release-{self.number}-{n % 40}", f"1.{n}.0", f"1.{n}.0")

    def snapshot(self, n):
        stamp = time.strftime("%Y%m%d.%H%M%S", time.gmtime())
        # A policy keeps the newest five of these, so the ledger does not have them.
        self.deploy("team-snapshots", f"snapshot-{self.number}-{n % 5}", f"1.{n}-SNAPSHOT", f"1.{n}-{stamp}-1", False)

    def deploy(self, repository, artifact, version, file_version, keep=True):
        base = f"/repository/{repository}/com/soak/{artifact}"
        for extension, content, type_ in (
            ("jar", self.payload("maven", artifact, version), "application/java-archive"),
            ("pom", a.pom("com.soak", artifact, version), "application/xml"),
        ):
            path = f"{base}/{version}/{artifact}-{file_version}.{extension}"
            self.upload("publish maven", "PUT", path, content, type_, [(path, content, None)] if keep else [])
        # What "mvn deploy" does with the list of versions: read, add, write.
        status, _, data = self.http.send("maven metadata", "GET", f"{base}/maven-metadata.xml", expected=(200, 404))
        versions = re.findall(r"<version>([^<]+)</version>", data.decode()) if status == 200 else []
        if version not in versions:
            versions.append(version)
        self.upload("publish maven", "PUT", f"{base}/maven-metadata.xml",
                    a.metadata_xml("com.soak", artifact, versions), "application/xml", [])

    def npm(self, n):
        name, version = f"soak-{self.number}-{n % 20}", f"1.{n}.0"
        body, tarball, path = a.npm_publication(
            "http://localhost/repository/npm-hosted", name, version, self.payload("npm", n))
        self.upload("publish npm", "PUT", f"/repository/npm-hosted/{name}", body, "application/json",
                    [(f"/repository/npm-hosted/{path}", tarball, None)])

    def pypi(self, n):
        name, version = f"soak-{self.number}-{n % 20}", f"1.{n}.0"
        data, file = a.wheel(name, version, self.payload("pypi", n))
        body, type_ = a.multipart(
            {":action": "file_upload", "name": name, "version": version, "filetype": "bdist_wheel"}, "content", file, data)
        self.upload("publish pypi", "POST", "/repository/pypi-hosted/", body, type_,
                    [(f"/repository/pypi-hosted/packages/{file}", data, None)])

    def nuget(self, n):
        name, version = f"Soak.P{self.number}.N{n % 20}", f"1.{n}.0"
        data = a.nupkg(name, version, self.payload("nuget", n))
        body, type_ = a.multipart({}, "package", "package.nupkg", data)
        lower = name.lower()
        self.upload("publish nuget", "PUT", "/repository/nuget-hosted/api/v2/package", body, type_,
                    [(f"/repository/nuget-hosted/v3-flatcontainer/{lower}/{version}/{lower}.{version}.nupkg", data, None)])

    def docker(self, n):
        image, tag = f"team/app-{self.number}-{n % 5}", str(n)
        names = [("config", n), ("base", self.number), ("layer", n % 5, n % 3), ("layer", n)]
        parts = []
        for name in names:
            blob = self.payload("docker", *name)
            digest = "sha256:" + hashlib.sha256(blob).hexdigest()
            parts.append((digest, len(blob)))
            status, _, _ = self.http.send("docker HEAD", "HEAD", f"/v2/{image}/blobs/{digest}", expected=(200, 404))
            if status == 200:
                continue
            _, headers, _ = self.upload(
                "publish docker", "POST", f"/v2/{image}/blobs/uploads/", b"", "application/octet-stream", [], (202,))
            location = urllib.parse.urlsplit(headers["Location"])
            address = location.path + ("?" + location.query if location.query else "")
            half = len(blob) // 2
            _, headers, _ = self.upload("publish docker", "PATCH", address, blob[:half], "application/octet-stream", [], (202,))
            location = urllib.parse.urlsplit(headers["Location"])
            query = f"{location.query}&" if location.query else ""
            self.upload("publish docker", "PUT", f"{location.path}?{query}digest={digest}", blob[half:],
                        "application/octet-stream", [], (201,))
        manifest = a.docker_manifest(parts[0], parts[1:])
        path = f"/v2/{image}/manifests/{tag}"
        self.upload("publish docker", "PUT", path, manifest, a.MANIFEST_TYPE, [(path, manifest, a.MANIFEST_TYPE)], (201,))

    def raw(self, n):
        path = f"/repository/team-files/soak/{self.number}/{n % 100}/{n}.bin"
        content = self.payload("raw", n)
        self.upload("publish raw", "PUT", path, content, "application/octet-stream", [(path, content, None)])

    def raw_again(self, n):
        """The same few files get new content again and again."""
        path = f"/repository/team-files/latest/{self.number}/{n % 10}.bin"
        content = self.payload("raw-again", n) if n % 10 else a.content.__wrapped__(f"large/{self.number}/{n}", 5_000_000)
        self.upload("publish raw", "PUT", path, content, "application/octet-stream", [(path, content, None)])

    def web_upload(self, n):
        artifact, version = f"web-{self.number}-{n % 10}", f"2.{n}.0"
        content = self.payload("web", n)
        body, type_ = a.multipart(
            {"repository": "team-maven", "groupId": "com.soak", "artifactId": artifact, "version": version,
             "packaging": "jar", "generatePom": "true"}, "file", f"{artifact}.jar", content)
        path = f"/repository/team-maven/com/soak/{artifact}/{version}/{artifact}-{version}.jar"
        self.upload("publish web", "POST", "/api/v1/components/upload", body, type_, [(path, content, None)])


# As many files are kept. The others are deleted, in one of the ways there are.
KEPT = {"/repository/team-maven/": 400, "/repository/npm-hosted/": 150, "/repository/pypi-hosted/": 150,
        "/repository/nuget-hosted/": 150, "/repository/team-files/soak/": 200, "/v2/team/": 60}


def tidy_up(http, r):
    prefix = r.choice(list(KEPT))
    if LEDGER.count(prefix) < KEPT[prefix] * (0.2 if r.random() < 0.2 else 1):
        return
    entry = LEDGER.take(r, prefix)
    if not entry:
        return
    path = entry["path"]
    if prefix.startswith("/repository/npm"):
        address = path + "/-rev/1"
    elif prefix == "/v2/team/":
        # By its digest, which deletes the image and not only its tag.
        address = path.rsplit("/", 1)[0] + "/sha256:" + entry["sha256"]
    elif prefix == "/repository/nuget-hosted/":
        name, version = path.split("/")[-3:-1]
        address = f"/repository/nuget-hosted/api/v2/package/{name}/{version}"
    else:
        address = path
    try:
        status, _, _ = http.send("delete", "DELETE", address, expected=(200, 202, 204, 404))
    except Failure:
        LEDGER.note(path, "unknown", entry["sha256"], entry["accept"])
        raise
    if status == 404:
        problem("stored and not found", path=path)
    LEDGER.note(path, "deleted")


def cancelled_job(http, r):
    """Somebody presses "cancel": the connection ends in the middle of a download or an upload."""
    kind, headers = "cancelled", {"Authorization": http.authorization}
    connection = http_client.HTTPConnection(http.host, http.port, timeout=30)
    try:
        if r.random() < 0.5:
            number = skewed(r, a.MAVEN_ARTIFACTS)
            connection.request("GET", "/repository/maven-all/" + a.maven_paths(number, 0)[1], headers=headers)
            connection.getresponse().read(1000)
        else:
            content = a.content("cancelled", 3_000_000)
            path = f"/repository/team-files/cancelled/{r.randrange(1000)}.bin"
            connection.putrequest("PUT", path)
            connection.putheader("Content-Length", str(len(content)))
            connection.putheader("Authorization", http.authorization)
            connection.endheaders(content[: r.randrange(len(content))])
        STATISTICS.add(kind, 0)
    except (OSError, http_client.HTTPException) as error:
        raise Failure(repr(error)) from error
    finally:
        connection.close()


# --- People ------------------------------------------------------------------------------------


class WebUi:
    """Somebody with the web UI open. The session is renewed until it has to be a new login."""

    PAGES = [
        ["/api/v1/repositories", "/api/v1/status/check", "/api/v1/metrics", "/api/v1/activity/recent",
         "/api/v1/admin/upstreams", "/api/v1/tasks", "/api/v1/blobstores"],
        ["/api/v1/repositories", "/api/v1/components?repository=team-maven"],
        ["/api/v1/components?repository=maven-all"],
        ["/api/v1/components?repository=docker-hosted"],
        ["/api/v1/audit?action=UPLOAD"],
        ["/api/v1/audit?user=ci&path=soak"],
        ["/api/v1/cleanup-policies", "/api/v1/tasks", "/api/v1/admin/blob-store-checks"],
        ["/api/v1/security/users", "/api/v1/security/roles"],
        ["/api/v1/search?q=soak", "/api/v1/search?q=library-12", "/api/v1/search?q=com.soak:release"],
        ["/api/v1/metrics/throughput?window=60"],
        ["/actuator/prometheus"],
    ]

    def __init__(self, user, password):
        self.user, self.password = user, password
        self.token, self.renewed = None, 0

    def __call__(self, http, r):
        if self.token and time.monotonic() - self.renewed > 180:
            status, _, data = http.send("renew token", "POST", "/api/v1/security/auth/refresh", b"",
                                        expected=(200, 401))
            self.use(http, json.loads(data)["token"] if status == 200 else None)
        if not self.token:
            http.authorization = None
            _, _, data = http.send("log in", "POST", "/api/v1/security/auth/login",
                                   json.dumps({"username": self.user, "password": self.password}),
                                   {"Content-Type": "application/json"})
            self.use(http, json.loads(data)["token"])
        for address in r.choice(self.PAGES):
            status, _, data = http.send(
                "search" if "search" in address else "web UI", "GET", address, expected=(200, 401))
            if status == 401:
                self.token = None
                return
            if "/components?" in address and r.random() < 0.5:
                items = json.loads(data)["items"]
                if items:
                    status, _, _ = http.send(
                        "web UI", "GET", "/api/v1/components/" + r.choice(items)["id"], expected=(200, 401, 404))
                    if status == 401:
                        self.token = None
                        return
        time.sleep(r.uniform(1, 4))

    def use(self, http, token):
        self.token, self.renewed = token, time.monotonic()
        http.authorization = token and "Bearer " + token


def no_permission(http, r):
    """An account without rights, and somebody who guesses passwords."""
    own = LEDGER.some(r, "/repository/team-maven/")
    if own:
        status, _, data = http.send("refused", "GET", own["path"], expected=(403, 200))
        if status == 200:
            problem("no permission, and served", path=own["path"], size=len(data))
    if r.random() < 0.1:
        guess = {"Authorization": Http.basic("dev0", "guess")}
        http.send("refused", "GET", "/repository/maven-all/x", headers=guess, expected=(401, 429))
    time.sleep(r.uniform(1, 3))


def watcher(url, reads):
    """The live view. With reads=False it is a laptop that was closed: open, and nobody reads."""
    while not stop.is_set():
        parts = urllib.parse.urlsplit(url)
        connection = http_client.HTTPConnection(parts.hostname, parts.port, timeout=300)
        try:
            connection.request("GET", "/api/v1/activity/stream", headers={"Authorization": Http.basic(*ADMIN)})
            response = connection.getresponse()
            while not stop.is_set():
                if reads:
                    if not response.read1(4096):
                        break
                else:
                    stop.wait(600)
                    break
        except (OSError, http_client.HTTPException):
            pass
        connection.close()
        stop.wait(3)


# --- run ---------------------------------------------------------------------------------------


def worker(url, authorization, action, seed, pause):
    http, r = Http(url, authorization), random.Random(seed)
    while not stop.is_set():
        try:
            action(http, r)
        except Failure:
            stop.wait(r.uniform(1, 3))  # A build tool tries again as well, or somebody starts it again.
        except Exception as error:  # noqa: BLE001 - the load has to go on, and somebody has to hear of it
            problem("load generator", action=getattr(action, "__name__", type(action).__name__), error=repr(error))
            stop.wait(3)
        stop.wait(r.expovariate(1 / pause))


def run(url, directory):
    global LEDGER, PROBLEMS
    LEDGER = Ledger(os.path.join(directory, "ledger.jsonl"))
    PROBLEMS = Lines(os.path.join(directory, "problems.jsonl"))
    STATISTICS.out = Lines(os.path.join(directory, "load.jsonl"))
    developers = [Http.basic(*account) for account in DIRECTORY.items()]
    ci = Http.basic("ci", LOCAL["ci"])
    builds = [maven_build] * 5 + [npm_build] * 3 + [pip_build] * 2 + [nuget_restore] * 2 + [docker_pull] * 2
    jobs = [(developers[n % len(developers)] if n % 2 else ci, build, 4) for n, build in enumerate(builds)]
    jobs += [(ci, Publisher(None, None, n), 2) for n in range(4)]
    jobs += [(Http.basic(*ADMIN), tidy_up, 0.3)] * 2 + [(ci, cancelled_job, 5)]
    jobs += [(None, WebUi(*ADMIN), 1), (None, WebUi(*list(DIRECTORY.items())[1]), 1), (None, WebUi("ci", LOCAL["ci"]), 1)]
    jobs += [(Http.basic("stranger", LOCAL["stranger"]), no_permission, 1)]
    threads = []
    for seed, (authorization, action, pause) in enumerate(jobs):
        if isinstance(action, Publisher):
            http, r = Http(url, authorization), random.Random(seed)
            action.http, action.r = http, r
        if isinstance(action, WebUi) and action.user != "admin":
            action.PAGES = [page for page in WebUi.PAGES if not any(
                part in address for address in page
                for part in ("/admin/", "/audit", "/security/", "/tasks", "/cleanup", "/actuator", "/blobstores"))]
        threads.append(threading.Thread(target=worker, args=(url, authorization, action, seed, pause), daemon=True))
    threads += [threading.Thread(target=watcher, args=(url, reads), daemon=True) for reads in (True, True, False)]
    for thread in threads:
        thread.start()
    # A file and not a signal: "docker exec" does not pass any on.
    while not os.path.exists(os.path.join(directory, "stop")):
        time.sleep(10)
        STATISTICS.flush()
    stop.set()
    for thread in threads:
        thread.join(timeout=5)
    STATISTICS.flush()


# --- verify ------------------------------------------------------------------------------------


def verify(url, directory):
    entries = list(Ledger(os.path.join(directory, "ledger.jsonl")).entries.values())
    admin = Http(url, Http.basic(*ADMIN))
    counts, lost = collections.Counter(), []
    STATISTICS.reset()
    for entry in entries:
        status, _, data = admin.send(
            "verify", "GET", entry["path"], headers={"Accept": entry["accept"] or "*/*"}, expected=(200, 404))
        digest = hashlib.sha256(data).hexdigest() if status == 200 else None
        allowed = {
            "stored": [entry["sha256"]],
            "deleted": [None],
            "unknown": [entry["sha256"], None, *entry.get("or", [])],
        }[entry["state"]]
        counts[entry["state"]] += 1
        if entry["state"] == "unknown":
            counts["unknown, and " + ("there" if status == 200 else "not there")] += 1
        if digest not in allowed:
            lost.append(entry | {"answered": status, "is": digest})
    for entry in entries:
        # An image consists of more than its manifest.
        if entry["path"].startswith("/v2/") and entry["state"] == "stored" and "/manifests/" in entry["path"]:
            _, _, manifest = admin.send("verify", "GET", entry["path"], headers={"Accept": a.MANIFEST_TYPE}, expected=(200, 404))
            image = entry["path"].split("/manifests/")[0]
            for part in [json.loads(manifest)["config"], *json.loads(manifest)["layers"]] if manifest.startswith(b"{\"schema") else []:
                status, _, _ = admin.send("verify", "HEAD", f"{image}/blobs/{part['digest']}", expected=(200, 404))
                counts["layers"] += 1
                if status != 200:
                    lost.append({"path": f"{image}/blobs/{part['digest']}", "of": entry["path"], "answered": status})
    lost += check_lists(admin, counts)
    status, _, data = admin.send("verify", "GET", "/api/v1/assets?repository=team-files")
    for item in json.loads(data)["items"] if status == 200 else []:
        if item["path"].startswith("cancelled/"):
            lost.append({"path": item["path"], "is": "there, although its upload was never complete"})
    print(json.dumps({"checked": counts, "lost": lost[:50], "lostCount": len(lost)}))


def check_lists(admin, counts):
    """Every version that a list offers can be downloaded, and the policies keep what they promise."""
    wrong = []
    for repository in ("team-maven", "team-snapshots"):
        token, versions = None, collections.defaultdict(set)
        while True:
            address = f"/api/v1/components?repository={repository}" + (f"&continuationToken={token}" if token else "")
            page = json.loads(admin.send("verify", "GET", address)[2])
            for item in page["items"]:
                versions[item["name"]].add(item["version"])
            token = page.get("continuationToken")
            if not token:
                break
        for artifact, there in versions.items():
            path = f"/repository/{repository}/com/soak/{artifact}/maven-metadata.xml"
            status, _, data = admin.send("verify", "GET", path, expected=(200, 404))
            listed = set(re.findall(r"<version>([^<]+)</version>", data.decode())) if status == 200 else set()
            counts["lists of versions"] += 1
            if listed - there:
                wrong.append({"path": path, "answered": status, "lists versions that are gone": sorted(listed - there)[:5]})
            if repository == "team-snapshots" and len(there) >= KEEP_VERSIONS and len(there & listed) < KEEP_VERSIONS - 1:
                wrong.append({"path": path, "answered": status, "does not list": sorted(there - listed)[:5]})
    return wrong


if __name__ == "__main__":
    {"run": run, "verify": verify}[sys.argv[1]](sys.argv[2], sys.argv[3])
