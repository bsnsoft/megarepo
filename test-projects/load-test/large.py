#!/usr/bin/env python3
"""What an upgrade, requests and the nightly tasks take with a large database.

    large.py --jar megarepo.jar --directory /var/tmp/large [--compare OLDER_JAR]
             [--assets 300000] [--audit 1500000]

It takes the recorded installation of 0.11.0 that the upgrade tests use, fills its tables with SQL,
and starts MegaRepo on it. With --compare it does everything with both versions in turns, on the same
data. Next to the times, which depend on the machine and on what else it does, it writes down what
does not: the number of SQL statements, the blocks PostgreSQL reads for them (8 KB each), and the
memory MegaRepo allocates. The plans of all statements that take longer than 200 ms are in
<directory>.plans.log.

There are no files for the invented assets: that many would take longer to create than everything else
here. So downloads and what a blob store check does with files are not measured here, but in soak.py.

A million assets and five million audit entries take 3 GB, and once more as much for the tasks, which
work on a copy. Everything is deleted at the end. No connection leaves this machine: all of them go
through a proxy that does not exist.
"""

import argparse
import base64
import json
import os
import re
import shutil
import signal
import sys
import threading
import time
import urllib.error
import urllib.request

import soak
from soak import APP_PORT, DB_PASSWORD, DB_PORT, HEAP, NotEnoughSpace, Programs, URL, wait_until_healthy

RECORDING = os.path.join(soak.HERE, "../../app/megarepo-app/src/test/resources/upgrade/0.11.0")
ADMIN = "admin:" + json.load(open(os.path.join(RECORDING, "expected.json"), encoding="utf-8"))["adminPassword"]

# Repository, share of the assets, path, versions per component, files per version
CONTENTS = [
    ("maven-central", "maven2", 0.40, 10, 2),
    ("maven-releases", "maven2", 0.10, 500, 2),
    ("npm-proxy", "npm", 0.20, 40, 1),
    ("pypi-hosted", "pypi", 0.10, 20, 1),
    ("nuget-hosted", "nuget", 0.10, 20, 2),
    ("docker-hosted", "docker", 0.05, 50, 1),
    ("raw-hosted", "raw", 0.05, 1, 1),
]
NAMES = {
    "maven2": ("'org.example.group' || p % 500", "'library-' || p", "'1.' || v / 20 || '.' || v % 20"),
    "npm": ("CASE WHEN p % 4 = 0 THEN 'scope' || p % 50 END", "'package-' || p", "'1.' || v / 20 || '.' || v % 20"),
    "pypi": ("NULL", "'project-' || p", "'1.' || v / 20 || '.' || v % 20"),
    "nuget": ("NULL", "'example.package' || p", "'1.' || v / 20 || '.' || v % 20"),
    "docker": ("NULL", "'team/image-' || p", "'build-' || v"),
    "raw": ("'files/' || p % 1000", "'file-' || p || '.bin'", "'1'"),
}
PATHS = {
    "maven2": "replace(c.namespace, '.', '/') || '/' || c.name || '/' || c.version || '/' || c.name || '-' || c.version"
              " || (ARRAY['.jar', '.pom'])[f]",
    "npm": "coalesce('@' || c.namespace || '/', '') || c.name || '/-/' || c.name || '-' || c.version || '.tgz'",
    "pypi": "'packages/' || c.name || '-' || c.version || '-py3-none-any.whl'",
    "nuget": "'v3-flatcontainer/' || c.name || '/' || c.version || '/' || c.name"
             " || (ARRAY['.' || c.version || '.nupkg', '.nuspec'])[f]",
    "docker": "'v2/' || c.name || '/manifests/' || c.version",
    "raw": "c.namespace || '/' || c.name",
}


