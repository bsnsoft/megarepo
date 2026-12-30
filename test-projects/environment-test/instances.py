#!/usr/bin/env python3
"""Two instances of MegaRepo with one database and the same storage.

  instances.py [files] [s3]
"""

import concurrent.futures
import hashlib
import json
import sys
import time

import s3
import s3servers
from common import seed, Lab, Report, sh, wait_for

ROLES = ["nx-publisher"]


def together(*actions):
    """Runs them at the same moment, and returns what they return."""
    with concurrent.futures.ThreadPoolExecutor(len(actions)) as pool:
        return [f.result() for f in [pool.submit(a) for a in actions]]


def user(admin, name, **changes):
    return {"userId": name, "firstName": "Jane", "lastName": "Doe", "emailAddress": f"{name}@example.com",
            "password": "instances-test", "status": "ACTIVE", "roles": ROLES} | changes


def first_start(report, lab, env, options):
    """On an empty database, at the same moment."""
    together(*(lambda role=role: lab.megarepo(role, env, options, wait=False) for role in ("a", "b")))
    a, b = lab.client("a"), lab.client("b")
    repositories = [r["name"] for r in a.get("/api/v1/repositories")]
    members = {r["name"]: len(r["attributes"].get("group", {}).get("memberNames", [])) for r in b.get("/api/v1/repositories")}
    report.check("both start on an empty database at once", len(repositories) == 17, f"{len(repositories)} repositories")
    report.check("with complete groups", members["maven-public"] == 3 and members["docker-public"] == 2)
    report.check("and nothing failed", not (e := errors(lab)), e)
    return a, b


def errors(lab):
    return [line[:250] for role in ("a", "b") for line in lab.logs(role).splitlines() if " ERROR " in line]


def permissions(report, a, b):
    a.must("POST", "/api/v1/security/users", user(a, "jane"))
    status, _, body = b.send("POST", "/api/v1/security/auth/login", {"userId": "jane", "username": "jane", "password": "instances-test"})
    report.check("an account made on one can log in on the other at once", status == 200, status)
    jane = seed.Client(b.url, "jane", "instances-test")
    token = seed.Client(b.url, "x", "x")
    token.authorization = "Bearer " + json.loads(body)["token"]
    put = lambda client: client.send("PUT", "/repository/raw-hosted/by-jane.txt", b"x", content_type="text/plain")[0]
    report.check("and publish there", put(jane) == 201 and put(token) == 201)

    def takes_effect(what, change, expected):
        a.must("PUT", "/api/v1/security/users/jane", user(a, "jane", **change))
        started = time.monotonic()
        for name, client in (("password", jane), ("token", token)):
            wait_for(what, lambda: put(client) == expected, 40)
            seconds = time.monotonic() - started
            report.check(f"{what} on one counts for the {name} on the other within 30 s", seconds <= 31, f"{seconds:.0f} s")

    takes_effect("a role taken away", {"roles": ["nx-viewer"]}, 403)
    takes_effect("and given again", {"roles": ROLES}, 201)
    takes_effect("an account locked", {"status": "LOCKED"}, 401)


def blocked_paths(report, a, b):
    """Changed with the other settings of the repository, on the other instance."""
    path = "/api/v1/repositories/maven-central"
    settings = a.get(path)["attributes"]
    for pattern, expected in (("com/evil/.*", True), ("com/other/.*", False)):
        settings["proxy"] = settings["proxy"] | {"blacklist": [pattern]}
        a.must("PUT", path, {"online": True, "attributes": settings})
        blocked = b.must("POST", path + "/blacklist/check", {"path": "com/evil/x.jar"})[1]
        report.check(f"blocked paths changed on one count on the other: {pattern}", json.loads(blocked)["blocked"] is expected, blocked)


