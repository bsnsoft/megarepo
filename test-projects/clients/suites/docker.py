"""Docker itself, with both of its image stores."""

import json
import re
import time
from concurrent.futures import ThreadPoolExecutor

import artifacts
from servers import DOCUMENTED, documented, push_image
from suite import case, check, find, must
from suites.oci import RegistryClient

DOCKERFILE = "FROM scratch\nLABEL marker={marker}\nCOPY marker /marker\n"


class Docker(RegistryClient):
    """The image store of containerd, which new installations use since Docker 29."""

    name = "docker"
    job = "docker"
    images = ("docker", "buildkit")
    STORE = {"features": {"containerd-snapshotter": True}}

    KINDS = (*RegistryClient.KINDS, "silent")
    publishes_through_a_group = None  # below, with more
    LOGIN = 'docker login "$HOST" --username "$USER_NAME" --password-stdin >&2'

    # ── The common cases ─────────────────────────────────────────────────

    def create_repositories(self, server):
        super().create_repositories(server)
        self.pusher = self.accounts["pusher"]
        # An upstream that accepts connections and says nothing.
        once, hanging, silent = map(self.repository, ("once", "hanging", "silent"))
        server.proxy(hanging, "docker", f"http://{self.containers.prefix}-hanging:5000/")
        server.group(silent, "docker", [once, hanging], writable=once)

    def start_box(self):
        box = self.containers.run(self.name, self.world.images["docker"], "sh", "-c",
                                  'mkdir -p /etc/docker /work && echo "$DAEMON" > /etc/docker/daemon.json && '
                                  "exec dockerd-entrypoint.sh dockerd --host=unix:///var/run/docker.sock",
                                  options=("--privileged", "--entrypoint", ""),
                                  env={"SSL_CERT_FILE": "/ca.crt", "DOCKER_TLS_CERTDIR": "", "DAEMON": json.dumps(self.STORE)})
        box.write("/ca.crt", self.world.nginx.ca)
        box.wait_for(lambda: box.sh("docker version").ok, "the Docker daemon", 120)
        return box

    def find_version(self):
        return self.box.sh("docker version --format '{{.Server.Version}}'").output.strip()

    def build(self, reference, marker, more=""):
        path = self.directory({"Dockerfile": DOCKERFILE.format(marker=marker) + more, "marker": marker})
        must(self.box.sh('docker build --quiet --tag "$1" .', reference, cwd=path))
        return path

    def publish(self, server, repository, account, name, version, marker):
        reference = self.reference(server, repository, name, version)
        path = self.build(reference, marker)
        return self.run_as(account, server, repository, 'docker push "$1"', reference, cwd=path)

    def fetch(self, server, repository, account, name, version):
        reference = self.reference(server, repository, name, version)
        self.box.sh("docker images -aq | sort -u | xargs -r docker rmi --force")
        result = self.run_as(account, server, repository, 'docker pull "$1"', reference, cwd=self.directory())
        return result, self.marker_in(reference) if result.ok else None

    def marker_in(self, reference, file="marker"):
        """From the file system of the image, so that the layer has to be right and not only the manifest."""
        return must(self.box.sh('c=$(docker create "$1" /none) && docker cp "$c:/$2" - | tar -xO && docker rm "$c" >/dev/null',
                                reference, file)).output.strip()

    # ── What is special about images ─────────────────────────────────────

    def push(self, reference, account=None, server=None, repository=None, **options):
        return self.run_as(account or self.pusher, server or self.closed, repository or self.repository("once"),
                           'docker push "$1"', reference, cwd=self.directory(), **options)

    def pull(self, reference, repository, *arguments, **options):
        return self.run_as(self.pusher, self.closed, repository, 'docker pull "$@"', *arguments, reference,
                           cwd=self.directory(), **options)

    def forget(self, *references):
        """Removes images, so that a pull has to download them."""
        self.box.sh('docker rmi --force "$@"; docker builder prune --all --force', *references)

    def ask(self, method, path, repository="once", **options):
        """Asks MegaRepo directly, as administrator."""
        return self.closed.send(method, f"/repository/{self.repository(repository)}/v2/{path}", **options)

    @case("multi", "an image for several platforms, with provenance")
    def pushes_several_platforms(self):
        repository = self.repository("once")
        reference = self.reference(self.closed, repository, "platforms", "1.0")
        path = self.directory({
            "Dockerfile": "FROM scratch\nARG TARGETARCH\nCOPY $TARGETARCH /marker\n",
            "amd64": "for amd64", "arm64": "for arm64", "buildkitd.toml": self.buildkit_configuration(repository)})
        must(self.box.sh("docker load", stdin=self.world.saved_image("buildkit"), timeout=300))
        result = self.run_as(self.pusher, self.closed, repository, """
            docker buildx create --name builder --driver docker-container --driver-opt network=host \
                --driver-opt image=$3 --buildkitd-config buildkitd.toml --use &&
            docker buildx build --platform linux/amd64,linux/arm64 --provenance=mode=max --sbom=false \
                --cache-to "type=registry,ref=$2,mode=max" --tag "$1" --push . &&
            docker buildx build --platform linux/amd64,linux/arm64 --cache-from "type=registry,ref=$2" \
                --no-cache-filter none --tag "$1" . 2>&1 | tee second.log && grep -q CACHED second.log""",
                             reference, reference.replace(":1.0", ":cache"),
                             f"{self.containers.prefix}-buildkit:tests", cwd=path, timeout=300)
        check(result.ok, "Building and pushing for several platforms failed", result)
        for platform in ("amd64", "arm64"):
            self.forget(reference)
            pulled = self.pull(reference, repository, "--platform", f"linux/{platform}")
            check(pulled.ok, f"Pulling for {platform} failed", pulled)
            found = must(self.box.sh('c=$(docker create --platform "$2" "$1" /none) && docker cp "$c:/marker" - | tar -xO '
                                     '&& docker rm "$c" >/dev/null', reference, f"linux/{platform}")).output.strip()
            check(found == f"for {platform}", f"Got '{found}' for {platform}", pulled)
        _, _, index = self.ask("GET", "team/platforms/manifests/1.0")
        kinds = [entry["platform"]["architecture"] for entry in json.loads(index)["manifests"]]
        check(kinds.count("unknown") == 2, f"The provenance is missing, the index has {kinds}")

    def buildkit_configuration(self, repository):
        return f'[registry."{self.host(self.closed, repository)}"]\n  ca = ["/ca.crt"]\n'

    @case("shared", "layers that are there already are not uploaded again")
    def shares_layers(self):
        repository = self.repository("again")
        base, first, second = (self.reference(self.closed, repository, name, "1.0")
                               for name in ("base", "first", "second"))
        self.build(base, "base", "COPY marker /large\n")
        self.build(first, "first", "")
        path = self.directory({"Dockerfile": f"FROM {base}\nCOPY mine /mine\n", "mine": "second"})
        must(self.box.sh('docker build --quiet --tag "$1" .', second, cwd=path))
        for reference in (base, second):
            result = self.push(reference, repository=repository)
            check(result.ok, f"Pushing {reference} failed", result)
        check(result.line("mounted from|already exists|layer already"), "The layers of the base were uploaded again", result)
        self.forget(base, second)
        pulled = self.pull(second, repository)
        check(pulled.ok, "Pulling the image that shares layers failed", pulled)
        check(self.marker_in(second, "mine") == "second" and self.marker_in(second) == "base", "Wrong content", pulled)

    def large_image(self, name, megabytes):
        reference = self.reference(self.closed, self.repository("once"), name, "1.0")
        path = self.directory({"Dockerfile": "FROM scratch\nCOPY large /large\n"})
        checksum = must(self.box.sh('dd if=/dev/urandom of=large bs=1M count="$1" 2>/dev/null && sha256sum large | cut -c1-64',
                                    megabytes, cwd=path)).output.strip()
        must(self.box.sh('docker build --quiet --tag "$1" . && rm large', reference, cwd=path, timeout=600))
        return reference, checksum

    def checksum_in(self, reference):
        return must(self.box.sh('c=$(docker create "$1" /none) && docker cp "$c:/large" - | tar -xO | sha256sum | cut -c1-64 '
                                '&& docker rm "$c" >/dev/null', reference, timeout=600)).output.strip()

    @case("large", "a large layer")
    def pushes_a_large_layer(self):
        """More than fits into the memory that MegaRepo has here, when it is thorough."""
        reference, checksum = self.large_image("large", 1000 if self.world.options.thorough else 200)
        result = self.push(reference, timeout=900)
        check(result.ok, "Pushing a large layer failed", result)
        self.forget(reference)
        pulled = self.pull(reference, self.repository("once"), timeout=900)
        check(pulled.ok, "Pulling a large layer failed", pulled)
        check(self.checksum_in(reference) == checksum, "The large layer has another content now", pulled)

    @case("abort", "a push and a pull that were interrupted")
    def continues_after_an_interruption(self):
        """
        Over a slow line. A push that somebody aborts and starts again, and a push and a pull that
        lose the connection for a moment.
        """
        repository = self.repository("once")
        host = self.host(self.closed, repository)

        def slowly(reference):
            slow = reference.replace(host, host + ":9443")
            must(self.box.sh('docker tag "$1" "$2"', reference, slow))
            return slow

        first, _ = self.large_image("aborted", 150)
        slow = slowly(first)
        path = self.directory()
        self.run_as(self.pusher, self.closed, repository, """
            echo "$PASSWORD" | docker login "$HOST:9443" --username "$USER_NAME" --password-stdin
            docker push "$1" > push.log 2>&1 & echo $! > pid""", slow, cwd=path)
        self.wait_for_upload()
        must(self.box.sh('kill -INT "$(cat pid)"', cwd=path))
        time.sleep(1)
        status, _, _ = self.ask("GET", "team/aborted/manifests/1.0")
        check(status == 404, f"The manifest is there although the push was aborted ({status})")
        result = self.push(first, timeout=300)
        check(result.ok, "The push after an aborted one failed", result)

        second, checksum = self.large_image("disconnected", 150)
        slow = slowly(second)
        login = self.run_as(self.pusher, self.closed, repository, """
            echo "$PASSWORD" | docker login "$HOST:9443" --username "$USER_NAME" --password-stdin""", cwd=path)
        check(login.ok, "Logging in at another port failed", login)
        push = self.interrupted("push", slow, path, self.wait_for_upload)
        note = "the push went on by itself" if push.ok else "the push had to be repeated"
        if not push.ok:
            again = self.push(second, timeout=300)
            check(again.ok, "The push after a lost connection failed", push, again)
        self.forget(slow, second)
        pull = self.interrupted("pull", slow, path, lambda: time.sleep(2))
        note += ", the pull went on by itself" if pull.ok else ", the pull had to be repeated"
        if not pull.ok:
            again = self.pull(second, repository, timeout=300)
            check(again.ok, "The pull after a lost connection failed", pull, again)
        check(self.checksum_in(slow if pull.ok else second) == checksum, "What was transferred is broken", push, pull)
        return note

    def interrupted(self, command, reference, path, wait):
        """Takes the client off the network in the middle, for a few seconds."""
        with ThreadPoolExecutor(1) as pool:
            running = pool.submit(self.box.sh, f'docker {command} "$1"', reference, cwd=path, timeout=300,
                                  env={"HOME": path + "/home"})
            wait()
            self.containers.docker("network", "disconnect", self.containers.network, self.box.name)
            time.sleep(3)
            self.containers.docker("network", "connect", self.containers.network, self.box.name)
            return running.result()

    def wait_for_upload(self):
        """Until some of a layer has arrived."""
        must(self.closed.container.sh("i=0; until find /tmp -name 'docker-upload-*' -size +2000k | grep -q .; do "
                                      "sleep 0.1; i=$((i+1)); [ $i -lt 600 ] || exit 1; done", timeout=120))

    @case("through", "pushing through a group whose upstream is down")
    def pushes_through_a_group(self):
        lines = []
        for group in ("all", "dead", "silent"):
            repository = self.repository(group)
            reference = self.reference(self.closed, repository, f"through-{group}", "1.0")
            self.build(reference, group)
            start = time.monotonic()
            result = self.push(reference, repository=repository, timeout=300)
            check(result.ok, f"Pushing through the group '{group}' failed", result)
            lines.append(f"{group}: {time.monotonic() - start:.0f} s")
            self.forget(reference)
            pulled = self.pull(reference, repository)
            check(pulled.ok and self.marker_in(reference) == group, f"Pulling from the group '{group}' failed", pulled)
            status, _, _ = self.ask("GET", f"team/through-{group}/manifests/1.0")
            check(status == 200, f"The image is not in the writable member ({status})")
            missing = self.pull(reference.replace(":1.0", ":2.0"), repository)
            # Docker waits 30 seconds, as long as MegaRepo waits for the upstream.
            expected = {"all": "not found|manifest unknown", "dead": "could not be asked|502",
                        "silent": "could not be asked|502|timeout awaiting"}[group]
            check(not missing.ok, "Pulled a tag that does not exist", missing)
            check(missing.line(expected), f"A tag that does not exist, from '{group}': expected /{expected}/", missing)
        return ", ".join(lines)

    @case("delete", "deleting a tag")
    def deletes_a_tag(self):
        repository = self.repository("again")
        first = self.reference(self.closed, repository, "deleted", "1.0")
        self.build(first, "deleted")
        must(self.box.sh('docker tag "$1" "$2"', first, first.replace(":1.0", ":2.0")))
        for reference in (first, first.replace(":1.0", ":2.0")):
            must(self.push(reference, repository=repository))
        _, headers, _ = self.ask("GET", "team/deleted/manifests/1.0", "again")
        digest = headers["Docker-Content-Digest"]
        status, _, _ = self.ask("DELETE", "team/deleted/manifests/1.0", "again")
        check(status == 202, f"Deleting the tag answered {status}")
        self.forget(first, first.replace(":1.0", ":2.0"))
        gone = self.pull(first, repository)
        check(not gone.ok and gone.line("not found|manifest unknown"), "The deleted tag can still be pulled", gone)
        for reference in (first.replace(":1.0", ":2.0"), first.replace(":1.0", "@" + digest)):
            pulled = self.pull(reference, repository)
            check(pulled.ok, f"{reference} went away with another tag", pulled)

    @case("parallel", "pulling and pushing at the same time")
    def pushes_and_pulls_in_parallel(self):
        """Eight images that share a layer, all at once, and pulls of them while others are pushed."""
        repository = self.repository("again")
        references = [self.reference(self.closed, repository, f"parallel-{number}", "1.0") for number in range(8)]
        for number, reference in enumerate(references):
            path = self.directory({"Dockerfile": "FROM scratch\nCOPY shared /shared\nCOPY mine /marker\n",
                                   "shared": "shared" * 100000, "mine": str(number)})
            must(self.box.sh('docker build --quiet --tag "$1" .', reference, cwd=path))

        def there_and_back(number):
            pushed = self.push(references[number], repository=repository)
            check(pushed.ok, f"Push {number} failed", pushed)
            pulled = self.pull(references[number], repository)
            check(pulled.ok, f"Pull {number} failed", pulled)

        with ThreadPoolExecutor(len(references)) as pool:
            list(pool.map(there_and_back, range(len(references))))
        self.forget(*references)
        with ThreadPoolExecutor(len(references)) as pool:
            for number, pulled in enumerate(pool.map(lambda reference: self.pull(reference, repository), references)):
                check(pulled.ok, f"Pull {number} failed", pulled)
        for number, reference in enumerate(references):
            check(self.marker_in(reference) == str(number), f"Image {number} has the content of another one")

    @case("used", "a pull counts as a use, also of an image that is there")
    def counts_a_pull_as_a_use(self):
        """
        Cleanup policies delete what nobody has downloaded for some time. Docker only looks at the tag
        if it has the image already, so that has to count.
        """
        repository = self.repository("again")
        reference = self.reference(self.closed, repository, "used", "1.0")
        self.build(reference, "used")
        must(self.push(reference, repository=repository))
        tag = "v2/team/used/manifests/1.0"
        check(self.last_uses("used")[tag] is None, "The push counts as a download")
        pulled = self.pull(reference, repository)
        check(pulled.ok and pulled.line("up to date"), "The pull did something else than look at the tag", pulled)
        check(self.last_uses("used")[tag], f"The pull does not count: {self.last_uses('used')}", pulled)

    def last_uses(self, name):
        _, _, answer = self.closed.send("GET", f"/api/v1/components?repository={self.repository('again')}")
        return {asset["path"]: asset.get("lastDownloaded")
                for component in json.loads(answer)["items"] for asset in component["assets"]
                if f"/{name}/manifests/" in asset["path"]}

    # ── Copied lines ─────────────────────────────────────────────────────

    def paste(self, script, home, password=None, **options):
        """
        Runs lines as somebody would who has copied them. `docker login` asks for the password at the
        terminal; here it is told to read it from standard input.
        """
        script = re.sub(r"^docker login (.*)$", r'printf %s "$PASSWORD" | docker login \1 --password-stdin',
                        script, flags=re.MULTILINE)
        return self.box.sh("set -e\n" + script, cwd=home, **options,
                           env={"HOME": home, "PASSWORD": password or self.publisher.password})

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        """At the address of the instance itself, which has the group docker-public behind /v2/."""
        self.prepare_the_group()
        origin, home = self.open.url_inside, self.directory()
        account = self.open.deployer
        behind = {"name": "docker-public", "pullsFrom": ["docker-public", "docker-hosted"], "pushesTo": "docker-hosted"}

        def lines(kind, name, type, **more):
            shown = self.world.ui_lines(kind, origin, account.name, {
                "name": name, "format": "docker", "type": type, "members": []}, docker=behind, **more)["docker"]
            return find(shown, "Log in once") + "\n" + find(shown, "Terminal").replace("IMAGE:TAG", "team/pasted:1.0")

        must(self.box.sh('docker build --quiet --tag team/pasted:1.0 .', cwd=self.build("unused:1", "pasted")))
        for kind, name, type in (("publish", "docker-hosted", "hosted"), ("install", "docker-public", "group")):
            result = self.paste(lines(kind, name, type), home, account.password)
            check(result.ok, f"The lines of the web UI for '{kind}' failed", result)
        result = self.paste(lines("component", "docker-hosted", "hosted", coordinates="team|pasted|1.0"), home, account.password)
        check(result.ok, "The lines of the web UI for an image failed", result)

    @case("docs", "the guides for nginx, for one address, for TLS and for migrating")
    def accepts_the_documentation(self):
        self.prepare_the_group()
        home, password = self.directory(), self.open.deployer.password
        for name in ("alpine", "team/app"):
            self.build(f"{DOCUMENTED}/{name}:1.0", name)
        must(self.box.sh(f"docker tag {DOCUMENTED}/alpine:1.0 alpine; docker tag {DOCUMENTED}/alpine:1.0 myimage:latest"))
        push_image(self.upstreams.http["docker"], "library/alpine", "latest", artifacts.Image("from upstream"))
        blocks = {
            "nginx": documented("docs/nginx-docker-proxy.md", "Verifying the Setup", "bash").replace("docker pull alpine\n", ""),
            "one address": documented("docs/admin-guide.md", "One address for all images", "bash"),
            "TLS": documented("docs/tls-setup.md", "Verifying the Setup", "bash").replace("docker pull alpine\n", ""),
            "migrating": documented("docs/migration-from-nexus.md", "5.5 Docker", "bash", 0)
                         + documented("docs/migration-from-nexus.md", "5.5 Docker", "bash", 1)
                         + documented("docs/migration-from-nexus.md", "Docker", "bash")}
        for name, block in blocks.items():
            # The image of Docker has no curl.
            block = re.sub(r"^curl (-k )?(\S+)$", r"wget -q -O /dev/null --no-check-certificate \2", block, flags=re.MULTILINE)
            block = re.sub(r"^(docker login \S+)$", rf"\1 -u {self.open.deployer.name}", block, flags=re.MULTILINE)
            result = self.paste(block, home, password)
            check(result.ok, f"The lines in the guide for '{name}' failed", result)

    def prepare_the_group(self):
        """Step 1 of "One address for all images" in the admin guide; step 2 is a setting of the instance."""
        _, answer = self.open.must("GET", "/api/v1/repositories/docker-public")
        attributes = json.loads(answer)["attributes"]
        attributes["group"]["writableMember"] = "docker-hosted"
        self.open.must("PUT", "/api/v1/repositories/docker-public", {"online": True, "attributes": attributes})


class DockerOverlay2(Docker):
    """The image store of older installations. Docker 29 keeps it when it is upgraded."""

    accepts_the_documentation = None

    name = "docker-overlay2"
    STORE = {"features": {"containerd-snapshotter": False}, "storage-driver": "overlay2"}