class Large(Programs):
    def create_database(self):
        super().create_database()
        self.stop_database()
        with open(os.path.join(self.database, "postgresql.conf"), "a", encoding="utf-8") as file:
            file.write("shared_preload_libraries = 'pg_stat_statements, auto_explain'\npg_stat_statements.max = 10000\n"
                       "auto_explain.log_min_duration = '200ms'\nauto_explain.log_analyze = on\n"
                       "auto_explain.log_buffers = on\nauto_explain.log_timing = off\n")
        self.start_database()
        self.psql("CREATE EXTENSION pg_stat_statements", "postgres")

    def start_app(self, jar, database="megarepo"):
        """@return seconds until it is healthy, and what it has written to its log"""
        temporary = os.path.join(self.work, "tmp")
        os.makedirs(temporary, exist_ok=True)
        log = os.path.join(self.work, "app.log")
        position = os.path.getsize(log) if os.path.exists(log) else 0
        self.start(
            "app", "java", f"-Xmx{HEAP}", f"-Xlog:gc*:file={self.work}/gc.log:time,uptime:filecount=0",
            f"-Djava.io.tmpdir={temporary}", "-jar", jar,
            "--server.address=127.0.0.1", f"--server.port={APP_PORT}",
            f"--spring.datasource.url=jdbc:postgresql://127.0.0.1:{DB_PORT}/{database}?stringtype=unspecified",
            "--spring.datasource.username=megarepo", f"--spring.datasource.password={DB_PASSWORD}",
            f"--megarepo.data-directory={self.work}/data",
            "--megarepo.outbound-proxy.enabled=true", "--megarepo.outbound-proxy.host=127.0.0.1",
            "--megarepo.outbound-proxy.port=9")
        seconds = wait_until_healthy(self, limit=1800)

        def written():
            with open(log, encoding="utf-8") as file:
                file.seek(position)
                return file.read()
        return seconds, written

    def psql(self, statement, database="megarepo"):
        return self.output_of(
            "psql", "-h", "127.0.0.1", "-p", str(DB_PORT), "-U", "megarepo", "-v", "ON_ERROR_STOP=1", "-Atq",
            "-c", "SET synchronous_commit = off", "-c", "SET maintenance_work_mem = '256MB'", "-c", statement,
            database, timeout=7200)

    # What does not depend on how busy the machine is

    def begin(self):
        self.heap = self.used_heap()
        self.collected = self.collections()
        self.psql("SELECT FROM pg_stat_statements_reset()", "postgres")

    def result(self, database="megarepo"):
        """@return statements, blocks read, MB allocated since begin()"""
        statements, blocks = self.psql(f"""
            SELECT coalesce(sum(calls), 0), coalesce(sum(shared_blks_hit + shared_blks_read + temp_blks_read), 0)::bigint
            FROM pg_stat_statements s JOIN pg_database d ON d.oid = s.dbid WHERE d.datname = '{database}'""", "postgres").split("|")
        freed = sum(before - after for before, after in self.collections()[len(self.collected):])
        return int(statements), int(blocks), max(0, round(self.used_heap() - self.heap + freed))

    def used_heap(self):
        info = self.output_of("jcmd", str(self.running["app"].pid), "GC.heap_info")
        return int(re.search(r"used (\d+)K", info).group(1)) / 1024

    def collections(self):
        """@return MB before and after each of them"""
        with open(os.path.join(self.work, "gc.log"), encoding="utf-8") as file:
            return [(int(before), int(after)) for before, after in
                    re.findall(r"GC\(\d+\) Pause.* (\d+)M->(\d+)M\(\d+M\)", file.read())]


def in_a_hurry(p, yes):
    """Without care for a crash, which would only mean to start again."""
    for setting in ("fsync", "full_page_writes"):
        p.psql(f"ALTER SYSTEM SET {setting} = {'off' if yes else 'on'}")
    p.psql("SELECT pg_reload_conf()")


