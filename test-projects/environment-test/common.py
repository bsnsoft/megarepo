"""What the environment tests have in common: containers, a client for S3, reporting.

Python 3.11 standard library, Docker and openssl. Everything a test creates carries its prefix and is
removed at the end; set KEEP=1 to look at it afterwards.
"""

import atexit
import datetime
import hashlib
import hmac
import json
import os
import pathlib
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "upgrade-test"))
import seed  # noqa: E402  the client and the artifacts of the upgrade test

ADMIN_PASSWORD = "environment-test-admin"


def sh(*command, check=True, input=None, timeout=600):
    done = subprocess.run([str(c) for c in command], input=input, capture_output=True, timeout=timeout)
    if check and done.returncode != 0:
        raise RuntimeError(f"{' '.join(map(str, command))} failed:\n{done.stdout.decode()}{done.stderr.decode()}")
    return done.stdout.decode().strip()


def wait_for(what, condition, seconds=120):
    end = time.monotonic() + seconds
    error = None
    while time.monotonic() < end:
        try:
            result = condition()
            if result:
                return result
        except Exception as e:  # not there yet
            error = e
        time.sleep(0.5)
    raise TimeoutError(f"Gave up waiting for {what} ({error})")


class Lab:
    """A network with containers."""

    def __init__(self, topic):
        self.prefix = os.environ.get("PREFIX", "megarepo-test-") + topic
        self.image = os.environ.get("MEGAREPO_IMAGE", "bsnsoft/megarepo:latest")
        self.containers, self.volumes = [], []
        self.directory = pathlib.Path(tempfile.mkdtemp(prefix=f"{self.prefix}-", dir=os.environ.get("WORK")))
        self.directory.chmod(0o755)
        sh("docker", "network", "create", self.prefix)
        atexit.register(self.remove)

    def remove(self):
        if os.environ.get("KEEP"):
            print(f"Kept: containers {self.containers}, {self.directory}")
            return
        for name in self.containers:
            sh("docker", "rm", "-f", "-v", name, check=False)
        for name in self.volumes:
            sh("docker", "volume", "rm", name, check=False)
        sh("docker", "network", "rm", self.prefix, check=False)
        sh("rm", "-rf", self.directory, check=False)

    def name(self, role):
        return f"{self.prefix}-{role}"

    def start(self, role, image, *command, options=(), alias=()):
        """Starts a container that the others reach as "role"."""
        name = self.name(role)
        if name in self.containers:
            sh("docker", "rm", "-f", "-v", name, check=False)
        else:
            self.containers.append(name)
        aliases = [o for a in (role, *alias) for o in ("--network-alias", a)]
        sh("docker", "run", "-d", "--name", name, "--network", self.prefix, *aliases, *options, image, *command)
        return name

    def port(self, role, port):
        return int(sh("docker", "port", self.name(role), port).splitlines()[0].rsplit(":", 1)[1])

    def exec(self, role, *command, check=True, input=None):
        return sh("docker", "exec", *(["-i"] if input else []), self.name(role), *command, check=check, input=input)

    def logs(self, role):
        done = subprocess.run(["docker", "logs", self.name(role)], capture_output=True)
        return (done.stdout + done.stderr).decode(errors="replace")

    def postgres(self, role="db", image="postgres:16-alpine"):
        self.start(role, image, options=(
            "-e", "POSTGRES_DB=megarepo", "-e", "POSTGRES_USER=megarepo", "-e", "POSTGRES_PASSWORD=environment-test"))
        wait_for("PostgreSQL", lambda: self.exec(role, "pg_isready", "-h", "127.0.0.1", "-U", "megarepo"))

    def sql(self, statement, role="db"):
        return self.exec(role, "psql", "-U", "megarepo", "-d", "megarepo", "-AtX", "-c", statement)

    def megarepo(self, role="megarepo", env=None, options=(), wait=True):
        """Starts MegaRepo and returns a client that is logged in as admin."""
        settings = {
            "SPRING_DATASOURCE_URL": "jdbc:postgresql://db:5432/megarepo?stringtype=unspecified",
            "SPRING_DATASOURCE_USERNAME": "megarepo",
            "SPRING_DATASOURCE_PASSWORD": "environment-test",
            "MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD": ADMIN_PASSWORD,
        } | (env or {})
        variables = [o for key, value in settings.items() for o in ("-e", f"{key}={value}")]
        self.start(role, self.image, options=(
            "-p", "127.0.0.1::8080", "--memory", "1g", *variables, *options))
        return self.client(role, wait=wait)

    def client(self, role="megarepo", user="admin", password=ADMIN_PASSWORD, wait=True):
        client = seed.Client(f"http://127.0.0.1:{self.port(role, 8080)}", user, password)
        if wait:
            wait_for(f"{role} to start", lambda: health(client) == "UP", 180)
        return client

    def certificate(self, *names):
        """An authority of its own and a certificate for these names: (authority, certificate, key)."""
        d = self.directory
        if not (d / "ca.crt").exists():
            sh("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-keyout", d / "ca.key",
               "-out", d / "ca.crt", "-subj", "/CN=Environment Test CA", "-addext", "keyUsage=critical,keyCertSign,cRLSign",
               "-addext", "basicConstraints=critical,CA:TRUE", "-addext", "subjectKeyIdentifier=hash")
        # Python 3.13 and newer insist on everything the standard for certificates wants to be in them.
        (d / "names.cnf").write_text("subjectAltName=" + ",".join(f"DNS:{n}" for n in names)
                                     + "\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n")
        sh("openssl", "req", "-newkey", "rsa:2048", "-nodes", "-keyout", d / "server.key", "-out", d / "server.csr",
           "-subj", f"/CN={names[0]}")
        sh("openssl", "x509", "-req", "-in", d / "server.csr", "-CA", d / "ca.crt", "-CAkey", d / "ca.key",
           "-CAcreateserial", "-days", "30", "-out", d / "server.crt", "-extfile", d / "names.cnf")
        for file in d.glob("*.key"):
            file.chmod(0o644)
        return d / "ca.crt", d / "server.crt", d / "server.key"


