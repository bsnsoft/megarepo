#!/usr/bin/env python3
"""The Helm chart in a real cluster: k3s in a container, with a kubeconfig of its own.

  kubernetes.py [CASE ...]      see CASES at the end; without a name, all of them

Needs helm and kubectl. MEGAREPO_IMAGE is the image the chart of this working copy is tested with. The
old versions are pulled from Docker Hub; MEGAREPO_IMAGE_0_12_0 names another image for 0.12.0.
"""

import base64
import concurrent.futures
import hashlib
import json
import os
import pathlib
import re
import ssl
import subprocess
import sys
import time
import urllib.request

from common import seed, ADMIN_PASSWORD, HERE, Lab, Report, health, sh, wait_for

K3S = "rancher/k3s:v1.37.4-k3s1"
# What the charts before 0.3.0 ask for has been withdrawn. This is the same image under its new name.
BITNAMI = "docker.io/bitnami/postgresql:17.0.0-debian-12-r9"
BITNAMI_LEGACY = "docker.io/bitnamilegacy/postgresql:17.0.0-debian-12-r9"
CHART = HERE.parents[1] / "app" / "helm" / "megarepo"
ADMIN = f"env.MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD={ADMIN_PASSWORD}"


class Cluster:

    def __init__(self, lab):
        self.lab = lab
        lab.start("k3s", K3S, "server", "--tls-san", "127.0.0.1", "--disable", "metrics-server",
                  # On a disk that is rather full, the loaded images would be removed between two cases.
                  "--kubelet-arg=image-gc-high-threshold=100", "--kubelet-arg=eviction-hard=nodefs.available<1%",
                  options=("--privileged", "-p", "127.0.0.1::6443", "-p", "127.0.0.1::443"))
        config = wait_for("the kubeconfig", lambda: lab.exec("k3s", "cat", "/etc/rancher/k3s/k3s.yaml"))
        self.config = lab.directory / "kubeconfig"
        self.config.touch(0o600)
        self.config.write_text(config.replace(":6443", f":{lab.port('k3s', 6443)}"))
        self.environment = os.environ | {"KUBECONFIG": str(self.config)}
        wait_for("the node", lambda: " Ready " in self.kubectl("get", "nodes"))
        self.new = self.load(lab.image, "docker.io/bsnsoft/megarepo:under-test")

    def run(self, *command, check=True, input=None, timeout=900):
        done = subprocess.run([str(c) for c in command], env=self.environment, capture_output=True, text=True,
                              input=input, timeout=timeout)
        if check and done.returncode:
            raise RuntimeError(f"{' '.join(map(str, command))}\n{done.stdout}{done.stderr}")
        return (done.stdout + ("" if check else done.stderr)).strip()

    def kubectl(self, *arguments, **options):
        return self.run("kubectl", *arguments, **options)

    def load(self, image, name):
        """Puts an image of the local Docker into the cluster, under another name."""
        archive = subprocess.Popen(["docker", "save", image], stdout=subprocess.PIPE)
        ctr = ["docker", "exec", "-i", self.lab.name("k3s"), "ctr", "-n", "k8s.io", "images"]
        subprocess.run([*ctr, "import", "-"], stdin=archive.stdout, check=True, capture_output=True)
        full = image if "/" in image else "library/" + image
        subprocess.run([*ctr, "tag", "--force", full if full.count("/") > 1 else "docker.io/" + full, name],
                       check=True, capture_output=True)
        return name.rsplit(":", 1)[1]

    def old_chart(self, version):
        """The chart as it was released, with the images it asks for."""
        directory = self.lab.directory / version
        if not directory.exists():
            directory.mkdir()
            archive = subprocess.run(["git", "-C", str(HERE.parents[1]), "archive", f"{version}:app/helm/megarepo"],
                                     check=True, capture_output=True).stdout
            subprocess.run(["tar", "x", "-C", str(directory)], input=archive, check=True)
            image = os.environ.get("MEGAREPO_IMAGE_" + version.replace(".", "_"))
            if not image:
                image = f"bsnsoft/megarepo:{version}"
                sh("docker", "pull", "-q", image)
            self.load(image, f"docker.io/bsnsoft/megarepo:{version}")
            ctr = ("ctr", "-n", "k8s.io", "images")
            self.lab.exec("k3s", *ctr, "pull", BITNAMI_LEGACY)
            self.lab.exec("k3s", *ctr, "tag", "--force", BITNAMI_LEGACY, BITNAMI)
        return directory

    def ingress_port(self):
        return self.lab.port("k3s", 443)


