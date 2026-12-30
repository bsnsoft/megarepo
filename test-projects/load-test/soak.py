#!/usr/bin/env python3
"""Runs MegaRepo under everyday load for hours, disturbs it, and measures.

    ./soak.py run MEGAREPO_JAR [--minutes 130] [--no-faults | --only DISTURBANCES]
    ./soak.py run MEGAREPO_JAR --minutes 15 --everything-on-the-disk
    ./soak.py report [--directory DIRECTORY]

Needs Java 21, the programs of PostgreSQL 16 or newer (initdb, pg_ctl, psql) and Python 3.9. With
slapd (OpenLDAP) half of the developers log in through a directory. Everything runs on this machine,
listens on 127.0.0.1 only and is stopped and deleted at the end; the upstream is a process of its own
as well, so no public server gets a request.

The blobs are on a small file system of a fixed size, because it is filled on purpose. On macOS the
script creates it. On Linux, give it one with --disk, for example
"mount -t tmpfs -o size=500m tmpfs /mnt/soak"; without one that disturbance is left out.

What the load consists of is in load.py, what is disturbed and when in FAULTS below. See README.md.
"""

import argparse
import json
import os
import shutil
import signal
import socket
import statistics
import subprocess
import sys
import time
import urllib.error
import urllib.request

from load import ADMIN, DIRECTORY, KEEP_VERSIONS, LOCAL, Http

HERE = os.path.dirname(os.path.abspath(__file__))
GB = 1_000_000_000

HEAP = os.environ.get("SOAK_HEAP", "512m")
FIRST_PORT = int(os.environ.get("SOAK_PORT", "18090"))
APP_PORT, DB_PORT, DB_PROXY_PORT, UPSTREAM_PORT, LDAP_PORT = range(FIRST_PORT, FIRST_PORT + 5)
URL = f"http://127.0.0.1:{APP_PORT}"
DB_PASSWORD = "soak-database-password"

DISK_MB = 500
GRACE = "3m"
NIGHTLY = "0 */5 * * * ?"  # What otherwise happens at night happens every five minutes here.


class NotEnoughSpace(Exception):
    pass


# --- Programs -----------------------------------------------------------------------------------


