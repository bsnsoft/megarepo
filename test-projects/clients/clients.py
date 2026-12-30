#!/usr/bin/env python3
"""
Uses MegaRepo with the real tools: docker, podman, helm, npm, Maven, pip, dotnet and others.

    ./clients.py --image bsnsoft/megarepo:0.12.0          everything
    ./clients.py --image ... --only npm,yarn4             some of the tools
    ./clients.py --image ... --job docker                 what one job of the CI runs
    ./clients.py --list                                   which there are

Needs Docker, Python 3.9 and openssl. See README.md.
"""

import argparse
import importlib
import json
import os
import pkgutil
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import suites
from containers import Containers, on_ci, pinned_images
from servers import HERE, ROOT, MegaRepo, Nginx, Upstreams
from suite import COLUMNS, Suite, strip_colors


def all_suites():
    found = []
    for module in pkgutil.iter_modules(suites.__path__):
        for member in vars(importlib.import_module(f"suites.{module.name}")).values():
            if isinstance(member, type) and issubclass(member, Suite) and member.name and member not in found:
                found.append(member)
    return found


class World:
    """Everything the suites share."""

    def __init__(self, options, chosen):
        self.options = options
        self.containers = Containers(options.prefix)
        self.images = pinned_images(os.path.join(HERE, "Dockerfile"))
        self.suites = [suite(self) for suite in chosen]
        self.formats = {suite.format for suite in self.suites if suite.format}
        self.instances = {}
        self.saved = {}
        self.node = None
        self.lock = threading.Lock()
        with open(os.path.join(HERE, "package.json"), encoding="utf-8") as file:
            self.npm_tools = json.load(file)["dependencies"]

    def start(self):
        upstreams = {"docker": "registry", "npm": "verdaccio", "pypi": "pypiserver", "nuget": "bagetter"}
        needed = {"postgres", "nginx", "busybox", "node", *(upstreams[format] for format in self.formats if format in upstreams)}
        if not self.options.sparing:
            needed.update(image for suite in self.suites for image in suite.images)
        self.shared_images = {self.images[name] for name in needed}
        with ThreadPoolExecutor(4) as pool:
            list(pool.map(self.containers.pull, sorted(self.shared_images)))
        self.containers.create_network()
        database = self.containers.run("db", self.images["postgres"], env={
            "POSTGRES_DB": "open", "POSTGRES_USER": "megarepo", "POSTGRES_PASSWORD": "megarepo"},
            options=("--tmpfs", "/var/lib/postgresql/data"))
        self.upstreams = Upstreams(self.containers, self.images, self.formats)
        database.wait_for(lambda: database.sh("pg_isready -h 127.0.0.1 -U megarepo -d open").ok, "PostgreSQL")
        database.sh("createdb -U megarepo closed")
        networks = self.containers.subnets()
        self.instances = {
            "open": MegaRepo(self.containers, "open", self.options.image, database.name, networks, True,
                             {"MEGAREPO_DOCKER_DEFAULT_REPOSITORY": "docker-public"}),
            "closed": MegaRepo(self.containers, "closed", self.options.image, database.name, networks, False, {})}
        registries = {host: target for suite in self.suites for host, target in suite.registries().items()}
        self.nginx = Nginx(self.containers, self.images["nginx"], registries)
        with ThreadPoolExecutor() as pool:
            list(pool.map(lambda instance: instance.wait(), self.instances.values()))
        self.upstreams.wait()
        self.instances["open"].prepare_for_the_guides(self.upstreams)

    def ui_lines(self, kind, origin, username, repository, coordinates=None, assets=(), docker=None):
        """
        What the web UI shows for a repository: a list of snippets for each tool, by title.

        @param kind: "install" and "publish" for the repository, "component" for something in it
        @param repository: its name, format and type; for a group also the members
        """
        with self.lock:
            if not self.node:
                self.node = self.containers.run_idle("ui-lines", self.images["node"])
                sources = os.path.join(ROOT, "app/megarepo-web-ui/frontend/src")
                self.containers.docker("cp", sources, f"{self.node.name}:/src")
                self.containers.docker("cp", os.path.join(HERE, "ui_lines.mjs"), f"{self.node.name}:/ui_lines.mjs")
        result = self.node.sh('node --no-warnings /ui_lines.mjs "$1"', json.dumps({
            "kind": kind, "repo": repository, "coordinates": coordinates, "assets": list(assets),
            "context": {"origin": origin, "username": username, "docker": docker}}))
        if not result.ok:
            raise RuntimeError(str(result))
        return {guide["id"]: {**{snippet["title"]: snippet["code"] for snippet in guide["snippets"]},
                              "note": guide.get("note", "")} for guide in json.loads(result.output)}

    def saved_image(self, name):
        """An image as an archive for `docker load`, there called <prefix>-<name>:tests."""
        reference = f"{self.options.prefix}-{name}:tests"
        with self.lock:
            if name not in self.saved:
                self.containers.docker("tag", self.containers.local_name(self.images[name]), reference)
                self.saved[name] = subprocess.run(["docker", "save", reference], stdout=subprocess.PIPE, check=True).stdout
                self.containers.docker("rmi", reference)
            return self.saved[name]

    def download(self, name, container, script):
        """
        A tar file with things from the internet that a test needs besides its image. `script` runs in
        `container` and writes it to standard output. It is kept in the cache directory, so that most
        runs of the CI ask nobody, and is tried several times.
        """
        path = os.path.join(self.options.cache, f"{name}-{container.sh('uname -m').output.strip()}.tar")
        if not os.path.exists(path):
            os.makedirs(self.options.cache, exist_ok=True)
            for attempt in range(5):
                time.sleep(10 * attempt)
                with open(path + ".part", "wb") as file:
                    code = subprocess.run(["docker", "exec", container.name, "sh", "-ec", script], stdout=file,
                                          stdin=subprocess.DEVNULL, check=False, timeout=900).returncode
                if code == 0:
                    break
                print(f"Downloading {name} failed, trying again", flush=True)
            else:
                raise RuntimeError(f"Could not download {name}")
            os.replace(path + ".part", path)
        with open(path, "rb") as file:
            return file.read()