class Release:
    """An installation in a namespace of its own."""

    def __init__(self, cluster, namespace, name="megarepo", restricted=False):
        self.cluster, self.namespace, self.name = cluster, namespace, name
        self.app = name if "megarepo" in name else name + "-megarepo"
        cluster.kubectl("create", "namespace", namespace)
        if restricted:
            cluster.kubectl("label", "namespace", namespace, "pod-security.kubernetes.io/enforce=restricted")
        self.forward = None

    def kubectl(self, *arguments, **options):
        return self.cluster.kubectl("-n", self.namespace, *arguments, **options)

    def helm(self, *arguments, **options):
        return self.cluster.run("helm", "-n", self.namespace, *arguments, **options)

    def deploy(self, command, chart, *settings, flags=(), check=True):
        self.close()
        return self.helm(command, self.name, chart, *(o for s in settings for o in ("--set", s)), *flags,
                         "--wait", "--timeout", "8m", check=check)

    def install(self, chart=CHART, *settings, **options):
        return self.deploy("install", chart, "persistence.size=2Gi", "postgresql.primary.persistence.size=1Gi", ADMIN,
                           *([f"image.tag={self.cluster.new}"] if chart == CHART else []), *settings, **options)

    def upgrade(self, chart=CHART, *settings, **options):
        return self.deploy("upgrade", chart, *([f"image.tag={self.cluster.new}"] if chart == CHART else []), *settings,
                           flags=("--reset-then-reuse-values",), **options)

    def close(self):
        if self.forward:
            self.forward.terminate()
            self.forward.wait()
            self.forward = None

    def url(self, pod=None):
        """Through a port-forward, which leads to one pod and ends with it."""
        self.close()
        self.forward = subprocess.Popen(
            ["kubectl", "-n", self.namespace, "port-forward", f"pod/{pod}" if pod else f"svc/{self.app}", ":8080", "--address", "127.0.0.1"],
            env=self.cluster.environment, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        line = self.forward.stdout.readline()
        return "http://127.0.0.1:" + re.search(r"127\.0\.0\.1:(\d+)", line).group(1)

    def client(self, password=ADMIN_PASSWORD):
        client = seed.Client(self.url(), "admin", password)
        wait_for("MegaRepo", lambda: health(client) == "UP")
        return client

    def fill(self):
        return seed.fill(self.url(), ADMIN_PASSWORD)

    def problems(self, expected):
        return seed.check(self.url(), expected)

    def secret(self, name=None, key="password"):
        value = self.kubectl("get", "secret", name or f"{self.name}-postgresql", "-o", f"jsonpath={{.data.{key}}}")
        return base64.b64decode(value).decode()

    def pods(self):
        """Name, restarts and readiness of the pods of MegaRepo."""
        items = json.loads(self.kubectl("get", "pods", "-l", "app.kubernetes.io/name=megarepo", "-o", "json"))["items"]
        return {p["metadata"]["name"]: p["status"]["containerStatuses"][0]
                for p in items if p["status"].get("containerStatuses")}

    def remove(self):
        self.close()
        self.helm("uninstall", self.name, "--wait", check=False)
        self.cluster.kubectl("delete", "namespace", self.namespace)


# --- Cases ---------------------------------------------------------------------------


def fresh(report, cluster):
    """A new installation, in a namespace with the strictest rules and with a name that has nothing to do with ours."""
    release = Release(cluster, "fresh", "artifacts", restricted=True)
    release.install()
    password = release.secret()
    report.check("the database has a password of its own", len(password) >= 10 and password != "megarepo")
    expected = release.fill()
    report.check("all formats can be used", release.problems(expected) == [])
    user = release.kubectl("exec", f"deploy/{release.app}", "--", "id")
    report.check("MegaRepo is not root", "uid=101" in user, user)
    written = release.kubectl("exec", f"deploy/{release.app}", "--", "touch", "/opt/megarepo/test", check=False)
    report.check("and cannot change the image", "Read-only file system" in written)

    release.upgrade()
    release.upgrade()
    report.check("two upgrades do not change the password", release.secret() == password)
    report.check("and lose nothing", release.problems(expected) == [])
    report.check("without a restart", all(p["restartCount"] == 0 for p in release.pods().values()), release.pods().keys())

    backup(report, release)
    under_load(report, release, expected)
    database_outage(report, release, expected)

    release.close()
    release.helm("uninstall", release.name, "--wait")
    left = release.kubectl("get", "pvc", "-o", "name")
    report.note(f"left after helm uninstall: {left.split()}")
    release.install()
    report.check("installed again on the same volumes, with a new password", release.secret() != password)
    report.check("nothing is lost by that", (p := release.problems(expected)) == [], p[:3])
    release.remove()


def backup(report, release):
    """The commands of docs/backup-restore.md."""
    dump = release.kubectl("exec", f"{release.name}-postgresql-0", "--", "sh", "-c",
                           'PGPASSWORD="$POSTGRES_PASSWORD" pg_dump -U megarepo --no-owner --no-acl megarepo')
    report.check("the database can be backed up", "PostgreSQL database dump complete" in dump, f"{len(dump)} characters")
    files = release.kubectl("exec", f"deploy/{release.app}", "--", "sh", "-c",
                            "tar -cf - --exclude '*.tmp' -C /opt/megarepo/data . | tar -tf - | grep -c properties")
    report.check("and the files", int(files) > 10, f"{files} blobs")


def under_load(report, release, expected):
    """The pod is deleted while clients upload and download."""
    admin = release.client(seed.ADMIN_PASSWORD)
    admin.must("POST", "/api/v1/blobstores/file", {"name": "under-load", "path": "blobs/under-load"})
    admin.must("POST", "/api/v1/repositories", {"name": "under-load", "format": "raw", "type": "HOSTED", "online": True,
                                                "blobStoreName": "under-load", "attributes": {}})
    # A port-forward ends with the pod. The node port does not.
    release.kubectl("patch", "service", release.app, "-p", '{"spec":{"type":"NodePort"}}')
    port = release.kubectl("get", "service", release.app, "-o", "jsonpath={.spec.ports[0].nodePort}")
    script = r"""
import base64, hashlib, sys, threading, time, urllib.error, urllib.request
url, login, seconds = sys.argv[1], sys.argv[2], float(sys.argv[3])
end, stored, failed, lock = time.time() + seconds, {}, [], threading.Lock()
def call(method, path, body=None):
    r = urllib.request.Request(url + path, data=body, method=method, headers={"Authorization": login, "Content-Type": "application/octet-stream"})
    with urllib.request.urlopen(r, timeout=30) as a: return a.read()
def work(n):
    i = 0
    while time.time() < end:
        i += 1
        path, body = f"/repository/under-load/{n}-{i}.bin", hashlib.sha256(f"{n}-{i}".encode()).digest() * 2000
        try:
            call("PUT", path, body)
            with lock: stored[path] = hashlib.sha256(body).hexdigest()
        except Exception as e:
            with lock: failed.append(repr(e)[:80])
            time.sleep(0.5)
threads = [threading.Thread(target=work, args=(n,)) for n in range(8)]
[t.start() for t in threads]; [t.join() for t in threads]
def read(path):
    for _ in range(120):
        try: return call("GET", path)
        except urllib.error.HTTPError as e:
            if e.code < 500: return b""
        except Exception: pass
        time.sleep(1)
lost = [p for p, d in stored.items() if hashlib.sha256(read(p)).hexdigest() != d]
print(len(stored), len(failed), len(lost), sorted(set(failed))[:4])
"""
    node = "http://127.0.0.1:" + port
    login = "Basic " + base64.b64encode(f"admin:{seed.ADMIN_PASSWORD}".encode()).decode()
    sh("docker", "pull", "-q", "python:3-alpine")  # Not with the load, which has 90 seconds, and its output is read.
    load = subprocess.Popen(["docker", "run", "--rm", "-i", "--network", f"container:{release.cluster.lab.name('k3s')}",
                             "python:3-alpine", "python", "-", node, login, "90"], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    load.stdin.write(script)
    load.stdin.close()
    time.sleep(15)
    before = set(release.pods())
    started = time.monotonic()
    release.kubectl("delete", "pod", *before)
    release.kubectl("rollout", "status", f"deploy/{release.app}", "--timeout=5m")
    away = time.monotonic() - started
    output = load.stdout.read()
    load.wait()
    numbers = output.split("[")[0].split()
    report.check("deleting the pod under load loses no upload that was confirmed",
                 len(numbers) == 3 and int(numbers[0]) > 20 and numbers[2] == "0",
                 f"stored, refused, lost: {output.strip()[-300:]}; {away:.0f} s until the next pod was ready")
    release.kubectl("patch", "service", release.app, "-p", '{"spec":{"type":"ClusterIP"}}')
    report.check("nor anything else", (p := release.problems(expected)) == [], p[:3])


def database_outage(report, release, expected):
    before = {name: p["restartCount"] for name, p in release.pods().items()}
    release.kubectl("scale", f"statefulset/{release.name}-postgresql", "--replicas=0")
    time.sleep(100)
    pods = release.pods()
    report.check("while the database is away, the pod is not ready", not any(p["ready"] for p in pods.values()))
    release.kubectl("scale", f"statefulset/{release.name}-postgresql", "--replicas=1")
    started = time.monotonic()
    wait_for("MegaRepo", lambda: all(p["ready"] for p in release.pods().values()), 180)
    report.check("it goes on without a restart when it is back",
                 {n: p["restartCount"] for n, p in release.pods().items()} == before, f"after {time.monotonic() - started:.0f} s")
    report.check("with everything", (p := release.problems(expected)) == [], p[:3])
    release.close()
    release.kubectl("delete", "pod", f"{release.name}-postgresql-0", "--grace-period=0", "--force")
    time.sleep(5)
    release.kubectl("rollout", "status", f"statefulset/{release.name}-postgresql", "--timeout=5m")
    release.client()
    report.check("and after the database was killed", (p := release.problems(expected)) == [], p[:3])


def upgrade(report, cluster, version):
    """From a released chart, with its default password, data and database of Bitnami."""
    old = cluster.old_chart(version)
    release = Release(cluster, "from-" + version.replace(".", "-"))
    release.install(old)
    report.check(f"{version} has the password everybody knows", release.secret() == "megarepo")
    expected = release.fill()
    release.upgrade()
    report.check("the upgrade needs nothing", (p := release.problems(expected)) == [], p[:3])
    report.check("and keeps the password", release.secret() == "megarepo")
    image = release.kubectl("get", "pod", f"{release.name}-postgresql-0", "-o", "jsonpath={.spec.containers[0].image}")
    report.check("PostgreSQL is the official image", "library/postgres:" in image, image)
    backup(report, release)
    release.upgrade()
    report.check("so does the next one", release.problems(expected) == [])
    release.close()
    if version == "0.11.0":  # The database has been migrated since, so the backup is needed for the way back.
        release.helm("rollback", release.name, "1")
        wait_for("the old version", lambda: "was last used by a newer version" in release.kubectl(
            "logs", f"deploy/{release.app}", "--tail=-1", check=False), 300)
        report.check("the way back is refused before anything changes", True)
    else:
        release.helm("rollback", release.name, "1", "--wait", "--timeout", "8m")
        report.check("the way back works", (p := release.problems(expected)) == [], p[:3])
    release.upgrade()
    report.check("and forward again", release.problems(expected) == [])
    release.remove()


def withdrawn(report, cluster):
    """The node has lost the image of the old database, which cannot be pulled any more."""
    release = Release(cluster, "withdrawn")
    release.install(cluster.old_chart("0.12.0"))
    expected = release.fill()
    release.close()
    for name in (BITNAMI, BITNAMI_LEGACY):
        cluster.lab.exec("k3s", "ctr", "-n", "k8s.io", "images", "rm", "--sync", name)
    database = f"{release.name}-postgresql-0"
    release.kubectl("delete", "pod", database)
    wait_for("the failure", lambda: "ImagePull" in release.kubectl("get", "pod", database), 180)
    release.helm("upgrade", release.name, CHART, "--reset-then-reuse-values", "--set", f"image.tag={cluster.new}")
    time.sleep(30)
    report.note(f"after the upgrade: {release.kubectl('get', 'pod', database, '--no-headers')}")
    release.kubectl("delete", "pod", database, check=False)
    release.kubectl("rollout", "status", f"statefulset/{release.name}-postgresql", "--timeout=5m")
    release.kubectl("rollout", "status", f"deploy/{release.app}", "--timeout=5m")
    report.check("the way out in the upgrade guide works", (p := release.problems(expected)) == [], p[:3])

    # As in the upgrade guide
    release.close()
    release.kubectl("patch", "secret", f"{release.name}-postgresql", "-p", '{"stringData": {"password": "another-one"}}')
    release.kubectl("rollout", "restart", f"statefulset/{release.name}-postgresql")
    release.kubectl("rollout", "status", f"statefulset/{release.name}-postgresql", "--timeout=5m")
    release.kubectl("rollout", "restart", f"deploy/{release.app}")
    release.kubectl("rollout", "status", f"deploy/{release.app}", "--timeout=5m")
    report.check("the default password can be changed", (p := release.problems(expected)) == [], p[:3])
    login = ("exec", database, "--", "env", "PGPASSWORD=megarepo", "psql", "-h", "127.0.0.1", "-U", "megarepo", "-c", "SELECT 1")
    report.check("and is refused then", "authentication failed" in release.kubectl(*login, check=False))
    release.upgrade()
    report.check("the next upgrade keeps the new one", release.secret() == "another-one" and release.problems(expected) == [])
    release.remove()


DATABASE = """
apiVersion: v1
kind: Service
metadata: {name: database}
spec: {ports: [{port: 5432}], selector: {app: database}}
---
apiVersion: apps/v1
kind: Deployment
metadata: {name: database}
spec:
  selector: {matchLabels: {app: database}}
  template:
    metadata: {labels: {app: database}}
    spec:
      containers:
        - name: database
          image: postgres:17-bookworm
          env: [{name: POSTGRES_DB, value: repo}, {name: POSTGRES_USER, value: repo}, {name: POSTGRES_PASSWORD, value: "p@ss'word"}]
          readinessProbe: {exec: {command: [pg_isready, -h, 127.0.0.1, -U, repo]}, periodSeconds: 2}
"""


def external(report, cluster):
    """A database that is not part of the installation, from the last release on."""
    old = cluster.old_chart("0.12.0")
    release = Release(cluster, "external")
    release.kubectl("apply", "-f", "-", input=DATABASE)
    release.kubectl("rollout", "status", "deploy/database", "--timeout=5m")
    settings = ("postgresql.enabled=false", "externalDatabase.host=database", "externalDatabase.database=repo",
                "externalDatabase.username=repo")
    release.install(old, *settings, "externalDatabase.password=p@ss'word")
    expected = release.fill()
    release.upgrade()
    report.check("the upgrade needs nothing", (p := release.problems(expected)) == [], p[:3])
    release.kubectl("create", "secret", "generic", "from-the-vault", "--from-literal=db=p@ss'word")
    release.upgrade(CHART, "externalDatabase.password=", "externalDatabase.existingSecret=from-the-vault",
                    "externalDatabase.existingSecretPasswordKey=db")
    report.check("the password can come from a Secret of one's own", release.problems(expected) == [])
    release.remove()


CLAIM = """
apiVersion: v1
kind: PersistentVolumeClaim
metadata: {name: shared}
spec: {accessModes: [ReadWriteOnce], resources: {requests: {storage: 2Gi}}}
"""


def replicas(report, cluster):
    """Two of them on one volume. The cluster has one node, so any volume can be shared here."""
    release = Release(cluster, "replicas")
    release.kubectl("apply", "-f", "-", input=CLAIM)
    release.install(CHART, "replicaCount=2", "persistence.existingClaim=shared", "service.sessionAffinity=ClientIP")
    report.check("both start on an empty database", [p["ready"] for p in release.pods().values()] == [True, True])
    expected = release.fill()
    pods = list(release.pods())
    time.sleep(35)  # A changed setting takes up to 30 seconds to the other one.
    for pod in pods:
        problems = seed.check(release.url(pod), expected)
        report.check(f"everything can be downloaded from {pod[-5:]}", problems == [], problems[:3])
    release.close()
    release.kubectl("delete", "pod", pods[0], "--grace-period=0", "--force")
    problems = seed.check(release.url(pods[1]), expected)
    report.check("one goes on while the other is killed", problems == [], problems[:3])
    release.upgrade(CHART, "tmp.sizeLimit=5Gi")
    report.check("an upgrade replaces both", len(release.pods()) == 2 and not set(pods) & set(release.pods()))
    report.check("and loses nothing", (p := release.problems(expected)) == [], p[:3])
    release.remove()


def ingress(report, cluster):
    release = Release(cluster, "ingress")
    authority, certificate, key = cluster.lab.certificate("megarepo.example.com")
    release.kubectl("create", "secret", "tls", "megarepo-tls", f"--cert={certificate}", f"--key={key}")
    release.install(CHART, "ingress.enabled=true", "ingress.className=traefik", "ingress.tls[0].secretName=megarepo-tls",
                    "ingress.tls[0].hosts[0]=megarepo.example.com")
    trust = ssl.create_default_context(cafile=str(authority))
    port = cluster.ingress_port()
    host = "megarepo.example.com"
    # The name leads to the published port of the cluster, for this process only.
    import socket
    lookup = socket.getaddrinfo
    socket.getaddrinfo = lambda name, *rest, **more: lookup("127.0.0.1" if name == host else name, *rest, **more)
    opener = urllib.request.build_opener(urllib.request.HTTPSHandler(context=trust))
    urllib.request.install_opener(opener)
    try:
        client = seed.Client(f"https://{host}:{port}", "admin", ADMIN_PASSWORD)
        wait_for("the ingress", lambda: client.send("GET", "/actuator/health")[0] == 200)
        for repository in ("team-files", "team-releases"):
            client.must("POST", "/api/v1/repositories", {
                "name": repository, "format": "raw" if "files" in repository else "maven2", "type": "HOSTED",
                "online": True, "blobStoreName": "default", "attributes": {}})
        client.must("POST", "/api/v1/repositories", {
            "name": "partner", "format": "maven2", "type": "PROXY", "online": True, "blobStoreName": "default",
            "attributes": {"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}})
        client.must("POST", "/api/v1/repositories", {
            "name": "team-maven", "format": "maven2", "type": "GROUP", "online": True, "blobStoreName": "default",
            "attributes": {"group": {"memberNames": ["team-releases"]}}})
        downloads = seed.publish(client)
        wrong = [d["path"] for d in downloads
                 if hashlib.sha256(client.send("GET", d["path"], accept=d.get("accept", "*/*"))[2]).hexdigest() != d["sha256"]]
        report.check("all formats work through the ingress with TLS", wrong == [], wrong)
        tarball = client.get("/repository/npm-hosted/upgrade-library")["versions"]["1.0.0"]["dist"]["tarball"]
        report.check("links lead back to the ingress", tarball.startswith(f"https://{host}"), tarball)
        large = b"x" * (60 << 20)
        report.check("60 MB pass the ingress", client.send("PUT", "/repository/team-files/large", large, content_type="application/octet-stream")[0] == 201)
        time.sleep(2)
        entry = client.get("/api/v1/audit?action=UPLOAD")["items"][0]
        pods = release.kubectl("get", "pods", "-A", "-o", "jsonpath={.items[*].status.podIP}").split()
        report.check("the audit log has the address of the client, not that of the ingress",
                     entry["ipAddress"] and entry["ipAddress"] not in pods, entry["ipAddress"])
    finally:
        socket.getaddrinfo = lookup
        urllib.request.install_opener(urllib.request.build_opener())
    release.remove()


def refused(report, cluster):
    """What could not work or would do harm is refused before anything changes."""
    release = Release(cluster, "refused")
    for what, message, *settings in (
            ("two replicas on a volume for one node", "ReadWriteMany", "replicaCount=2"),
            ("an image of Bitnami without its tag", "no tag 17-bookworm", "postgresql.image.repository=bitnamilegacy/postgresql"),
            ("replication without an image that knows it", "only work with an image of Bitnami", "postgresql.architecture=replication")):
        answer = release.install(CHART, *settings, check=False)
        report.check(what, message in answer and not release.pods(), answer[-160:])
    answer = cluster.run("helm", "template", "megarepo", CHART, check=False)
    report.check("a random password where Helm cannot look for the existing one", "postgresql.auth.password" in answer, answer[:120])
    answer = cluster.run("helm", "template", "megarepo", CHART, "--set", "postgresql.auth.password=x")
    report.check("but not a password of one's own", "kind: Deployment" in answer)
    release.remove()


CASES = {
    "refused": refused,
    "fresh": fresh,
    "from-0.11.0": lambda report, cluster: upgrade(report, cluster, "0.11.0"),
    "from-0.12.0": lambda report, cluster: upgrade(report, cluster, "0.12.0"),
    "withdrawn": withdrawn,
    "external": external,
    "replicas": replicas,
    "ingress": ingress,
}


def main(names):
    lab = Lab("k8s")
    failures = 0
    try:
        cluster = Cluster(lab)
        for name in names or CASES:
            report = Report(f"Kubernetes, {name} ({K3S})")
            try:
                CASES[name](report, cluster)
            except Exception as e:
                report.check(f"finished ({type(e).__name__}: {str(e)[-1500:]})", False)
                print(cluster.kubectl("get", "pods", "-A", check=False))
            failures += report.end()
    finally:
        lab.remove()
    return failures


if __name__ == "__main__":
    sys.exit(1 if main(sys.argv[1:]) else 0)