class Programs:
    """The processes of a run. Only these are ever stopped, by the handle they were started with."""

    def __init__(self, work, options):
        self.work, self.options = work, options
        self.running = {}
        self.disk = None
        self.disk_is_mine = False
        self.database = os.path.join(work, "database")
        self.environment = dict(os.environ, PYTHONDONTWRITEBYTECODE="1", PGPASSWORD=DB_PASSWORD, LC_ALL="C")
        self.clock = {}
        if options.faketime:
            # The application and the database get the same wrong time, as on one machine.
            self.clock = {
                "LD_PRELOAD": options.faketime, "FAKETIME_TIMESTAMP_FILE": os.path.join(work, "clock"),
                "FAKETIME_CACHE_DURATION": "1", "FAKETIME_DONT_FAKE_MONOTONIC": "1", "FAKETIME_DISABLE_SHM": "1"}

    def start(self, name, *command, **environment):
        log = open(os.path.join(self.work, name + ".log"), "ab")
        self.running[name] = subprocess.Popen(
            command, stdout=log, stderr=log, stdin=subprocess.DEVNULL, cwd=self.work, start_new_session=True,
            env=self.environment | environment)
        log.close()

    def end(self, name, how=signal.SIGTERM, limit=60):
        """@return seconds and exit code"""
        process = self.running.pop(name, None)
        if process is None:
            return 0, None
        started = time.monotonic()
        process.send_signal(how)
        try:
            process.wait(limit)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        return round(time.monotonic() - started, 1), process.returncode

    def output_of(self, *command, timeout=300):
        result = subprocess.run(command, capture_output=True, text=True, timeout=timeout, env=self.environment)
        if result.returncode:
            raise RuntimeError(f"{' '.join(command[:4])} …: {(result.stderr or result.stdout).strip()[-1500:]}")
        return result.stdout.strip()

    # The database

    def create_database(self):
        password = os.path.join(self.work, "password")
        with open(password, "w", encoding="utf-8") as file:
            file.write(DB_PASSWORD)
        self.output_of("initdb", "-D", self.database, "-U", "megarepo", "--pwfile", password,
                       "--auth=scram-sha-256", "-E", "UTF8", "--locale=C")
        os.remove(password)
        with open(os.path.join(self.database, "postgresql.conf"), "a", encoding="utf-8") as file:
            file.write(f"listen_addresses = '127.0.0.1'\nport = {DB_PORT}\nunix_socket_directories = ''\n"
                       "max_wal_size = 64MB\nmin_wal_size = 32MB\nshared_buffers = 64MB\n")
        self.start_database()
        self.output_of("createdb", "-h", "127.0.0.1", "-p", str(DB_PORT), "-U", "megarepo", "megarepo")

    def start_database(self):
        # Not as a child of ours: pg_ctl knows how to stop it in all the ways that are needed here.
        with open(os.path.join(self.work, "database.log"), "ab") as log:
            subprocess.run(["pg_ctl", "-D", self.database, "-w", "-t", "120", "start"], stdout=log, stderr=log,
                           stdin=subprocess.DEVNULL, env=self.environment | self.clock, check=True)

    def stop_database(self, mode="fast"):
        if os.path.exists(os.path.join(self.database, "postmaster.pid")):
            subprocess.run(["pg_ctl", "-D", self.database, "-w", "-m", mode, "stop"], capture_output=True, check=False,
                           env=self.environment)

    def sql(self, statement):
        return self.output_of("psql", "-h", "127.0.0.1", "-p", str(DB_PORT), "-U", "megarepo", "-Atc", statement, "megarepo")

    # The disk that can be full

    def create_disk(self):
        if self.options.disk:
            self.disk = self.options.disk
            os.makedirs(self.disk, exist_ok=True)
        elif sys.platform == "darwin":
            self.disk = os.path.join(self.work, "disk")
            os.makedirs(self.disk)
            image = os.path.join(self.work, "disk.dmg")
            # UDIF allocates the whole size now. A sparse image would take the space from others later.
            self.output_of("hdiutil", "create", "-size", f"{DISK_MB}m", "-fs", "HFS+", "-type", "UDIF",
                           "-volname", "soak", "-layout", "NONE", image)
            self.output_of("hdiutil", "attach", "-nobrowse", "-mountpoint", self.disk, image)
            self.disk_is_mine = True
        if self.disk and not self.is_small_and_its_own():
            raise NotEnoughSpace(f"{self.disk} is not a file system of its own of at most 1 GB, and is not filled")

    def is_small_and_its_own(self):
        return (os.stat(self.disk).st_dev != os.stat(self.work).st_dev
                and shutil.disk_usage(self.disk).total <= 1.1 * GB)

    # MegaRepo

    def start_app(self):
        data = os.path.join(self.disk or self.work, "data")
        temporary = os.path.join(self.disk if self.options.everything_on_the_disk else self.work, "tmp")
        os.makedirs(temporary, exist_ok=True)
        self.start(
            "app", "java", f"-Xmx{HEAP}", f"-Xlog:gc*:file={self.work}/gc.log:time,uptime:filecount=3",
            "-XX:+HeapDumpOnOutOfMemoryError", f"-XX:HeapDumpPath={self.work}", f"-Djava.io.tmpdir={temporary}",
            "-jar", self.options.jar, "--server.address=127.0.0.1", f"--server.port={APP_PORT}",
            f"--spring.datasource.url=jdbc:postgresql://127.0.0.1:{DB_PROXY_PORT}/megarepo?stringtype=unspecified",
            "--spring.datasource.username=megarepo", f"--spring.datasource.password={DB_PASSWORD}",
            f"--megarepo.data-directory={data}",
            f"--megarepo.security.default-admin-password={ADMIN[1]}",
            # MegaRepo never connects to its own machine for an upstream. As a proxy it may be there.
            "--megarepo.outbound-proxy.enabled=true", "--megarepo.outbound-proxy.host=127.0.0.1",
            f"--megarepo.outbound-proxy.port={UPSTREAM_PORT}",
            f"--megarepo.storage.deletion-grace-period={GRACE}", f"--megarepo.docker.gc.grace-period={GRACE}",
            "--megarepo.security.jwt.access-token-expiry=10m", "--megarepo.security.jwt.max-session=45m",
            **self.clock)

    def start_directory(self):
        slapd = shutil.which("slapd") or next((path for path in (
            "/opt/homebrew/opt/openldap/libexec/slapd", "/usr/local/opt/openldap/libexec/slapd", "/usr/sbin/slapd",
            "/usr/lib/slapd") if os.path.exists(path)), None)
        schemas = next((path for path in ("/opt/homebrew/etc/openldap/schema", "/usr/local/etc/openldap/schema",
                                          "/etc/openldap/schema", "/etc/ldap/schema") if os.path.exists(path)), None)
        if not slapd or not schemas:
            return False
        data, configuration = os.path.join(self.work, "directory"), os.path.join(self.work, "directory.conf")
        modules = next((path for path in ("/usr/lib/openldap", "/usr/lib/ldap") if os.path.exists(path)), None)
        os.makedirs(data, exist_ok=True)
        with open(configuration, "w", encoding="utf-8") as file:
            file.write("".join(f"include {schemas}/{name}.schema\n" for name in ("core", "cosine", "inetorgperson")))
            if modules:
                file.write(f"modulepath {modules}\nmoduleload back_mdb\n")
            file.write('database mdb\nmaxsize 10485760\nsuffix "dc=soak"\nrootdn "cn=admin,dc=soak"\n'
                       f"rootpw soak-directory-password\ndirectory {data}\n")
        if not os.listdir(data):
            subprocess.run([slapd, "-T", "add", "-f", configuration], input=directory_entries(), text=True,
                           capture_output=True, check=True)
        self.start("directory", slapd, "-f", configuration, "-h", f"ldap://127.0.0.1:{LDAP_PORT}", "-d", "0")
        return True

    def start_python(self, name, *arguments, **environment):
        self.start(name, sys.executable, os.path.join(HERE, name + ".py"), *arguments, **environment)

    def start_upstream(self):
        self.start_python("upstream", self.work, PORT=str(UPSTREAM_PORT))

    def start_all(self):
        check_ports()
        self.create_disk()
        if self.options.everything_on_the_disk:
            self.database = os.path.join(self.disk, "database")
        set_clock(self.work, 0)
        self.create_database()
        self.start_python("dbproxy", self.work, PORT=str(DB_PROXY_PORT), DATABASE=f"127.0.0.1:{DB_PORT}")
        self.start_upstream()
        with_directory = self.start_directory()
        self.start_app()
        wait_until_healthy(self)
        configure(with_directory)

    def stop_all(self):
        for name in ("load", "app", "dbproxy", "upstream", "directory"):
            self.end(name, limit=40)
        self.stop_database()
        if self.disk_is_mine:
            subprocess.run(["hdiutil", "detach", "-force", self.disk], capture_output=True, check=False)
        # What was measured stays. It is a few megabytes.
        for name in ("disk.dmg",):
            if os.path.exists(os.path.join(self.work, name)):
                os.remove(os.path.join(self.work, name))
        for name in ("database", "directory", "data", "tmp"):
            shutil.rmtree(os.path.join(self.work, name), ignore_errors=True)
        if self.options.disk:
            for name in ("database", "data", "tmp", "filler"):
                path = os.path.join(self.options.disk, name)
                shutil.rmtree(path, ignore_errors=True) if os.path.isdir(path) else os.path.exists(path) and os.remove(path)

    # Not at the expense of others

    def check_space(self):
        free = shutil.disk_usage(self.work).free / GB
        if free < self.options.min_free_gb:
            raise NotEnoughSpace(f"only {free:.1f} GB are free, {self.options.min_free_gb} have to stay")
        used = sum(os.lstat(os.path.join(root, name)).st_size for root, _, names in os.walk(self.work)
                   if not root.startswith(os.path.join(self.work, "disk")) for name in names if self.exists(root, name)) / GB
        if used > self.options.max_gb:
            raise NotEnoughSpace(f"this run takes {used:.1f} GB, {self.options.max_gb} are allowed")
        return round(free, 1), round(used, 2)

    @staticmethod
    def exists(root, name):
        return os.path.lexists(os.path.join(root, name))