def new_storage(report, lab, a, b, server):
    """A blob store that has been created on the other instance."""
    if server:
        status, _, body = s3.create_store(a, server, "shared")
    else:
        status, _, body = a.send("POST", "/api/v1/blobstores/file", {"name": "shared", "path": "data/blobs/shared"})
    assert status == 201, body
    for name, format_, policy in (("shared-files", "raw", "ALLOW"), ("shared-once", "raw", "ALLOW_ONCE"), ("shared-images", "docker", "ALLOW")):
        a.must("POST", "/api/v1/repositories", {"name": name, "format": format_, "type": "HOSTED", "online": True,
                                                "blobStoreName": "shared", "attributes": {"storage": {"writePolicy": policy}}})
    status, _, body = b.send("PUT", "/repository/shared-files/first.txt", b"first", content_type="text/plain")
    report.check("a blob store created on one can be used on the other at once", status == 201, f"{status} {body[:120]!r}")
    if status == 201:
        report.check("and read from the first", a.send("GET", "/repository/shared-files/first.txt")[2] == b"first")


def uploads(report, a, b):
    winners, wrong = [], []
    for n in range(20):
        path, contents = f"/repository/shared-once/release/{n}.bin", [bytes([n, i]) * 50_000 for i in range(4)]
        answers = together(*(lambda c=c, i=i: (a, b)[i % 2].send("PUT", path, c, content_type="application/zip")[0]
                             for i, c in enumerate(contents)))
        winners.append(answers.count(201))
        if a.send("GET", path)[2] != (contents[answers.index(201)] if 201 in answers else None):
            wrong.append((n, answers))
    report.check("of four uploads of one version at once, one gets through", winners == [1] * 20 and not wrong, wrong or winners[:5])

    ends = []
    for n in range(20):
        path, contents = f"/repository/shared-files/replaced/{n}.bin", [bytes([n, i]) * 50_000 for i in range(4)]
        answers = together(*(lambda c=c, i=i: (a, b)[i % 2].send("PUT", path, c, content_type="application/zip")[0]
                             for i, c in enumerate(contents)))
        ends.append(answers == [201] * 4 and a.send("GET", path)[2] in contents and a.send("GET", path)[2] == b.send("GET", path)[2])
    report.check("replacing one file from both sides leaves one whole file", all(ends))


def deleting(report, lab, a, b):
    """Uploads on one side, deletion and the task that removes files on the other."""
    stop = time.monotonic() + 25
    kept, problems = {}, []

    def upload(client, side):
        n = 0
        while time.monotonic() < stop:
            n += 1
            path, content = f"/repository/shared-files/busy/{side}-{n % 7}", hashlib.sha256(f"{side}{n}".encode()).digest() * 3000
            if client.send("PUT", path, content, content_type="application/zip")[0] == 201:
                kept[path] = content
            if n % 5 == 0:
                if client.send("DELETE", path)[0] in (200, 204):
                    kept.pop(path, None)
        return n

    def compact(client):
        runs = 0
        task = next(t for t in client.get("/api/v1/tasks") if t["type"] == "blobstore.compact")["id"]
        while time.monotonic() < stop:
            runs += client.send("POST", f"/api/v1/tasks/{task}/run")[0] < 300
            time.sleep(0.5)
        return runs

    numbers = together(lambda: upload(a, "a"), lambda: upload(b, "b"), lambda: compact(a), lambda: compact(b))
    time.sleep(2)
    for path, content in kept.items():
        for client in (a, b):
            if client.send("GET", path)[2] != content:
                problems.append(path)
    report.check("uploading, deleting and compacting on both sides loses nothing", not problems,
                 f"uploads {numbers[0]} + {numbers[1]}, compactions {numbers[2]} + {numbers[3]} {problems[:3]}")
    missing = a.get("/api/v1/admin/missing-blobs?repository=shared-files")["items"]
    report.check("every entry has its file", missing == [], missing[:2])


