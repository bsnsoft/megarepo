#!/usr/bin/env python3
"""MegaRepo with its artifacts on servers that speak S3.

  s3.py [SERVER ...]      seaweedfs, garage, versitygw, rustfs; without a name, all of them
"""

import concurrent.futures
import hashlib
import json
import os
import sys
import time
import urllib.request

import s3servers
from common import seed, Lab, Report, health, run_task, sh, wait_for, xml
from s3servers import BUCKET, REGION

MB = 1024 * 1024


def create_store(client, server, name="s3", **changes):
    return client.send("POST", "/api/v1/blobstores/s3", {
        "name": name, "bucket": BUCKET, "region": REGION, "accessKeyId": s3servers.ROOT[0],
        "secretAccessKey": s3servers.ROOT[1], "endpoint": server.endpoint, "prefix": name} | changes)


def move_repositories(client, store="s3"):
    """The default repositories once more, with the same names, on S3. Two more that "publish" uses."""
    for repository in client.get("/api/v1/repositories"):
        if repository["type"] != "GROUP":
            client.must("DELETE", f"/api/v1/repositories/{repository['name']}")
            client.must("POST", "/api/v1/repositories", {
                "name": repository["name"], "format": repository["format"], "type": repository["type"],
                "online": True, "blobStoreName": store, "attributes": repository["attributes"]})
    for name, format_, type_, attributes in (
            ("team-files", "raw", "HOSTED", {}), ("team-releases", "maven2", "HOSTED", {}),
            ("partner", "maven2", "PROXY", {"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}),
            ("team-maven", "maven2", "GROUP", {"group": {"memberNames": ["team-releases", "maven-central"]}})):
        client.must("POST", "/api/v1/repositories", {
            "name": name, "format": format_, "type": type_, "online": True, "blobStoreName": store,
            "attributes": attributes})


def download(client, path, accept="*/*", headers=None):
    """Status, headers, size and SHA-256, without holding the content."""
    request = urllib.request.Request(client.url + path, headers={
        "Authorization": client.authorization, "Accept": accept} | (headers or {}))
    digest, size = hashlib.sha256(), 0
    try:
        with urllib.request.urlopen(request, timeout=300) as answer:
            while chunk := answer.read(MB):
                digest.update(chunk)
                size += len(chunk)
            return answer.status, answer.headers, size, digest.hexdigest()
    except urllib.error.HTTPError as error:
        return error.code, error.headers, 0, None


class Upload:
    """A large file that is never in the memory, always the same for the same name."""

    def __init__(self, name, size):
        self.size, self.block = size, hashlib.sha256(name.encode()).digest() * (MB // 32)
        self.digest, self.left = hashlib.sha256(), size

    def read(self, count=MB):
        chunk = self.block[:min(count, self.left, MB)]
        self.left -= len(chunk)
        self.digest.update(chunk)
        return chunk


def put(client, path, content, size):
    request = urllib.request.Request(client.url + path, data=content, method="PUT", headers={
        "Authorization": client.authorization, "Content-Type": "application/octet-stream", "Content-Length": str(size)})
    try:
        with urllib.request.urlopen(request, timeout=300) as answer:
            return answer.status, answer.read()
    except urllib.error.HTTPError as error:
        return error.code, error.read()


def formats(report, client, server):
    downloads = seed.publish(client)
    wrong = [d["path"] for d in downloads if (got := download(client, d["path"], d.get("accept", "*/*")))
             and (got[0] != 200 or got[3] != d["sha256"])]
    report.check(f"{len(downloads)} downloads in all formats are what was uploaded", not wrong, wrong or "")
    files = server.objects("s3/")
    report.check("the files are in the bucket, two objects each", files and all(k.endswith((".bytes", ".properties")) for k in files),
                 f"{len(files)} objects")
    return downloads


def ranges(report, client, downloads):
    blob = max((d for d in downloads if "/blobs/" in d["path"]), key=lambda d: d["size"])
    whole = client.must("GET", blob["path"])[1]
    for header, status, content in (
            ("bytes=10-19", 206, whole[10:20]), ("bytes=20-", 206, whole[20:]), ("bytes=-5", 206, whole[-5:]),
            (f"bytes={len(whole)}-", 416, b"")):
        request = urllib.request.Request(client.url + blob["path"], headers={
            "Authorization": client.authorization, "Range": header})
        try:
            with urllib.request.urlopen(request) as answer:
                got = answer.status, answer.read()
        except urllib.error.HTTPError as error:
            got = error.code, error.read()
        report.check(f"Range: {header}", got == (status, content), f"{got[0]}, {len(got[1])} bytes")


def large_file(report, client, server):
    size = 205 * MB + 12345
    before = server.objects("s3/")
    content, started = Upload("large", size), time.monotonic()
    status, body = put(client, "/repository/raw-hosted/large.bin", content, size)
    report.check("a file of 205 MB is uploaded", status == 201, f"{status}, {time.monotonic() - started:.1f} s {body[:200] if status != 201 else ''}")
    new = [k for k in server.objects("s3/") if k not in before and k.endswith(".bytes")]
    if report.check("it is one object", len(new) == 1, new):
        etag = server.client.must("HEAD", f"/{BUCKET}/{new[0]}")[0]["ETag"]
        report.check("which was sent in three parts", etag.strip('"').endswith("-3"), etag)
    started = time.monotonic()
    got = download(client, "/repository/raw-hosted/large.bin")
    report.check("and comes back the same", got[2] == size and got[3] == content.digest.hexdigest(), f"{time.monotonic() - started:.1f} s")
    started = time.monotonic()
    head = client.send("HEAD", "/repository/raw-hosted/large.bin")
    report.check("HEAD does not read it", head[0] == 200 and time.monotonic() - started < 2, f"{time.monotonic() - started:.2f} s")
    report.check("no parts are left", server.client.uploads(BUCKET) == [], server.client.uploads(BUCKET))


def deletion(report, client, server):
    before = set(server.objects("s3/"))
    for content in (b"first", b"second", b"third"):
        client.must("PUT", "/repository/raw-hosted/replaced.txt", content)
    client.must("PUT", "/repository/raw-hosted/deleted.txt", b"to be deleted")
    client.must("DELETE", "/repository/raw-hosted/deleted.txt")
    now = set(server.objects("s3/")) - before
    report.check("replaced and deleted content is still there at first", len(now) == 8, len(now))
    time.sleep(6)  # the grace period in this test
    result = run_task(client, "blobstore.compact")
    now = set(server.objects("s3/")) - before
    report.check("and gone after the grace period", len(now) == 2, f"{len(now)} objects; {result.get('lastRunResult')}, {result.get('message')}")
    report.check("what replaced it is readable", client.must("GET", "/repository/raw-hosted/replaced.txt")[1] == b"third")


def check_task(report, client, server):
    server.client.must("PUT", f"/{BUCKET}/s3/somebody-elses.txt", body=b"foreign")
    result = run_task(client, "blobstore.check")
    finding = next(f for f in client.get("/api/v1/admin/blob-store-checks") if f["blobStore"] == "s3")["report"]
    blobs = [k for k in server.objects("s3/") if k.endswith(".bytes")]
    report.check('"Check blob stores" counts what is in the bucket',
                 finding and finding["blobs"] == len(blobs) and finding["foreignFiles"] == 1 and finding["assetsWithoutContent"] == 0,
                 json.dumps(finding) + " " + str(result.get("message")))
    known = next(d for d in client.pages("/api/v1/assets?repository=team-files"))
    lost = lab_sql(client, f"SELECT split_part(blob_ref, '@', 2) FROM assets WHERE path LIKE '%every-byte.bin'")
    server.client.must("DELETE", f"/{BUCKET}/s3/{lost}.bytes")
    run_task(client, "blobstore.check")
    finding = next(f for f in client.get("/api/v1/admin/blob-store-checks") if f["blobStore"] == "s3")["report"]
    report.check("and artifacts whose content is gone", finding["assetsWithoutContent"] == 1, finding["assetsWithoutContent"])
    missing = client.get("/api/v1/admin/missing-blobs?repository=team-files")
    report.check("which it can name", "every-byte.bin" in json.dumps(missing), json.dumps(missing)[:300])
    status = client.send("GET", "/repository/team-files/docs/every-byte.bin")[0]
    report.check("a download of it is answered with 404", status == 404, status)
    return known


def many_at_once(report, client):
    path = "/repository/raw-hosted/large.bin"
    started = time.monotonic()

    def slowly(_):
        request = urllib.request.Request(client.url + path, headers={"Authorization": client.authorization})
        try:
            with urllib.request.urlopen(request, timeout=120) as answer:
                first = answer.read(1024)
                time.sleep(15)
                return answer.status if len(first) == 1024 else "nothing"
        except Exception as e:
            return getattr(e, "code", repr(e))

    with concurrent.futures.ThreadPoolExecutor(120) as pool:
        waiting = [pool.submit(slowly, n) for n in range(100)]
        time.sleep(5)
        quick = [timed(lambda: client.send("GET", "/repository/raw-hosted/hello.txt")[0]) for _ in range(5)]
        answers = [w.result() for w in waiting]
    report.check("100 slow downloads at once", answers.count(200) == 100,
                 f"{ {str(a): answers.count(a) for a in set(answers)} }, {time.monotonic() - started:.0f} s")
    report.check("do not keep others from working", sorted(t for _, t in quick)[2] < 2 and all(s == 200 for s, _ in quick),
                 ", ".join(f"{s} in {t:.1f} s" for s, t in quick))


def timed(action):
    started = time.monotonic()
    return action(), time.monotonic() - started


def outage(report, lab, client, server):
    for how, stop, start in (("stopped", "stop", "start"), ("not answering", "pause", "unpause")):
        lab_run("docker", stop, *(["-t", "2"] if stop == "stop" else []), lab.name("s3"))
        for what, call in (
                ("download", lambda: client.send("GET", "/repository/raw-hosted/hello.txt")[0]),
                ("upload", lambda: client.send("PUT", "/repository/raw-hosted/during.txt", b"x")[0])):
            try:
                status, seconds = timed(call)
            except Exception as e:
                status, seconds = repr(e), 60
            report.check(f"server {how}: a {what} is refused", status in (500, 502, 503), f"{status} in {seconds:.1f} s")
        status, seconds = timed(lambda: client.send("GET", "/api/v1/repositories")[0])
        report.check(f"server {how}: the rest works", status == 200, f"{status} in {seconds:.1f} s, health {health(client)}")
        lab_run("docker", start, lab.name("s3"))
        server.reconnect()
        wait_for("the server", lambda: server.client.send("GET", f"/{BUCKET}")[0] == 200, 60)
        seconds = timed(lambda: wait_for("MegaRepo", lambda: client.send("GET", "/repository/raw-hosted/hello.txt")[0] == 200, 60))[1]
        report.check("works again without a restart", True, f"after {seconds:.1f} s")
        report.check("the upload during the outage left no entry", client.send("GET", "/repository/raw-hosted/during.txt")[0] == 404)
        kept = [k for k in server.objects("s3/") if k.endswith(".bytes")]
        report.note(f"{len(kept)} files in the bucket")


def settings(report, client, server):
    """What an administrator can get wrong, and changing the key later on."""
    for what, change in (("a wrong secret", {"secretAccessKey": "wrong"}), ("an unknown key", {"accessKeyId": "GKunknown0000000000000000"}),
                         ("a bucket that does not exist", {"bucket": "somebody-elses"}), ("a server that is not there", {"endpoint": "http://s3:1"})):
        if "bucket" in change and server.kind == "seaweedfs":
            continue  # It creates what is missing.
        (status, _, body), seconds = timed(lambda: create_store(client, server, "broken", **change))
        report.check(f"{what} is noticed at once", status == 400 and b"cannot be used" in body, f"{status} in {seconds:.1f} s {json.loads(body).get('message')}")
    report.check("nothing of it was stored", "broken" not in [b["name"] for b in client.get("/api/v1/blobstores")])


def killed(report, lab, client, server, env):
    """MegaRepo dies while it uploads parts. What is left is removed by the next check that finds it old enough."""
    size = 300 * MB
    with concurrent.futures.ThreadPoolExecutor(1) as pool:
        upload = pool.submit(lambda: put(client, "/repository/raw-hosted/killed.bin", Upload("killed", size), size))
        wait_for("the first part", lambda: any(xml(server.client.must("GET", f"/{BUCKET}/{key}", {"uploadId": id_})[1]).iter("Part").__next__() is not None
                                               for key, id_ in server.client.uploads(BUCKET)), 120)
        lab_run("docker", "kill", lab.name("megarepo"))
        try:
            upload.result()
        except Exception:
            pass
    left = server.client.uploads(BUCKET)
    report.check("killed during an upload, MegaRepo leaves parts behind", len(left) == 1, left)
    client = lab.megarepo(env=env)
    report.check("and no entry", client.send("GET", "/repository/raw-hosted/killed.bin")[0] == 404)
    run_task(client, "blobstore.check")
    report.check("the check leaves alone what is younger than an hour", server.client.uploads(BUCKET) == left)
    return client


def two_hours_later(report, lab, client, server):
    """The remains of the killed upload and an orphan are old enough to be removed. versitygw keeps
    everything in files, whose time it tells the client; that can be changed."""
    server.client.must("PUT", f"/{BUCKET}/s3/0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11.bytes", body=b"nobody's")
    before = download(client, "/repository/raw-hosted/large.bin")
    lab.exec("s3", "sh", "-c", f"find /data/{BUCKET} -exec touch -d @{int(time.time()) - 7200} {{}} +")
    run_task(client, "blobstore.check")
    finding = next(f for f in client.get("/api/v1/admin/blob-store-checks") if f["blobStore"] == "s3")["report"]
    report.check("two hours later, the parts are gone", server.client.uploads(BUCKET) == [] and finding["remainsRemoved"] >= 1, finding["remainsRemoved"])
    report.check("and the orphan is noted for deletion", finding["orphanedBlobs"] == 1 and finding["orphanedBlobsRemoved"], finding["orphanedExamples"])
    time.sleep(6)
    run_task(client, "blobstore.compact")
    report.check("and then deleted", not [k for k in server.objects("s3/") if "0b0e7c5a" in k])
    report.check("and nothing else", before[0] == 200 and download(client, "/repository/raw-hosted/large.bin")[3] == before[3])


def own_certificate(report, lab, client):
    """A server with a certificate of the company."""
    server = s3servers.start(lab, "versitygw", tls=True)
    status, _, body = create_store(client, server, "tls")
    report.check("TLS: a certificate of an unknown authority is refused", status == 400 and b"certification path" in body, json.loads(body).get("message"))
    client.must("POST", "/api/v1/security/ssl/truststore", {"pem": (lab.directory / "ca.crt").read_text()})
    status, _, body = create_store(client, server, "tls")
    report.check("TLS: and accepted once the authority was added, without a restart", status == 201, f"{status} {body[:200]!r}")
    client.must("POST", "/api/v1/repositories", {"name": "tls", "format": "raw", "type": "HOSTED", "online": True,
                                                 "blobStoreName": "tls", "attributes": {}})
    content = Upload("tls", 120 * MB)
    report.check("TLS: a file in parts comes back the same", put(client, "/repository/tls/x", content, 120 * MB)[0] == 201
                 and download(client, "/repository/tls/x")[3] == content.digest.hexdigest())


def new_key(report, lab, client, server):
    """There is no other way yet to change the key of a blob store than in the database."""
    lab.sql("UPDATE blob_stores SET config = config || '{\"secretAccessKey\": \"wrong\"}' WHERE name = 's3'")
    wait_for("the new settings", lambda: client.send("GET", "/repository/raw-hosted/hello.txt")[0] != 200, 40)
    lab.sql(f"UPDATE blob_stores SET config = config || '{{\"secretAccessKey\": \"{s3servers.ROOT[1]}\"}}' WHERE name = 's3'")
    seconds = timed(lambda: wait_for("the right ones", lambda: client.send("GET", "/repository/raw-hosted/hello.txt")[0] == 200, 40))[1]
    report.check("another key in the database counts without a restart", True, f"after {seconds:.0f} s")


lab_run = None
lab_sql = None


def test(kind):
    global lab_run, lab_sql
    lab = Lab("s3")
    lab_run, lab_sql = sh, lambda client, statement: lab.sql(statement)
    report = Report(f"S3: {s3servers.IMAGES[kind]}")
    try:
        lab.postgres()
        server = s3servers.start(lab, kind)
        env = {"MEGAREPO_STORAGE_DELETION_GRACE_PERIOD": "5s", "MEGAREPO_STORAGE_REMOVE_ORPHANED_FILES": "true"}
        client = lab.megarepo(env=env)
        settings(report, client, server)
        status, _, body = create_store(client, server)
        report.check("a blob store is created", status == 201, f"{status} {body[:300]!r}")
        move_repositories(client)
        downloads = formats(report, client, server)
        ranges(report, client, downloads)
        large_file(report, client, server)
        many_at_once(report, client)
        deletion(report, client, server)
        check_task(report, client, server)
        outage(report, lab, client, server)
        new_key(report, lab, client, server)
        client = killed(report, lab, client, server, env)
        if kind == "versitygw":
            two_hours_later(report, lab, client, server)
            own_certificate(report, lab, client)
    except Exception as e:
        report.check(f"finished ({type(e).__name__}: {e})", False)
        print(lab.logs("megarepo")[-6000:])
    finally:
        if os.environ.get("KEEP"):
            print(lab.name("megarepo"))
        errors = [line for line in lab.logs("megarepo").splitlines() if " ERROR " in line]
        report.note(f"{len(errors)} errors in the log" + "".join("\n          " + e[:220] for e in errors[:12]))
        failures = report.end()
        lab.remove()
        lab.containers.clear()
    return failures


if __name__ == "__main__":
    sys.exit(1 if sum(test(kind) for kind in (sys.argv[1:] or s3servers.IMAGES)) else 0)