def check_ports():
    """A program of somebody else on one of them would be taken for ours, and the run would be worthless."""
    for port in range(FIRST_PORT, LDAP_PORT + 1):
        with socket.socket() as probe:
            try:
                probe.bind(("127.0.0.1", port))
            except OSError:
                sys.exit(f"Port {port} is in use. Choose five others with SOAK_PORT, the first of them")


def directory_entries():
    entries = ["dn: dc=soak\nobjectClass: dcObject\nobjectClass: organization\no: Load test\ndc: soak"]
    entries += [f"dn: ou={ou},dc=soak\nobjectClass: organizationalUnit\nou: {ou}" for ou in ("people", "groups")]
    entries += [f"dn: uid={user},ou=people,dc=soak\nobjectClass: inetOrgPerson\nuid: {user}\ncn: {user}\nsn: {user}\n"
                f"mail: {user}@example.com\nuserPassword: {password}" for user, password in DIRECTORY.items()]
    entries.append("dn: cn=nx-developers,ou=groups,dc=soak\nobjectClass: groupOfNames\ncn: nx-developers\n"
                   + "\n".join(f"member: uid={user},ou=people,dc=soak" for user in DIRECTORY))
    return "\n\n".join(entries) + "\n"


# --- The installation --------------------------------------------------------------------------


