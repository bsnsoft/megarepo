"""Clients of the Docker registry protocol other than Docker itself."""

import artifacts
from servers import DOMAIN, push_image
from suite import PackageClient, case, check, must


class RegistryClient(PackageClient):
    """
    A client that asks for /v2/ at the root of a host. Each repository has a host name of its own
    in nginx, the way docs/nginx-docker-proxy.md describes it.
    """

    #: The login is refused before anything large is sent. Large layers: see docker.py.
    says_why_for_a_large_package_too = None

    format = "docker"
    KINDS = ("once", "again", "other", "remote", "all", "dead")

    SAYS_NOT_LOGGED_IN = (r"\b401\b|unauthorized|authentication required|no basic auth credentials"
                          r"|basic credential not found|invalid username/password")
    SAYS_MAY_NOT_PUBLISH = r"permission '(add|read)'"
    SAYS_MAY_NOT_READ = r"permission 'read'"

    def registries(self):
        return {f"{self.repository(kind)}.{instance}.{DOMAIN}": (instance, self.repository(kind))
                for kind in self.KINDS for instance in ("open", "closed")}

    def create_repositories(self, server):
        super().create_repositories(server)
        once, refusing, dead = map(self.repository, ("once", "refusing", "dead"))
        server.proxy(refusing, "docker", f"http://{self.containers.prefix}-db:5000/")
        server.group(dead, "docker", [once, refusing], writable=once)
        self.accounts["pusher"] = server.account(f"{self.name}-pusher", "docker", {
            self.repository(kind): "browse read add edit delete" for kind in self.KINDS if kind != "other"})

    @case("through", "publishing through a group whose upstream is down")
    def publishes_through_a_group(self):
        """Every client asks in a way of its own what is there already, before it uploads."""
        name = self.package("through")
        self.published(self.closed, "dead", self.accounts["pusher"], name, "1.0.0", "through")
        self.fetched(self.closed, "once", self.publisher, name, "1.0.0", "through")
        self.fetched(self.closed, "dead", self.accounts["pusher"], name, "1.0.0", "through")

    def host(self, server, repository):
        return f"{repository}.{server.name}.{DOMAIN}"

    def reference(self, server, repository, name, version):
        return f"{self.host(server, repository)}/team/{name}:{version}"

    def publish_upstream(self, name, version, marker):
        super().publish_upstream(f"team/{name}", version, marker)

    def start(self):
        self.box = self.start_box()
        self.box.write("/ca.crt", self.world.nginx.ca)
        self.runs = 0

    def start_box(self):
        return self.containers.run_idle(self.name, self.world.images[self.images[0]],
                                        env={"SSL_CERT_FILE": "/ca.crt"})

    def directory(self, files=()):
        self.runs += 1
        path = f"/work/{self.runs}"
        self.box.sh('mkdir -p "$1"', path)
        for name, content in dict(files).items():
            self.box.write(f"{path}/{name}", content)
        return path

    #: How to log in: $HOST, $USER_NAME, and the password on standard input.
    LOGIN = None

    def run_as(self, account, server, repository, script, *arguments, cwd="/work", timeout=180):
        """
        Logs in and runs a script, with a configuration for this command only. If the login is
        refused, that is what the client has to say.
        """
        home = f"{cwd}/home"
        environment = {"HOME": home, "HOST": self.host(server, repository), **self.environment(home)}
        login = ""
        if "REGISTRY_AUTH_FILE" in environment:
            self.box.write(environment["REGISTRY_AUTH_FILE"], "{}")
        if account:
            environment.update(USER_NAME=account.name, PASSWORD=account.password)
            login = f'printf %s "$PASSWORD" | {self.LOGIN} && '
        return self.box.sh(f'mkdir -p "$HOME" && {login}{script}', *arguments, env=environment, cwd=cwd, timeout=timeout)

    def environment(self, home):
        return {}