def fill(p, assets, audit):
    """In the order in which it grows: the indexes are there while the rows come."""
    p.output_of("psql", "-h", "127.0.0.1", "-p", str(DB_PORT), "-U", "megarepo", "-v", "ON_ERROR_STOP=1", "-q",
                "-f", os.path.join(RECORDING, "database.sql"), "megarepo")
    p.psql("UPDATE scheduled_tasks SET enabled = false")
    in_a_hurry(p, True)
    for repository, format_, share, versions, files in CONTENTS:
        namespace, name, version = NAMES[format_]
        products = max(1, round(assets * share / versions / files))
        p.psql(f"""
            INSERT INTO components (repository_id, format, namespace, name, version, created_at, updated_at)
            SELECT r.id, '{format_}', {namespace}, {name}, {version}, at, at
            FROM repositories r, generate_series(1, {products}) p, generate_series(1, {versions}) v,
                 LATERAL (SELECT now() - INTERVAL '1 hour' * ({versions} - v) * 8 - INTERVAL '1 minute' * p) AS t(at)
            WHERE r.name = '{repository}'""")
        p.psql(f"""
            INSERT INTO assets (repository_id, component_id, format, path, blob_ref, content_type, size, checksum_md5,
                                checksum_sha1, checksum_sha256, checksum_sha512, last_downloaded, last_modified,
                                created_by, created_by_ip, created_at, updated_at)
            SELECT c.repository_id, c.id, c.format, {PATHS[format_]},
                   r.blob_store_name || '@vol-00/chap-' || lpad((random() * 999)::int::text, 3, '0') || '/' || gen_random_uuid(),
                   'application/octet-stream', (random() * 2000000)::bigint, h, h || left(h, 8), h || md5(h),
                   h || md5(h) || md5(h || 1) || md5(h || 2),
                   CASE WHEN random() < 0.6 THEN now() - INTERVAL '1 day' * random() * 200 END,
                   c.created_at, 'deployer', '10.0.0.1', c.created_at, c.created_at
            FROM repositories r JOIN components c ON c.repository_id = r.id, generate_series(1, {files}) f,
                 LATERAL (SELECT md5(c.id::text || f)) AS t(h)
            WHERE r.name = '{repository}' AND NOT EXISTS (SELECT 1 FROM assets a WHERE a.component_id = c.id)""")
        p.check_space()
    for start in range(0, audit, 500_000):
        # 200 days, and older entries than the 180 days that are kept are among them.
        p.psql(f"""
            INSERT INTO audit_log ("timestamp", user_id, action, repository, path, size, ip_address, format, duration_ms)
            SELECT now() - INTERVAL '200 days' * (1 - n::float / {audit}),
                   'user-' || n % 200, (ARRAY['DOWNLOAD','DOWNLOAD','DOWNLOAD','DOWNLOAD','UPLOAD'])[n % 5 + 1],
                   'maven-central', 'org/example/group' || n % 500 || '/library-' || n % 20000 || '/1.0.' || n % 10
                       || '/library-' || n % 20000 || '-1.0.' || n % 10 || '.jar',
                   n % 2000000, '10.0.' || n % 4 || '.' || n % 250, 'maven2', n % 300
            FROM generate_series({start + 1}, {min(audit, start + 500_000)}) n""")
        p.check_space()
    in_a_hurry(p, False)
    p.psql("VACUUM (ANALYZE)")


def sizes(p):
    rows = p.sql("""SELECT relname, reltuples::bigint, pg_table_size(oid) / 1000000, pg_indexes_size(oid) / 1000000
        FROM pg_class WHERE relkind = 'r' AND pg_total_relation_size(oid) > 5000000 ORDER BY pg_total_relation_size(oid) DESC""")
    return [row.split("|") for row in rows.splitlines()]


def request(method, path, body=None, content_type="application/json", timeout=900):
    call = urllib.request.Request(URL + path, method=method, data=body)
    call.add_header("Authorization", "Basic " + base64.b64encode(ADMIN.encode()).decode())
    call.add_header("Content-Type", content_type)
    started = time.monotonic()
    try:
        with urllib.request.urlopen(call, timeout=timeout) as response:
            status, answer = response.status, response.read()
    except urllib.error.HTTPError as e:
        status, answer = e.code, e.read()
    return status, answer, time.monotonic() - started


def js(value):
    return json.dumps(value).encode()