def tasks(report, lab, a, b):
    task = next(t for t in a.get("/api/v1/tasks") if t["type"] == "blobstore.check")["id"]
    answers = [sorted(together(lambda: a.send("POST", f"/api/v1/tasks/{task}/run")[0], lambda: b.send("POST", f"/api/v1/tasks/{task}/run")[0]))
               for _ in range(5) if wait_for("the task", lambda: a.get(f"/api/v1/tasks/{task}")["currentState"] == "WAITING")]
    report.check('"Run" on both at once starts it once', all(x[0] < 300 and x[1] == 409 for x in answers), answers)
    wait_for("the task", lambda: a.get(f"/api/v1/tasks/{task}")["currentState"] == "WAITING")
    lab.sql("CREATE TABLE runs (at timestamptz); CREATE FUNCTION note_run() RETURNS trigger LANGUAGE plpgsql AS "
            "'BEGIN INSERT INTO runs VALUES (now()); RETURN NULL; END'; CREATE TRIGGER runs AFTER UPDATE ON scheduled_tasks FOR EACH ROW "
            "WHEN (OLD.current_state = 'WAITING' AND NEW.current_state = 'RUNNING') EXECUTE FUNCTION note_run()")
    current = a.get(f"/api/v1/tasks/{task}")
    a.must("PUT", f"/api/v1/tasks/{task}", {"name": current["name"], "cronExpression": "0 0 5 ? * SUN", "enabled": True})
    lab.sql(f"UPDATE scheduled_tasks SET next_run = now() WHERE id = '{task}'")
    time.sleep(135)  # both look once a minute
    runs = lab.sql("SELECT count(*) FROM runs")
    lab.sql("DROP TRIGGER runs ON scheduled_tasks; DROP TABLE runs")
    report.check("a task that is due runs once", runs == "1", f"{runs} runs")


def docker(report, a, b):
    """An upload in several requests, which a client sends one after the other."""
    layer = b"layer" * 1000
    digest = "sha256:" + hashlib.sha256(layer).hexdigest()
    a.must("PUT", "/api/v1/repositories/docker-hosted", {"online": True, "attributes": a.get("/api/v1/repositories/docker-hosted")["attributes"]})
    location = a.must("POST", "/v2/team/app/blobs/uploads/", b"", content_type="application/octet-stream")[0]["Location"]
    path = location[location.index("/v2/"):]
    status = b.send("PUT", f"{path}{'&' if '?' in path else '?'}digest={digest}", layer, content_type="application/octet-stream")[0]
    report.note(f"a layer begun on one instance and completed on the other: {status}")
    return status


def test(kind):
    lab = Lab("two")
    report = Report("Two instances, " + ("files on a shared volume" if kind == "files" else f"S3 ({s3servers.IMAGES['versitygw']})"))
    try:
        lab.postgres()
        env = {"MEGAREPO_STORAGE_DELETION_GRACE_PERIOD": "3s", "MEGAREPO_TASKS_LEASE_DURATION": "10s"}
        options = ()
        server = None
        if kind == "files":
            volume = lab.name("data")
            sh("docker", "volume", "create", volume)
            lab.volumes.append(volume)
            options = ("-v", f"{volume}:/opt/megarepo/data")
            # Docker copies the directory of the image into an empty volume, and fails if two containers make it do so.
            sh("docker", "run", "--rm", *options, "--entrypoint", "true", lab.image)
        else:
            server = s3servers.start(lab, "versitygw")
        a, b = first_start(report, lab, env, options)
        if kind == "s3":  # raw-hosted is on a disk that only one of them sees
            s3.create_store(a, server, "s3")
            s3.move_repositories(a)
        new_storage(report, lab, a, b, server)
        uploads(report, a, b)
        deleting(report, lab, a, b)
        permissions(report, a, b)
        blocked_paths(report, a, b)
        docker(report, a, b)
        tasks(report, lab, a, b)
        report.check("nothing unexpected in the logs", not (e := errors(lab)), "\n          ".join(e[:8]))
    except Exception as e:
        report.check(f"finished ({type(e).__name__}: {e})", False)
        print(lab.logs("b")[-3000:])
    failures = report.end()
    lab.remove()
    lab.containers.clear()
    return failures


if __name__ == "__main__":
    sys.exit(1 if sum(test(kind) for kind in (sys.argv[1:] or ("files", "s3"))) else 0)
