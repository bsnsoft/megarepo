"""pip with twine, and uv."""

import os

import artifacts
from servers import HERE, PASSWORD, documented
from suite import PackageClient, case, check, find, must


class Pip(PackageClient):

    name = "pip"
    format = "pypi"
    job = "packages"
    images = ("python",)

    #: twine says "400 Bad Request" and how to get more, and prints the message with --verbose.
    #: pip has nothing to say about a refusal of the index without -vv.

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images["python"], env={
            "PIP_CERT": "/ca.crt", "REQUESTS_CA_BUNDLE": "/ca.crt", "PIP_NO_CACHE_DIR": "1", "PIP_NO_INPUT": "1",
            "PIP_DISABLE_PIP_VERSION_CHECK": "1", "PIP_ROOT_USER_ACTION": "ignore", "NO_COLOR": "1"})
        self.box.write("/ca.crt", self.world.nginx.ca)
        self.runs = 0
        self.install_twine(self.box)

    def install_twine(self, box):
        with open(os.path.join(HERE, "requirements.txt"), encoding="utf-8") as file:
            box.write("/tools/requirements.txt", file.read())
        box.unpack("/tools", self.world.download(
            "twine", box, "mkdir -p /tmp/twine && cd /tmp/twine && PIP_CERT= pip download --quiet "
                               "-r /tools/requirements.txt >&2 && tar -c *"))
        must(box.sh("PIP_CERT= pip install --quiet --no-index --find-links /tools -r /tools/requirements.txt"))

    def find_version(self):
        return self.box.sh("pip --version | cut -d' ' -f2; twine --version | sed -n 's/^twine version \\([0-9.]*\\).*/twine \\1/p'"
                           ).output.strip().replace("\n", ", ")

    SAYS_GUEST_MAY_NOT_PUBLISH = "Credential not found"

    def publish(self, server, repository, account, name, version, marker):
        self.runs += 1
        path = f"/work/{self.runs}/{artifacts.wheel_name(name, version)}"
        self.box.write(path, artifacts.wheel(name, version, marker))
        login = {"TWINE_USERNAME": account.name, "TWINE_PASSWORD": account.password} if account else {}
        return self.box.sh('twine upload --verbose --non-interactive --disable-progress-bar --repository-url "$1" "$2"',
                           server.repository(repository), path, env=login)

    def fetch(self, server, repository, account, name, version):
        self.runs += 1
        url = server.repository(repository) + "simple/"
        result = self.box.sh('pip install -vv --target "/work/$1" --index-url "$2" "$3"',
                             self.runs, account.in_url(url) if account else url, f"{name}=={version}")
        return result, self.marker(name) if result.ok else None

    def marker(self, name):
        module = name.replace("-", "_")
        return self.box.sh(f'PYTHONPATH="/work/$1" python -c "import {module}; print({module}.MARKER)"',
                           self.runs).output.strip()

    @case("plus", "a local version, with a plus sign")
    def accepts_a_local_version(self):
        """Which the clients write in the address in different ways. From hosted, proxy and group."""
        name, version = self.package("local"), "1.0+local.1"
        self.published(self.closed, "once", self.publisher, name, version, "ours")
        self.fetched(self.closed, "once", self.publisher, name, version, "ours")
        self.publish_upstream(self.package("local-upstream"), version, "upstream")
        self.fetched(self.closed, "all", self.publisher, self.package("local-upstream"), version, "upstream")

    def paste(self, script, files=(), environment=None, box=None):
        """Runs lines as somebody would who has copied them into a shell and into files."""
        self.runs += 1
        home = f"/work/{self.runs}"
        for name, content in dict(files).items():
            (box or self.box).write(f"{home}/{name}", content)
        return (box or self.box).sh(f"mkdir -p {home} && cd {home} && {script}", env={"HOME": home, **(environment or {})})

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        """The lines are asked for the password by twine, and for a login in the address by pip."""
        for number, origin in enumerate(self.origins(self.closed)):
            name, version = f"pip-pasted-{number}", "1.0.0"
            dist = {f"dist/{artifacts.wheel_name(name, version)}": artifacts.wheel(name, version, origin)}
            line = find(self.ui_lines("publish", origin, "once")["twine"], "Terminal")
            result = self.paste(line, dist, {"TWINE_PASSWORD": self.publisher.password})
            check(result.ok, "Publishing with the line of the web UI failed", result)

            def with_login(text):
                return text.replace("://", "://" + self.publisher.in_url("://")[3:])

            settings = find(self.ui_lines("install", origin, "all", "group")["pip"], "pip.conf")
            result = self.paste(f"pip install --target out {name}", {".config/pip/pip.conf": with_login(settings)})
            check(result.ok, "Installing with the pip.conf of the web UI failed", result)
            lines = self.ui_lines("component", origin, "all", "group", coordinates=f"|{name}|{version}")["pip"]
            result = self.paste(with_login(find(lines, "Terminal")) + " --target out")
            check(result.ok, "Installing with the line of the web UI failed", result)
            result = self.paste("pip install --target out -r requirements.txt",
                                {"requirements.txt": with_login(find(lines, "requirements.txt"))})
            check(result.ok, "Installing with the requirements.txt of the web UI failed", result)

    @case("docs", "README.md and the migration guide")
    def accepts_the_documentation(self):
        """The README is for localhost, the guide for http://megarepo.example.com:8080."""
        local = self.beside("python", env={"PIP_NO_CACHE_DIR": "1", "PIP_ROOT_USER_ACTION": "ignore"})
        self.install_twine(local)
        quoted = self.publisher.in_url("://").split(":")[2].split("@")[0]
        for box, name, file, pypirc, pip_conf in (
                (local, "readme-package", ".pip/pip.conf",
                 documented("README.md", "PyPI (pip)", "ini", 1).replace("<password>", PASSWORD),
                 documented("README.md", "PyPI (pip)", "ini", 0).replace("<password>", quoted)),
                (self.box, "guide-package", ".config/pip/pip.conf",
                 documented("docs/migration-from-nexus.md", "5.4 pip / PyPI (`pip.conf`)", "ini", 1),
                 documented("docs/migration-from-nexus.md", "5.4 pip / PyPI (`pip.conf`)", "ini", 0))):
            dist = {f"dist/{artifacts.wheel_name(name, '1.0.0')}": artifacts.wheel(name, "1.0.0", name)}
            result = self.paste(documented("README.md", "PyPI (pip)", "bash"), {".pypirc": pypirc, **dist}, box=box)
            check(result.ok, "Publishing with the .pypirc of the documentation failed", result)
            result = self.paste(f"pip install --target out {name}", {file: pip_conf}, box=box)
            check(result.ok, "Installing with the pip.conf of the documentation failed", result)
        self.publish_upstream("requests", "2.0.0", "upstream")
        lines = documented("docs/migration-from-nexus.md", "PyPI", "bash").split("\ntwine ")[0]
        result = self.paste(f"{lines} --target out", environment={"PIP_CONFIG_FILE": "/dev/null"})
        check(result.ok, "The line under 'Verification' in the migration guide failed", result)