def admin(method, path, body=None, timeout=60):
    request = urllib.request.Request(URL + path, method=method, data=None if body is None else json.dumps(body).encode())
    request.add_header("Authorization", Http.basic(*ADMIN))
    request.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(request, timeout=timeout) as response:
        data = response.read()
    return json.loads(data) if data and response.headers.get_content_type() == "application/json" else data.decode()


def healthy():
    try:
        with urllib.request.urlopen(URL + "/actuator/health", timeout=5) as response:
            return response.status == 200
    except (OSError, ValueError):
        return False


def wait_until_healthy(programs, limit=300):
    started = time.monotonic()
    while not healthy():
        ended = programs.running["app"].poll()
        if ended is not None or time.monotonic() - started > limit:
            raise RuntimeError(f"MegaRepo is not healthy, exit code {ended}; see {programs.work}/app.log")
        time.sleep(0.2)
    return round(time.monotonic() - started, 1)


def configure(with_directory):
    def repository(name, format_, type_, **attributes):
        admin("POST", "/api/v1/repositories", {
            "name": name, "format": format_, "type": type_, "online": True, "blobStoreName": "default",
            "attributes": attributes})

    def proxy(name, format_, path):
        repository(name, format_, "PROXY", proxy={
            "remoteUrl": f"http://upstream.soak{path}", "metadataCacheTtlMinutes": 2, "cacheTtlMinutes": 1440})

    def group(name, format_, *members):
        repository(name, format_, "GROUP", group={"memberNames": list(members)})

    repository("team-maven", "maven2", "HOSTED")
    repository("team-snapshots", "maven2", "HOSTED", maven={"versionPolicy": "SNAPSHOT"})
    repository("team-files", "raw", "HOSTED")
    proxy("up-maven", "maven2", "/maven/")
    proxy("up-npm", "npm", "/npm/")
    proxy("up-pypi", "pypi", "/pypi/simple/")
    proxy("up-nuget", "nuget", "/nuget/index.json")
    proxy("up-docker", "docker", "/")
    group("maven-all", "maven2", "team-maven", "team-snapshots", "up-maven")
    group("npm-all", "npm", "npm-hosted", "up-npm")
    group("pypi-all", "pypi", "pypi-hosted", "up-pypi")
    group("nuget-all", "nuget", "nuget-hosted", "up-nuget")
    group("docker-all", "docker", "docker-hosted", "up-docker")

    admin("POST", "/api/v1/security/roles", {
        "id": "nx-developers", "name": "Developers", "description": "Those of the group in the directory",
        "privileges": [], "roles": ["nx-viewer"]})
    for user, role in (("ci", "nx-publisher"), ("reader", "nx-viewer")):
        account(user, [role])
    admin("POST", "/api/v1/security/roles", {
        "id": "raw-only", "name": "Raw only", "description": "Nothing but one repository",
        "privileges": ["nx-repository-view-raw-team-files-read"], "roles": []})
    account("stranger", ["raw-only"])
    admin("PUT", "/api/v1/security/repository-permissions", {"enforced": True})
    admin("PUT", "/api/v1/security/anonymous", {"enabled": False, "userId": "anonymous", "realmName": "x"})
    if with_directory:
        admin("POST", "/api/v1/security/ldap", {
            "name": "directory", "sortOrder": 0, "protocol": "ldap", "hostname": "127.0.0.1", "port": LDAP_PORT,
            "searchBase": "dc=soak", "authScheme": "SIMPLE", "authUsername": "cn=admin,dc=soak",
            "authPassword": "soak-directory-password", "connectionTimeout": 5, "retryDelay": 0, "maxRetries": 0,
            "userBaseDn": "ou=people,dc=soak", "userSubtree": True, "userObjectClass": "inetOrgPerson", "userIdAttribute": "uid",
            "userNameAttribute": "cn", "userEmailAttribute": "mail", "ldapGroupsAsRoles": True, "groupType": "static",
            "groupBaseDn": "ou=groups,dc=soak", "groupSubtree": True, "groupObjectClass": "groupOfNames", "groupIdAttribute": "cn",
            "groupMemberAttribute": "member", "groupMemberFormat": "${dn}", "enabled": True})
    else:
        for user, password in DIRECTORY.items():
            account(user, ["nx-developers"], password)

    admin("POST", "/api/v1/cleanup-policies", {
        "name": "few-snapshots", "format": "maven2", "criteria": {"retainNVersions": KEEP_VERSIONS},
        "repositories": ["team-snapshots"]})
    admin("POST", "/api/v1/tasks", {"name": "Docker GC", "type": "docker.gc", "cronExpression": NIGHTLY, "enabled": True})
    for task in admin("GET", "/api/v1/tasks"):
        if task["type"] in ("repository.cleanup", "blobstore.compact", "blobstore.check", "audit.purge"):
            admin("PUT", f"/api/v1/tasks/{task['id']}", {"name": task["name"], "cronExpression": NIGHTLY, "enabled": True})
        elif task["type"] in ("security.advisory.sync", "security.nvd.sync", "security.firewall.facts.resolve"):
            admin("PUT", f"/api/v1/tasks/{task['id']}", {
                "name": task["name"], "cronExpression": task["cronExpression"], "enabled": False})  # The internet