REQUESTS = [
    ("dashboard", "GET", "/api/v1/metrics"),
    ("throughput", "GET", "/api/v1/metrics/throughput"),
    ("Prometheus", "GET", "/actuator/prometheus"),
    ("repositories", "GET", "/api/v1/repositories"),
    ("blob stores", "GET", "/api/v1/blobstores"),
    ("components of a repository", "GET", "/api/v1/components?repository=maven-central"),
    ("components, filtered", "GET", "/api/v1/components?repository=maven-central&filter=library-77"),
    ("assets of a repository", "GET", "/api/v1/assets?repository=maven-central"),
    ("search for a word", "GET", "/api/v1/search?q=library-123"),
    ("search for nothing there", "GET", "/api/v1/search?q=nothing-like-this"),
    ("search for two letters", "GET", "/api/v1/search?q=li"),
    ("search in a repository", "GET", "/api/v1/search?q=package-12&repository=npm-proxy"),
    ("search by group", "GET", "/api/v1/search?group=org.example.group7&format=maven2"),
    ("audit log", "GET", "/api/v1/audit"),
    ("audit log of a user", "GET", "/api/v1/audit?user=user-17"),
    ("audit log, uploads", "GET", "/api/v1/audit?action=UPLOAD&user=user-4"),
    ("audit log of a path", "GET", "/api/v1/audit?path=library-19999"),
    ("audit log, nothing", "GET", "/api/v1/audit?user=nobody"),
    ("recent activity", "GET", "/api/v1/activity/recent"),
    ("cached files", "GET", "/api/v1/repositories/maven-central/cache"),
    ("cached files, list", "GET", "/api/v1/repositories/maven-central/cache/assets"),
    ("preview of permissions", "GET", "/api/v1/security/repository-permissions/preview"),
    ("missing content", "GET", "/api/v1/admin/missing-blobs"),
    ("components without files", "GET", "/api/v1/admin/empty-components"),
    ("PyPI index of all projects", "GET", "/repository/pypi-hosted/simple/"),
    ("NuGet search for a word", "GET", "/repository/nuget-hosted/v3/search?q=package12"),
    ("NuGet search for all", "GET", "/repository/nuget-hosted/v3/search?q=&take=20"),
    ("cleanup preview, versions", "POST", "/api/v1/cleanup-policies/preview?repository=maven-central",
     js({"criteria": {"retainNVersions": 5}})),
    ("cleanup preview, downloads", "POST", "/api/v1/cleanup-policies/preview?repository=maven-central",
     js({"criteria": {"lastDownloaded": 150}})),
    ("missing file", "GET", "/repository/maven-releases/org/example/nothing/1.0/nothing-1.0.jar"),
    ("upload", "PUT", "/repository/raw-hosted/large/1{n}.txt", b"content"),
    ("Maven upload of a snapshot", "PUT", "/repository/maven-snapshots/org/example/lib/1.{n}-SNAPSHOT/lib-1.{n}-SNAPSHOT.jar", b"content"),
    ("Maven metadata, upload", "PUT", "/repository/maven-releases/org/example/group1/library-1/maven-metadata.xml", (
        "<metadata><groupId>org.example.group1</groupId><artifactId>library-1</artifactId><versioning><versions>"
        + "".join(f"<version>1.{n // 20}.{n % 20}</version>" for n in range(1, 501))
        + "</versions></versioning></metadata>").encode()),
    ("Maven metadata, 500 versions", "GET", "/repository/maven-releases/org/example/group1/library-1/maven-metadata.xml"),
    ("PyPI page of a project", "GET", "/repository/pypi-hosted/simple/project-7/"),
    ("download", "GET", "/repository/raw-hosted/large/0.txt"),
    ("delete", "DELETE", "/repository/raw-hosted/large/1{n}.txt"),
]


# Once and last, for they change a lot
CHANGES = [
    ("delete by pattern", "POST", "/api/v1/repositories/npm-proxy/cache/invalidate/pattern", js({"pattern": ".*/package-1[0-9]-1.0.*"})),
    ("delete all cached files", "POST", "/api/v1/repositories/npm-proxy/cache/invalidate", b""),
    ("delete a repository", "DELETE", "/api/v1/repositories/maven-central"),
]