class Uv(PackageClient):

    SAYS_GUEST_MAY_NOT_PUBLISH = "missing credentials"

    name = "uv"
    format = "pypi"
    job = "packages"
    images = ("uv",)

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images["uv"], env={
            "SSL_CERT_FILE": "/ca.crt", "UV_NO_CACHE": "1", "NO_COLOR": "1", "UV_KEYRING_PROVIDER": "disabled"})
        self.box.write("/ca.crt", self.world.nginx.ca)
        self.runs = 0

    def find_version(self):
        return self.box.sh("uv --version").output.split()[1]

    def publish(self, server, repository, account, name, version, marker):
        self.runs += 1
        path = f"/work/{self.runs}/{artifacts.wheel_name(name, version)}"
        self.box.write(path, artifacts.wheel(name, version, marker))
        login = {"UV_PUBLISH_USERNAME": account.name, "UV_PUBLISH_PASSWORD": account.password} if account else {}
        return self.box.sh('uv publish --publish-url "$1" "$2"', server.repository(repository), path, env=login)

    def fetch(self, server, repository, account, name, version):
        self.runs += 1
        url = server.repository(repository) + "simple/"
        result = self.box.sh('uv pip install --system --target "/work/$1" --index-url "$2" "$3"',
                             self.runs, account.in_url(url) if account else url, f"{name}=={version}")
        if not result.ok:
            return result, None
        module = name.replace("-", "_")
        return result, self.box.sh(f'PYTHONPATH="/work/$1" python3 -c "import {module}; print({module}.MARKER)"',
                                   self.runs).output.strip()

    @case("plus", "a local version, with a plus sign")
    def accepts_a_local_version(self):
        """Which the clients write in the address in different ways. From hosted, proxy and group."""
        name, version = self.package("local"), "1.0+local.1"
        self.published(self.closed, "once", self.publisher, name, version, "ours")
        self.fetched(self.closed, "once", self.publisher, name, version, "ours")
        self.publish_upstream(self.package("local-upstream"), version, "upstream")
        self.fetched(self.closed, "all", self.publisher, self.package("local-upstream"), version, "upstream")

    @case("lock", "a lock file with checksums, through a proxy")
    def locks(self):
        """`uv lock` takes the checksums from the index, `uv sync` compares the files with them."""
        name = self.package("locked")
        self.publish_upstream(name, "1.0.0", "locked")
        url = self.closed.repository(self.repository("all")) + "simple/"
        self.runs += 1
        path = f"/work/{self.runs}"
        self.box.write(f"{path}/pyproject.toml", f"""[project]
name = "consumer"
version = "1.0.0"
requires-python = ">=3.12"
dependencies = ["{name}"]

[[tool.uv.index]]
name = "megarepo"
url = "{url}"
default = true
""")
        login = {"UV_INDEX_MEGAREPO_USERNAME": self.publisher.name, "UV_INDEX_MEGAREPO_PASSWORD": self.publisher.password}
        result = self.box.sh("uv lock && uv sync --locked", cwd=path, env=login)
        check(result.ok, "Locking and synchronizing failed", result)
        lock = self.box.sh("cat uv.lock", cwd=path).output
        check('hash = "sha256:' in lock, "The lock file has no checksums", lock)