def health(client):
    try:
        with urllib.request.urlopen(client.url + "/actuator/health", timeout=5) as answer:
            return json.loads(answer.read())["status"]
    except urllib.error.HTTPError as e:
        return json.loads(e.read())["status"]


def run_task(client, type_, seconds=120):
    """Runs a task of this type and returns what it says at the end."""
    task = next(t for t in client.get("/api/v1/tasks") if t["type"] == type_)
    client.must("POST", f"/api/v1/tasks/{task['id']}/run")

    def finished():
        now = next(t for t in client.get("/api/v1/tasks") if t["id"] == task["id"])
        return now if now["currentState"] not in ("RUNNING", "STOPPING") and now["lastRun"] != task["lastRun"] else None

    return wait_for(f"task {type_}", finished, seconds)


class Report:
    """Collects results, and says at the end whether all were as expected."""

    def __init__(self, title):
        self.title, self.failures, self.started = title, 0, time.monotonic()
        print(f"\n=== {title}")

    def check(self, what, ok, detail=""):
        self.failures += 0 if ok else 1
        print(f"  {'ok  ' if ok else 'FAIL'}  {what}{f'  [{detail}]' if detail != '' else ''}", flush=True)
        return ok

    def note(self, what):
        print(f"        {what}", flush=True)

    def end(self):
        print(f"=== {self.title}: {self.failures} failure(s), {time.monotonic() - self.started:.0f} s")
        return self.failures


class S3:
    """As much of an S3 client as it takes to look into a bucket, signed with AWS Signature 4."""

    def __init__(self, url, access_key, secret_key, region):
        self.url, self.access_key, self.secret_key, self.region = url.rstrip("/"), access_key, secret_key, region
        # The certificate of a test server is for its name in the network of the containers.
        self.context = ssl._create_unverified_context() if url.startswith("https") else None

    def send(self, method, path, query=None, body=b"", headers=None):
        now = datetime.datetime.now(datetime.timezone.utc)
        stamp, day = now.strftime("%Y%m%dT%H%M%SZ"), now.strftime("%Y%m%d")
        path = urllib.parse.quote(path)
        query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(str(v), safe='')}"
                         for k, v in sorted((query or {}).items()))
        digest = hashlib.sha256(body).hexdigest()
        signed = {"host": urllib.parse.urlsplit(self.url).netloc, "x-amz-content-sha256": digest, "x-amz-date": stamp}
        names = ";".join(sorted(signed))
        request = "\n".join([method, path, query, *(f"{k}:{signed[k]}" for k in sorted(signed)), "", names, digest])
        scope = f"{day}/{self.region}/s3/aws4_request"
        to_sign = "\n".join(["AWS4-HMAC-SHA256", stamp, scope, hashlib.sha256(request.encode()).hexdigest()])
        key = ("AWS4" + self.secret_key).encode()
        for part in (day, self.region, "s3", "aws4_request"):
            key = hmac.new(key, part.encode(), hashlib.sha256).digest()
        signature = hmac.new(key, to_sign.encode(), hashlib.sha256).hexdigest()
        call = urllib.request.Request(f"{self.url}{path}{'?' + query if query else ''}", data=body or None, method=method)
        for name, value in (signed | (headers or {})).items():
            if name != "host":
                call.add_header(name, value)
        call.add_header("Authorization", f"AWS4-HMAC-SHA256 Credential={self.access_key}/{scope}, "
                                         f"SignedHeaders={names}, Signature={signature}")
        try:
            with urllib.request.urlopen(call, timeout=60, context=self.context) as answer:
                return answer.status, answer.headers, answer.read()
        except urllib.error.HTTPError as error:
            return error.code, error.headers, error.read()

    def must(self, *arguments, **options):
        status, headers, body = self.send(*arguments, **options)
        if status >= 300:
            raise RuntimeError(f"S3 {arguments[:2]} answered {status}: {body[:300]!r}")
        return headers, body

    def objects(self, bucket, prefix=""):
        """Key and size of everything in a bucket."""
        found, token = {}, None
        while True:
            query = {"list-type": 2, "prefix": prefix} | ({"continuation-token": token} if token else {})
            page = xml(self.must("GET", f"/{bucket}", query)[1])
            found |= {c.findtext("Key"): int(c.findtext("Size")) for c in page.iter("Contents")}
            token = page.findtext("NextContinuationToken")
            if not token or page.findtext("IsTruncated") != "true":
                return found

    def uploads(self, bucket):
        """Key and id of the multipart uploads nobody has ended."""
        page = xml(self.must("GET", f"/{bucket}", {"uploads": ""})[1])
        return [(u.findtext("Key"), u.findtext("UploadId")) for u in page.iter("Upload")]


def xml(text):
    root = ET.fromstring(text)
    for element in root.iter():
        element.tag = element.tag.split("}")[-1]
    return root