class Helm4(RegistryClient):
    """`helm push` and `helm pull` of a chart, which is an OCI artifact and no image."""

    name = "helm4"
    job = "oci"
    images = ("helm4",)
    LOGIN = 'helm registry login "$HOST" --username "$USER_NAME" --password-stdin'

    def find_version(self):
        return self.box.sh("helm version --template '{{.Version}}'").output.strip()

    def publish_upstream(self, name, version, marker):
        chart = artifacts.chart(name, version, marker)
        config = f'{{"name":"{name}","version":"{version}","apiVersion":"v2"}}'.encode()
        push_image(self.upstreams.http["docker"], f"charts/{name}", version, artifacts.OciArtifact(
            "application/vnd.cncf.helm.config.v1+json", config,
            "application/vnd.cncf.helm.chart.content.v1.tar+gzip", chart))

    def publish(self, server, repository, account, name, version, marker):
        path = self.directory({f"{name}-{version}.tgz": artifacts.chart(name, version, marker)})
        return self.run_as(account, server, repository, 'helm push "$1" "oci://$HOST/charts"',
                           f"{name}-{version}.tgz", cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.directory()
        result = self.run_as(account, server, repository, 'helm pull "oci://$HOST/charts/$1" --version "$2"',
                             name, version, cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh("tar -xzOf *.tgz \"$1/Chart.yaml\" | sed -n 's/^description: //p'", name,
                                   cwd=path).output.strip()


    @case("plus", "a version with a plus sign")
    def pushes_a_version_with_a_plus_sign(self):
        """A tag cannot contain one, so Helm writes an underscore, and asks for that again."""
        name, version = self.package("plus"), "1.0.0+build.5"
        self.published(self.closed, "once", self.publisher, name, version, "plus")
        self.fetched(self.closed, "all", self.publisher, name, version, "plus")


class Helm3(Helm4):

    name = "helm3"
    images = ("helm3",)


class Crane(RegistryClient):

    name = "crane"
    job = "oci"
    images = ("crane",)
    LOGIN = 'crane auth login "$HOST" --username "$USER_NAME" --password-stdin'

    def start_box(self):
        return self.containers.run_idle(self.name, self.world.images["crane"], shell="/busybox/sh", env={
            "SSL_CERT_FILE": "/ca.crt", "PATH": "/busybox:/ko-app"})

    def find_version(self):
        return self.box.sh("crane version").output.strip()[:12]  # a commit

    def publish(self, server, repository, account, name, version, marker):
        path = self.directory()
        self.box.unpack(path + "/image", artifacts.Image(marker).archive("image"))
        return self.run_as(account, server, repository, 'crane push --index image "$1"',
                           self.reference(server, repository, name, version), cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.directory()
        result = self.run_as(account, server, repository, 'crane pull --format=oci "$1" image && crane export "$1" files.tar',
                             self.reference(server, repository, name, version), cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh("tar -xOf files.tar marker", cwd=path).output.strip()


    @case("lists", "listing, copying and deleting")
    def lists_copies_and_deletes(self):
        repository = self.repository("again")
        image = self.reference(self.closed, repository, "listed", "1.0")
        self.published(self.closed, "again", self.publisher, "listed", "1.0", "listed")
        result = self.run_as(self.accounts["pusher"], self.closed, repository, """
            set -e
            for tag in 1.1 1.2 1.3; do crane tag "$1" $tag; done
            crane copy "$1" "$HOST/team/copied:1.0"
            crane catalog "$HOST"
            crane delete "${1%:*}:1.2"
            crane ls "${1%:*}" """, image, cwd=self.directory())
        check(result.ok, "Listing, copying or deleting failed", result)
        lines = result.output.split()
        check("team/copied" in lines and "team/listed" in lines, "The catalog is not complete", result)
        check(lines[-3:] == ["1.0", "1.1", "1.3"], "The tags are not those that are left", result)


class Skopeo(RegistryClient):

    #: Where the account may not even read, the login is refused, and only with the status.
    SAYS_MAY_NOT_PUBLISH = RegistryClient.SAYS_MAY_NOT_PUBLISH + "|status: 403"
    SAYS_MAY_NOT_READ = RegistryClient.SAYS_MAY_NOT_READ + "|status: 403"

    name = "skopeo"
    job = "oci"
    images = ("skopeo",)
    LOGIN = 'skopeo login "$HOST" --username "$USER_NAME" --password-stdin'

    def environment(self, home):
        return {"REGISTRY_AUTH_FILE": home + "/auth.json"}

    def find_version(self):
        return self.box.sh("skopeo --version").output.split()[2]

    def publish(self, server, repository, account, name, version, marker):
        path = self.directory({"image.tar": artifacts.Image(marker).archive("image")})
        return self.run_as(account, server, repository, 'skopeo copy --all oci-archive:image.tar "docker://$1"',
                           self.reference(server, repository, name, version), cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.directory()
        result = self.run_as(account, server, repository,
                             'skopeo copy --all "docker://$1" oci:image && skopeo inspect "docker://$1" > inspected',
                             self.reference(server, repository, name, version), cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh("sed -n 's/.*\"marker\": \"\\(.*\\)\".*/\\1/p' inspected", cwd=path).output.strip()


    @case("lists", "listing tags, synchronizing and deleting an image")
    def lists_synchronizes_and_deletes(self):
        repository = self.repository("again")
        image = self.reference(self.closed, repository, "listed", "1.0")
        self.published(self.closed, "again", self.publisher, "listed", "1.0", "listed")
        result = self.run_as(self.accounts["pusher"], self.closed, repository, """
            set -e
            skopeo copy --all "docker://$1" "docker://${1%:*}:2.0"
            skopeo sync --all --src docker --dest dir "${1%:*}" synchronized
            skopeo list-tags "docker://${1%:*}"
            skopeo delete "docker://$1" """, image, cwd=self.directory())
        check(result.ok and '"2.0"' in result.output, "Listing, synchronizing or deleting failed", result)
        # It deletes the image, and with it all its tags.
        left = self.run_as(self.accounts["pusher"], self.closed, repository, 'skopeo inspect "docker://${1%:*}:2.0"', image,
                           cwd=self.directory())
        check(not left.ok and left.line("manifest unknown"), "The image is still there", left)


class Podman(RegistryClient):
    """Builds an image, pushes it, removes it and pulls it."""

    SAYS_MAY_NOT_PUBLISH = Skopeo.SAYS_MAY_NOT_PUBLISH
    SAYS_MAY_NOT_READ = Skopeo.SAYS_MAY_NOT_READ

    name = "podman"
    job = "oci"
    images = ("podman",)
    tool = "podman"
    LOGIN = 'podman login "$HOST" --username "$USER_NAME" --password-stdin'

    def environment(self, home):
        return {"REGISTRY_AUTH_FILE": home + "/auth.json", "HOME": "/root"}

    def start_box(self):
        return self.containers.run_idle(self.name, self.world.images[self.images[0]], env={"SSL_CERT_FILE": "/ca.crt"},
                                        options=("--privileged", "--user", "root", "--volume", "/var/lib/containers"))

    def find_version(self):
        return self.box.sh(f"{self.tool} --version").output.split()[2]

    def publish(self, server, repository, account, name, version, marker):
        path = self.directory({"Containerfile": "FROM scratch\nCOPY marker /marker\n", "marker": marker})
        return self.run_as(account, server, repository,
                           f'{self.tool} build --quiet --tag "$1" . && {self.tool} push "$1"',
                           self.reference(server, repository, name, version), cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.directory()
        reference = self.reference(server, repository, name, version)
        self.box.sh(f"{self.tool} rmi --all --force")
        result = self.run_as(account, server, repository, f'{self.tool} pull "$1"', reference, cwd=path)
        if not result.ok:
            return result, None
        return result, self.marker_in(reference)

    def marker_in(self, reference):
        return must(self.box.sh('c=$(podman create "$1" /none) && podman cp "$c:/marker" - | tar -xO && podman rm "$c" >/dev/null',
                                reference)).output.strip()


class Buildah(Podman):

    name = "buildah"
    images = ("buildah",)
    tool = "buildah"
    LOGIN = 'buildah login --username "$USER_NAME" --password-stdin "$HOST"'

    def marker_in(self, reference):
        return must(self.box.sh('c=$(buildah from "$1") && cat "$(buildah mount "$c")/marker" && buildah rm "$c" >/dev/null',
                                reference)).output.strip()


class Containerd(RegistryClient):
    """
    containerd without Docker around it, as Kubernetes uses it. `ctr` is its own command line. With
    --local, because the containerd that Docker brings along lacks the service for the other way.
    """

    name = "containerd"
    job = "oci"
    images = ("docker",)

    def start_box(self):
        """The one that Docker brings along."""
        box = self.containers.run(self.name, self.world.images["docker"], "dockerd", "--host=unix:///var/run/docker.sock",
                                  options=("--privileged",), env={
                                      "SSL_CERT_FILE": "/ca.crt", "DOCKER_TLS_CERTDIR": "",
                                      "CONTAINERD_ADDRESS": "/var/run/docker/containerd/containerd.sock"})
        box.write("/ca.crt", self.world.nginx.ca)
        box.wait_for(lambda: box.sh("ctr version").ok, "containerd", 60)
        return box

    def find_version(self):
        return self.box.sh("ctr version").output.split("Version:")[1].split()[0]

    def run_as(self, account, server, repository, script, *arguments, cwd="/work", timeout=180):
        login = f"{account.name}:{account.password}" if account else ""
        return self.box.sh(script, *arguments, env={"LOGIN": login}, cwd=cwd, timeout=timeout)

    def publish(self, server, repository, account, name, version, marker):
        reference = self.reference(server, repository, name, version)
        path = self.directory({"image.tar": artifacts.Image(marker).archive(reference)})
        return self.run_as(account, server, repository,
                           'ctr images import --local --all-platforms image.tar && ctr images push --local ${LOGIN:+--user "$LOGIN"} "$1"',
                           reference, cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.directory()
        reference = self.reference(server, repository, name, version)
        self.box.sh("ctr images ls -q | xargs -r ctr images rm --sync")
        result = self.run_as(account, server, repository,
                             'ctr images pull --local --all-platforms ${LOGIN:+--user "$LOGIN"} "$1"', reference, cwd=path)
        if not result.ok:
            return result, None
        return result, must(self.box.sh(
            'mkdir mounted && ctr images mount "$1" "$PWD/mounted" >/dev/null && cat mounted/marker && ctr images unmount --rm "$PWD/mounted" >/dev/null',
            reference, cwd=path)).output.strip()