def measure_requests(p, requests, repeat, database="megarepo"):
    """The figures of the first call, the shortest time of all."""
    results = {}
    for name, method, path, *body in requests:
        times = []
        for n in range(repeat):
            if n == 0:
                p.begin()
            answered, _, seconds = request(method, path.replace("{n}", str(n)), body[0] if body else None)
            times.append(seconds)
            if n == 0:
                status, (statements, blocks, megabytes) = answered, p.result(database)
            if sum(times) > 60:
                break
        results[name] = {"status": status, "statements": statements, "blocks": blocks, "allocatedMb": megabytes,
                         "ms": round(min(times) * 1000)}
        p.check_space()
    return results


def measure_tasks(p, database):
    """One after the other, while somebody else asks for a small file."""
    results = {}
    for task in json.loads(request("GET", "/api/v1/tasks")[1]):
        if task["type"] in ("security.nvd.sync", "security.advisory.sync"):
            continue  # They need the internet.
        gone, slowest = threading.Event(), [0.0]

        def bystander():
            while not gone.wait(0.5):
                slowest[0] = max(slowest[0], request("GET", "/repository/raw-hosted/large/0.txt")[2])

        thread = threading.Thread(target=bystander)
        p.begin()
        thread.start()
        started = time.monotonic()
        request("POST", f"/api/v1/tasks/{task['id']}/run", b"")
        while (state := json.loads(request("GET", f"/api/v1/tasks/{task['id']}")[1]))["currentState"] != "WAITING":
            time.sleep(0.2)
            p.check_space()
        seconds = time.monotonic() - started
        gone.set()
        thread.join()
        statements, blocks, megabytes = p.result(database)
        peak = max([before for before, _ in p.collections()[len(p.collected):]], default=round(p.used_heap()))
        results[task["type"]] = {
            "status": state["lastRunResult"], "statements": statements, "blocks": blocks, "allocatedMb": megabytes,
            "ms": round(seconds * 1000), "peakHeapMb": peak, "slowestDownloadMs": round(slowest[0] * 1000),
            "message": state.get("message")}
    return results


def table(title, by_version):
    names = list(dict.fromkeys(name for results in by_version.values() for name in results))
    print(f"\n{title:<42}" + "".join(f"{version:^48}" for version in by_version))
    print(f"{'':<42}" + f"{'':>6}{'statements':>12}{'blocks':>12}{'MB':>8}{'ms':>10}" * len(by_version))
    for name in names:
        row = f"  {name:<40}"
        for results in by_version.values():
            r = results.get(name)
            row += (f"{r['status']:>6}{r['statements']:>12,}{r['blocks']:>12,}{r['allocatedMb']:>8,}{r['ms']:>10,}" if r else " " * 48)
        print(row, flush=True)


def best(one, other):
    """The same requests twice: the figures of the first round, the shorter time."""
    return {name: r | {"ms": min(r["ms"], other[name]["ms"])} for name, r in one.items()}


def corpus(written, limit=1800):
    """The list of names for the firewall is built after every start, and would be counted with the requests."""
    end = time.monotonic() + limit
    while time.monotonic() < end:
        if found := re.search(r"name corpus refreshed: .* from (\d+) components in (\d+) ms", written()):
            return int(found.group(2))
        time.sleep(1)
    return None