def account(user, roles, password=None):
    admin("POST", "/api/v1/security/users", {
        "userId": user, "firstName": user, "lastName": "Soak", "emailAddress": f"{user}@example.com",
        "password": password or LOCAL[user], "status": "ACTIVE", "roles": roles})


# --- What goes wrong ---------------------------------------------------------------------------


def control(work, part, **values):
    with open(os.path.join(work, part + ".json"), "w", encoding="utf-8") as file:
        json.dump(values, file)


def set_clock(work, seconds):
    with open(os.path.join(work, "clock.new"), "w", encoding="utf-8") as file:
        file.write(f"{seconds:+d}\n")
    os.replace(os.path.join(work, "clock.new"), os.path.join(work, "clock"))


def database_away(p):
    p.stop_database()
    time.sleep(45)
    p.start_database()


def database_killed(p):
    p.stop_database("immediate")
    time.sleep(5)
    p.start_database()


def commits_cut(p):
    control(p.work, "dbproxy", cut_commits=7)
    time.sleep(60)
    control(p.work, "dbproxy")


def upstream_slow(p):
    control(p.work, "upstream", delay=20)
    time.sleep(90)
    control(p.work, "upstream")


def upstream_dead(p):
    p.end("upstream", signal.SIGKILL)
    time.sleep(90)
    p.start_upstream()


def upstream_hangs_up(p):
    control(p.work, "upstream", truncate=True)
    time.sleep(60)
    control(p.work, "upstream")


def directory_away(p):
    if p.end("directory")[1] is not None:
        time.sleep(75)
        p.start_directory()


def disk_full(p):
    if not p.disk or not p.is_small_and_its_own():
        note(p.work, "left out", why="there is no small disk that could be filled")
        return
    filler = os.path.join(p.disk, "filler")
    try:
        end = time.monotonic() + 60
        with open(filler, "ab", buffering=0) as file:
            while time.monotonic() < end:
                try:
                    for size in (1_000_000, 4096):
                        while True:
                            file.write(b"\0" * size)
                except OSError:
                    time.sleep(0.5)  # Full. What others give back in the meantime is taken as well.
    finally:
        os.remove(filler)


def restart(p):
    """As systemd, Docker and Kubernetes do it: SIGTERM, and time to finish."""
    seconds, code = p.end("app")
    note(p.work, "stopped", seconds=seconds, exitCode=code)
    p.start_app()
    note(p.work, "healthy again", seconds=wait_until_healthy(p))


def killed(p):
    p.end("app", signal.SIGKILL)
    p.start_app()
    note(p.work, "healthy again", seconds=wait_until_healthy(p))


def jump(p, seconds, duration):
    if not p.clock:
        note(p.work, "left out", why="without --faketime the clock cannot be changed for a single process")
        return
    set_clock(p.work, seconds)
    time.sleep(duration)
    set_clock(p.work, 0)


def clock_back(p):
    jump(p, -7200, 120)


def clock_forward(p):
    """A wrong time for three minutes, like that of a machine whose battery is empty."""
    jump(p, 40 * 86400, 180)


# When, as a part of the whole time
FAULTS = [
    (0.12, database_away), (0.18, upstream_slow), (0.24, commits_cut), (0.30, disk_full), (0.36, restart),
    (0.42, upstream_dead), (0.48, killed), (0.54, directory_away), (0.60, upstream_hangs_up), (0.66, database_killed),
    (0.72, clock_back), (0.78, clock_forward), (0.86, restart),
]
# With the database and the temporary files on the same small disk
FAULTS_ON_ONE_DISK = [(0.3, disk_full), (0.55, disk_full), (0.65, restart)]


def note(work, event, **values):
    print(time.strftime("%H:%M:%S"), event, *(f"{k}={v}" for k, v in values.items()), flush=True)
    with open(os.path.join(work, "events.jsonl"), "a", encoding="utf-8") as file:
        file.write(json.dumps({"at": round(time.time(), 3), "event": event} | values) + "\n")


# --- Measuring ---------------------------------------------------------------------------------