class Report:

    def __init__(self):
        self.lock = threading.Lock()
        self.outcomes = []
        self.versions = {}

    def add(self, suite, outcome):
        with self.lock:
            self.versions[suite.name] = suite.version
            self.outcomes.append(outcome)
            note = strip_colors(outcome.note or "")
            if outcome.status == "FAIL":
                print(f"FAIL  {outcome.suite}: {outcome.title}  ({outcome.seconds:.1f} s)")
                print("      " + note.replace("\n", "\n      "), flush=True)
                if on_ci():
                    # Can be read by everybody, unlike the log, see ci.yml.
                    text = note.splitlines()[0] if not note.startswith("Traceback") else note.splitlines()[-1]
                    print(f"::error::{outcome.suite}: {outcome.title} — {text}", flush=True)
            else:
                print(f"{outcome.status:5} {outcome.suite}: {outcome.title}  ({outcome.seconds:.1f} s)"
                      + (f"\n      > {note}" if note else ""), flush=True)

    @property
    def failed(self):
        return [outcome for outcome in self.outcomes if outcome.status == "FAIL"]

    def markdown(self):
        names = list(dict.fromkeys(outcome.suite for outcome in self.outcomes))
        columns = [column for column in COLUMNS if any(outcome.column == column for outcome in self.outcomes)]
        lines = ["| | " + " | ".join(COLUMNS[column] for column in columns) + " |",
                 "|---|" + "---|" * len(columns)]
        other = []
        for name in names:
            cells = []
            of_suite = [outcome for outcome in self.outcomes if outcome.suite == name]
            for column in columns:
                states = [outcome.status for outcome in of_suite if outcome.column == column]
                cells.append("" if not states else "**FAIL**" if "FAIL" in states else states[0])
            lines.append(f"| {name} {self.versions.get(name, '')} | " + " | ".join(cells) + " |")
            other += [f"| {name} | {outcome.title} | {'**FAIL**' if outcome.status == 'FAIL' else outcome.status} |"
                      for outcome in of_suite if outcome.column not in COLUMNS]
        if other:
            lines += ["", "| | More cases | |", "|---|---|---|", *other]
        return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--image", help="the image of MegaRepo to test")
    parser.add_argument("--only", help="names of tools, separated by commas")
    parser.add_argument("--job", help="the tools of one job of the CI")
    parser.add_argument("--case", help="only cases of this name or column; some need others before them")
    parser.add_argument("--list", action="store_true", help="lists tools and jobs")
    parser.add_argument("--thorough", action="store_true", help="also what takes long; the CI does it once a week")
    parser.add_argument("--sparing", action="store_true",
                        help="one tool after the other, and its image only for that time: takes longer, needs less disk")
    parser.add_argument("--keep", action="store_true", help="leaves the containers for a closer look")
    parser.add_argument("--record", metavar="FILE", help="writes down every request the clients have sent")
    parser.add_argument("--report", metavar="FILE", help="writes the table as Markdown")
    parser.add_argument("--cache", metavar="DIRECTORY", default=os.path.join(HERE, ".cache"),
                        help="where downloads are kept for the next run")
    parser.add_argument("--prefix", default="megarepo-clients", help="for the names of the containers")
    options = parser.parse_args()

    chosen = all_suites()
    if options.list:
        for suite in chosen:
            print(f"{suite.job or '':10} {suite.name}")
        return 0
    if options.only:
        names = options.only.split(",")
        unknown = set(names) - {suite.name for suite in chosen}
        if unknown:
            parser.error(f"unknown: {', '.join(sorted(unknown))}. See --list")
        chosen = [suite for suite in chosen if suite.name in names]
    elif not options.thorough:
        chosen = [suite for suite in chosen if not suite.weekly]
    if options.job:
        chosen = [suite for suite in chosen if suite.job == options.job]
        if not chosen:
            parser.error(f"no tool belongs to the job {options.job}. See --list")
    if not options.image:
        parser.error("--image is missing")

    start = time.monotonic()
    world = World(options, chosen)
    report = Report()
    try:
        world.start()
        print(f"MegaRepo is up after {time.monotonic() - start:.0f} s", flush=True)

        def run(suite):
            images = [world.images[name] for name in suite.images]
            if options.sparing:
                for image in images:
                    world.containers.pull(image)
            for outcome in suite.run(options.case):
                report.add(suite, outcome)
            if options.sparing and not options.keep:
                suite.tear_down()
                later = {world.images[name] for other in world.suites[world.suites.index(suite) + 1:] for name in other.images}
                world.containers.remove_images(set(images) - later - world.shared_images)

        with ThreadPoolExecutor(1 if options.sparing else len(world.suites)) as pool:
            list(pool.map(run, world.suites))
        if report.failed:
            print_what_the_servers_say(world)
    finally:
        if options.record and world.instances:
            with open(options.record, "w", encoding="utf-8") as file:
                for name, instance in world.instances.items():
                    for request in instance.requests():
                        file.write(json.dumps({"instance": name, **request}) + "\n")
        if not options.keep:
            world.containers.remove_all()
    table = report.markdown()
    print("\n" + table)
    if options.report:
        with open(options.report, "a", encoding="utf-8") as file:
            file.write(table + "\n")
    print(f"{len(report.outcomes)} cases, {len(report.failed)} failed, {time.monotonic() - start:.0f} s")
    return 1 if report.failed or not report.outcomes else 0


def print_what_the_servers_say(world):
    for name, instance in world.instances.items():
        lines = [line for line in instance.container.logs().splitlines() if not line.startswith("ACCESS|")]
        loud = [line for line in lines if " ERROR " in line or " WARN " in line]
        print(f"\n== Warnings and errors of the instance '{name}'\n" + "\n".join(loud[-60:]))


if __name__ == "__main__":
    sys.exit(main())