def run(options):
    work = os.path.abspath(options.directory)
    os.makedirs(work)
    options.faketime = options.disk = None
    jars = {os.path.basename(jar).removesuffix(".jar"): os.path.abspath(jar) for jar in (options.compare, options.jar) if jar}
    p, results = Large(work, options), {"assets": options.assets, "audit": options.audit, "machineLoad": [], "starts": {}}
    try:
        p.check_space()
        p.create_database()
        started = time.monotonic()
        fill(p, options.assets, options.audit)
        results["sizes"] = sizes(p)
        print(f"filled in {time.monotonic() - started:.0f} s, {p.check_space()[1]} GB")
        print("\n".join(f"  {name:30}{int(rows):>12,} rows {table_:>6} MB, indexes {indexes:>6} MB"
                        for name, rows, table_, indexes in results["sizes"]), flush=True)

        first = next(iter(jars))
        seconds, written = p.start_app(jars[first])
        migrated = re.search(r"Successfully applied (\d+) migrations?.*execution time ([\d:.]+)", written())
        results["upgrade"] = {"version": first, "seconds": seconds, "migrations": migrated.groups() if migrated else None}
        print(f"start of {first} with the upgrade {seconds} s, migrations {results['upgrade']['migrations']}", flush=True)
        request("PUT", "/repository/raw-hosted/large/0.txt", b"content", "text/plain")
        p.end("app")

        rounds = {name: [] for name in jars}
        for _ in range(2):
            for name, jar in jars.items():
                seconds, written = p.start_app(jar)
                milliseconds = corpus(written)
                p_blocks = p.psql("""SELECT coalesce(sum(shared_blks_hit + shared_blks_read), 0)::bigint FROM pg_stat_statements
                    WHERE query LIKE '%components%' AND query ILIKE '%order by%'""", "postgres")
                p.psql("SELECT FROM pg_stat_statements_reset()", "postgres")
                results["starts"].setdefault(name, []).append(
                    {"seconds": seconds, "nameCorpusMs": milliseconds, "nameCorpusBlocks": int(p_blocks)})
                results["machineLoad"].append(round(os.getloadavg()[0], 1))
                print(f"{name}: start {seconds} s, name corpus {milliseconds} ms, {int(p_blocks):,} blocks, "
                      f"load {results['machineLoad'][-1]}", flush=True)
                rounds[name].append(measure_requests(p, REQUESTS, 3))
                p.end("app")
        results["requests"] = {name: best(*both) for name, both in rounds.items()}
        table("Requests", results["requests"])

        results["tasks"], results["changes"] = {}, {}
        for name, jar in jars.items():
            p.psql("CREATE DATABASE copy TEMPLATE megarepo", "postgres")
            _, written = p.start_app(jar, "copy")
            corpus(written)
            status, answer, _ = request("POST", "/api/v1/cleanup-policies", js({
                "name": "keep-5", "format": "maven2", "criteria": {"retainNVersions": 5, "lastDownloaded": 150},
                "repositories": ["maven-central"]}))
            assert status < 300, answer
            results["tasks"][name] = measure_tasks(p, "copy")
            results["changes"][name] = measure_requests(p, CHANGES, 1, "copy")
            p.end("app")
            p.psql("DROP DATABASE copy", "postgres")
        table("Tasks", results["tasks"])
        for name, tasks in results["tasks"].items():
            for type_, r in tasks.items():
                print(f"  {name} {type_}: most heap in use {r['peakHeapMb']} MB, slowest download meanwhile "
                      f"{r['slowestDownloadMs']} ms {r['message'] or ''}")
        table("Changes", results["changes"])
        print(f"\nLoad of the machine: {results['machineLoad']}")
    finally:
        p.end("app")
        p.stop_database("immediate")
        with open(work + ".json", "w", encoding="utf-8") as file:
            json.dump(results, file, indent=1)
        if os.path.exists(os.path.join(work, "database.log")):
            shutil.copy(os.path.join(work, "database.log"), work + ".plans.log")
        if not options.keep:
            for name in ("database", "data", "tmp"):
                shutil.rmtree(os.path.join(work, name), ignore_errors=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--directory", required=True, help="does not exist yet")
    parser.add_argument("--compare", help="JAR of the version to compare with; it runs first")
    parser.add_argument("--assets", type=int, default=300_000)
    parser.add_argument("--audit", type=int, default=1_500_000)
    parser.add_argument("--keep", action="store_true", help="do not delete the database at the end")
    parser.add_argument("--min-free-gb", type=float, default=15, help="end the run if less than that is free")
    parser.add_argument("--max-gb", type=float, default=5, help="end the run if it takes more than that")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit("Stopped"))
    try:
        run(parser.parse_args())
    except NotEnoughSpace as e:
        raise SystemExit(f"Ended: {e}")