TABLES = """SELECT json_object_agg(relname, json_build_array(pg_table_size(oid), pg_indexes_size(oid)))
    FROM pg_class WHERE relkind = 'r' AND relnamespace = 'public'::regnamespace AND pg_total_relation_size(oid) > 100000"""
ROWS = """SELECT json_build_object('assets', (SELECT count(*) FROM assets), 'components', (SELECT count(*) FROM components),
    'audit_log', (SELECT count(*) FROM audit_log), 'blob_deletions', (SELECT count(*) FROM blob_deletions))"""
METRICS = (
    ('jvm_memory_used_bytes{application="megarepo",area="heap"', "heapMb", 1e6),
    ('jvm_memory_used_bytes{application="megarepo",area="nonheap"', "nonHeapMb", 1e6),
    ("jvm_threads_live_threads", "threads", 1), ("process_files_open_files", "files", 1),
    ("hikaricp_connections_active{", "connectionsActive", 1), ("hikaricp_connections_pending{", "connectionsWaitedFor", 1),
)


def sample(p, thoroughly):
    free, used = p.check_space()
    values = {"freeGb": free, "usedGb": used, "machineLoad": round(os.getloadavg()[0], 1)}
    try:
        pid = str(p.running["app"].pid)
        if thoroughly and shutil.which("jcmd"):
            p.output_of("jcmd", pid, "GC.run")
        values["rssMb"] = int(p.output_of("ps", "-o", "rss=", "-p", pid)) // 1024
        if p.disk:
            values["diskMb"] = shutil.disk_usage(p.disk).used // 1_000_000
        for line in admin("GET", "/actuator/prometheus", timeout=30).splitlines():
            for metric, key, scale in METRICS:
                if line.startswith(metric):
                    values[key] = round(values.get(key, 0) + float(line.rsplit(" ", 1)[1]) / scale, 1)
        values["databaseConnections"] = int(p.sql(
            "SELECT count(*) FROM pg_stat_activity WHERE usename = 'megarepo' AND pid <> pg_backend_pid()"))
        if thoroughly:
            values["tables"], values["rows"] = json.loads(p.sql(TABLES)), json.loads(p.sql(ROWS))
    except (RuntimeError, OSError, ValueError, KeyError, subprocess.TimeoutExpired) as error:
        values["error"] = str(error)[:200]  # In the middle of a disturbance.
    with open(os.path.join(p.work, "samples.jsonl"), "a", encoding="utf-8") as file:
        file.write(json.dumps({"at": round(time.time(), 3)} | values) + "\n")


class Sampler:
    def __init__(self, programs):
        self.programs, self.next, self.count = programs, 0, 0

    def until(self, end):
        while time.monotonic() < end:
            if time.monotonic() >= self.next:
                sample(self.programs, thoroughly=self.count % 10 == 0)
                self.count += 1
                self.next = time.monotonic() + 30
            time.sleep(min(1, max(0, end - time.monotonic())))


def verify(p):
    result = json.loads(p.output_of(sys.executable, os.path.join(HERE, "load.py"), "verify", URL, p.work, timeout=3600))
    note(p.work, "verified", lost=result["lostCount"], checked=result["checked"], examples=result["lost"][:5])


# --- run ---------------------------------------------------------------------------------------


def run(options):
    work = os.path.abspath(options.directory)
    if os.path.exists(work) and os.listdir(work):
        sys.exit(f"{work} is not empty")
    os.makedirs(work, exist_ok=True)
    options.jar = os.path.abspath(options.jar)
    programs = Programs(work, options)
    try:
        programs.check_space()
        if options.everything_on_the_disk and not options.disk and sys.platform != "darwin":
            sys.exit("--everything-on-the-disk needs --disk here")
        programs.start_all()
        note(work, "version", version=admin("GET", "/api/v1/status/check")["version"], heap=HEAP, minutes=options.minutes)
        programs.start_python("load", "run", URL, work)
        begin, end = time.monotonic(), options.minutes * 60
        sampler = Sampler(programs)
        for share, fault in chosen_faults(options):
            sampler.until(begin + share * end)
            name = fault.__name__.replace("_", " ")
            note(work, "begins", fault=name)
            fault(programs)
            note(work, "ends", fault=name)
        sampler.until(begin + end)
        note(work, "load ends")
        open(os.path.join(work, "stop"), "w").close()
        programs.running.pop("load").wait(300)
        time.sleep(5)
        sample(programs, thoroughly=True)
        verify(programs)
        finish(programs)
    except NotEnoughSpace as reason:
        note(work, "aborted", why=str(reason))
    finally:
        programs.stop_all()
    report(work)


def chosen_faults(options):
    if options.no_faults:
        return []
    if options.only:
        chosen = [globals()[name.strip().replace(" ", "_")] for name in options.only.split(",")]
        return [(0.2 + 0.6 * n / len(chosen), fault) for n, fault in enumerate(chosen)]
    return FAULTS_ON_ONE_DISK if options.everything_on_the_disk else FAULTS


def finish(p):
    """What the tasks say about the state in which all this has left the installation."""
    for type_ in ("repository.cleanup", "docker.gc", "blobstore.compact", "blobstore.check"):
        task = next(t for t in admin("GET", "/api/v1/tasks") if t["type"] == type_)
        while task["currentState"] != "WAITING":
            time.sleep(1)
            task = admin("GET", f"/api/v1/tasks/{task['id']}")
        try:
            admin("POST", f"/api/v1/tasks/{task['id']}/run")
        except urllib.error.HTTPError as error:
            note(p.work, "task", type=type_, error=str(error))
            continue
        time.sleep(0.5)
        while (task := admin("GET", f"/api/v1/tasks/{task['id']}"))["currentState"] != "WAITING":
            time.sleep(0.5)
        note(p.work, "task", type=type_, result=task["lastRunResult"], message=task["message"])
    missing = admin("GET", "/api/v1/admin/missing-blobs", timeout=120)
    note(p.work, "missing content", count=len(missing["items"]), checked=missing["checked"], examples=missing["items"][:3])
    for check in admin("GET", "/api/v1/admin/blob-store-checks"):
        report_ = check["report"] or {}
        if report_.get("blobs"):
            note(p.work, "blob store", name=check["blobStore"], waiting=check["waiting"]["blobs"], **{
                key: report_[key] for key in ("blobs", "orphanedBlobs", "assetsWithoutContent", "remainsRemoved", "foreignFiles")})
    note(p.work, "tasks", states={t["name"]: [t["lastRunResult"], t["nextRun"]] for t in admin("GET", "/api/v1/tasks")})
    temporary = os.path.join(p.disk if p.options.everything_on_the_disk else p.work, "tmp")
    note(p.work, "temporary files", count=sum(len(files) for _, _, files in os.walk(temporary)))
    if shutil.which("jcmd"):
        with open(os.path.join(p.work, "classes.txt"), "w", encoding="utf-8") as file:
            file.write("\n".join(p.output_of("jcmd", str(p.running["app"].pid), "GC.class_histogram").splitlines()[:60]))


# --- report ------------------------------------------------------------------------------------


def lines(work, name):
    try:
        with open(os.path.join(work, name), encoding="utf-8") as file:
            return [json.loads(line) for line in file]
    except FileNotFoundError:
        return []


def report(work):
    samples, load, events = lines(work, "samples.jsonl"), lines(work, "load.jsonl"), lines(work, "events.jsonl")
    begin, end = load[0]["at"], load[-1]["at"]
    disturbed, open_fault = [], None
    for event in events:
        if event["event"] == "begins":
            open_fault = event
        elif event["event"] == "ends" and open_fault:
            disturbed.append((open_fault["fault"], open_fault["at"], event["at"]))
    print(f"\n{(end - begin) / 60:.0f} minutes, "
          f"{sum(k['n'] for entry in load for k in entry['kinds'].values()):,} requests\n")

    parts = 5
    borders = [begin + (end - begin) * n / parts for n in range(parts + 1)]

    def table(title, rows):
        print(f"{title:<34}" + "".join(f"{(borders[n] - begin) / 60:>7.0f}-{(borders[n + 1] - begin) / 60:<4.0f}" for n in range(parts)) + "  minutes")
        for name, values in rows:
            print(f"  {name:<32}" + "".join(f"{'' if v is None else v:>12}" for v in values))
        print()

    def over_time(get, choose=statistics.median):
        row = []
        for n in range(parts):
            found = [v for s in samples if borders[n] <= s["at"] < borders[n + 1] and (v := get(s)) is not None]
            row.append(f"{choose(found):,.0f}" if found else None)
        return row

    table("Process and database", [
        ("heap after a collection, MB", over_time(lambda s: s.get("heapMb") if "tables" in s else None)),
        ("memory of the process, MB", over_time(lambda s: s.get("rssMb"))),
        ("non-heap, MB", over_time(lambda s: s.get("nonHeapMb"))),
        ("threads", over_time(lambda s: s.get("threads"))),
        ("open files and connections", over_time(lambda s: s.get("files"))),
        ("database connections", over_time(lambda s: s.get("databaseConnections"))),
        ("  in use at once, maximum", over_time(lambda s: s.get("connectionsActive"), max)),
        ("blobs on disk, MB", over_time(lambda s: s.get("diskMb"), lambda v: v[-1])),
        ("assets", over_time(lambda s: s.get("rows", {}).get("assets"), lambda v: v[-1])),
        ("components", over_time(lambda s: s.get("rows", {}).get("components"), lambda v: v[-1])),
        ("audit entries", over_time(lambda s: s.get("rows", {}).get("audit_log"), lambda v: v[-1])),
        ("load of the whole machine", over_time(lambda s: s.get("machineLoad"))),
        ("blobs waiting for deletion", over_time(lambda s: s.get("rows", {}).get("blob_deletions"), lambda v: v[-1])),
    ])

    names = sorted({name for s in samples for name in s.get("tables", {})})
    last = next(s for s in reversed(samples) if "tables" in s)["tables"]
    biggest = sorted(names, key=lambda name: -sum(last.get(name, [0, 0])[:2]))[:8]
    table("Tables and their indexes, KB", [
        (name, over_time(lambda s, name=name: sum(s["tables"][name][:2]) / 1000 if name in s.get("tables", {}) else None, lambda v: v[-1]))
        for name in biggest])

    def quiet(at):
        return not any(since - 10 <= at <= until + 90 for _, since, until in disturbed)

    kinds = sorted({kind for entry in load for kind in entry["kinds"]})
    rows = []
    for kind in kinds:
        row = []
        for n in range(parts):
            found = [e["kinds"][kind] for e in load if borders[n] <= e["at"] < borders[n + 1] and kind in e["kinds"] and quiet(e["at"])]
            row.append(f"{statistics.median(k['p50'] for k in found):.0f}/{statistics.median(k['p95'] for k in found):.0f}" if found else None)
        rows.append((kind, row))
    table("Response times, ms, p50/p95", rows)

    print("Errors while nothing was disturbed")
    calm = [(entry["at"], kind, k["errors"], entry["examples"]) for entry in load if quiet(entry["at"])
            for kind, k in entry["kinds"].items() if k.get("errors")]
    for at, kind, errors, examples in calm[:20]:
        print(f"  {(at - begin) / 60:6.1f} min  {kind}: {errors}  {[v for k, v in examples.items() if k.startswith(kind)][:1]}")
    print(f"  {len(calm)} in all\n" if calm else "  none\n")

    print(f"{'Disturbances':<24}{'at minute':>10}{'lasted':>9}{'failed requests':>17}{'last failure after its end':>29}")
    for index, (name, since, until) in enumerate(disturbed):
        following = disturbed[index + 1][1] if index + 1 < len(disturbed) else end
        failures = [(e["at"], sum(k["errors"].values())) for e in load if since <= e["at"] < following
                    for k in e["kinds"].values() if k.get("errors")]
        late = [at - until for at, _ in failures if at > until]
        print(f"  {name:<22}{(since - begin) / 60:>10.0f}{until - since:>8.0f}s{sum(n for _, n in failures):>17}"
              f"{f'{max(late):.0f}s' if late else '-':>29}")
    print()

    for event in events:
        if event["event"] in ("version", "stopped", "healthy again", "verified", "task", "missing content", "blob store", "tasks",
                              "temporary files", "left out", "aborted"):
            print(" ", event["event"] + ":", json.dumps({k: v for k, v in event.items() if k not in ("at", "event")}))
    problems = lines(work, "problems.jsonl")
    print(f"\nAnswers that are wrong at any time: {len(problems)}")
    for entry in problems[:20]:
        print(" ", json.dumps(entry))
    print(f"\nEverything is in {work}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    runs = commands.add_parser("run")
    runs.add_argument("jar")
    runs.add_argument("--minutes", type=float, default=130)
    runs.add_argument("--no-faults", action="store_true")
    runs.add_argument("--only", help='some of the disturbances, for example "disk full,restart"')
    runs.add_argument("--disk", help="a file system of its own of at most 1 GB; it is filled")
    runs.add_argument("--everything-on-the-disk", action="store_true",
                      help="the database and the temporary files as well, and only the disturbances of a full disk")
    runs.add_argument("--faketime", help="libfaketimeMT.so.1, for the disturbances of the clock (Linux)")
    runs.add_argument("--min-free-gb", type=float, default=15, help="end the run if less than that is free")
    runs.add_argument("--max-gb", type=float, default=3, help="end the run if it takes more than that")
    for command in (runs, commands.add_parser("report")):
        command.add_argument("--directory", default=os.path.join(HERE, "results"))
    options = parser.parse_args()
    signal.signal(signal.SIGTERM, lambda *_: sys.exit("Stopped"))
    run(options) if options.command == "run" else report(os.path.abspath(options.directory))


if __name__ == "__main__":
    main()
