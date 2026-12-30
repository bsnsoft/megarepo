"""curl, for raw repositories and for uploads through the REST API."""

import artifacts
from servers import PASSWORD, documented
from suite import PackageClient, case, check, find


class Curl(PackageClient):

    name = "curl"
    format = "raw"
    job = "packages"
    images = ("nginx",)

    SAYS_NOT_LOGGED_IN = "needs a login|password is wrong"

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images["nginx"], env={"CURL_CA_BUNDLE": "/ca.crt"})
        self.box.write("/ca.crt", self.world.nginx.ca)
        self.runs = 0

    def find_version(self):
        return self.box.sh("curl --version").output.split()[1]

    def create_repositories(self, server):
        """The upstream is a directory of files, so there is no protocol a proxy could get wrong."""
        self.upstreams.url["raw"] = f"http://{self.containers.prefix}-nginx:8081/"
        super().create_repositories(server)

    def publish_upstream(self, name, version, marker):
        self.world.nginx.container.write(f"/files/{name}/{version}.txt", marker)

    def login(self, account):
        return f"--user '{account.name}:{account.password}'" if account else ""

    def publish(self, server, repository, account, name, version, marker):
        self.box.write("/work/upload.txt", marker)
        return self.box.sh(f'curl --fail-with-body -sS {self.login(account)} --upload-file /work/upload.txt "$1"',
                           f"{server.repository(repository)}{name}/{version}.txt")

    def fetch(self, server, repository, account, name, version):
        result = self.box.sh(f'curl --fail-with-body -sS {self.login(account)} "$1"',
                             f"{server.repository(repository)}{name}/{version}.txt")
        return result, result.output if result.ok else None

    # ── Copied lines ─────────────────────────────────────────────────────

    def paste(self, script, files=(), box=None):
        self.runs += 1
        path = f"/work/{self.runs}"
        box = box or self.box
        for name, content in {"unused": "", **dict(files)}.items():
            box.write(f"{path}/{name}", content)
        return box.sh("set -e\n" + script, cwd=path)

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        """The name of the file needs to be written differently in an address."""
        path = "docs/release notes+1.txt"
        for origin in self.origins(self.closed):
            line = find(self.ui_lines("publish", origin, "again")["curl"], "Terminal")
            user, login = f"-u {self.publisher.name}", f"-u '{self.publisher.name}:{self.publisher.password}'"
            result = self.paste(line.replace(user, login).replace("FILE", "file", 1).replace("PATH/TO/FILE", "docs/a.txt"),
                                {"file": origin})
            check(result.ok, "Uploading with the line of the web UI failed", result)
            form, content_type = artifacts.multipart({"directory": "docs"}, "file", "release notes+1.txt", origin.encode())
            self.closed.must("POST", f"/api/v1/components/upload?repository={self.repository('again')}", form,
                             content_type=content_type)
            lines = find(self.ui_lines("component", origin, "all", "group", coordinates="|docs|", assets=[path])["curl"], "Terminal")
            result = self.paste(lines.replace("curl ", f"curl {login} ") + "\ncat release*")
            check(result.ok and origin in result.output, "Downloading with the line of the web UI failed", result)
            line = find(self.ui_lines("install", origin, "all", "group")["curl"], "Terminal")
            result = self.paste(line.replace("PATH/TO/FILE", "docs/a.txt").replace("curl ", f"curl {login} "))
            check(result.ok, "Downloading with the line for the repository failed", result)

    @case("docs", "README.md, the admin guide and the migration guide")
    def accepts_the_documentation(self):
        local = self.beside("nginx")
        upload, download = (documented("README.md", "Raw (curl)", "bash", number) for number in (0, 1))
        result = self.paste(upload.replace("<password>", PASSWORD) + download, {"my-artifact.tar.gz": "content"}, local)
        check(result.ok and "error" not in result.output, "The lines of the README failed", result)

        # The admin guide uploads to repositories that somebody has created with these names.
        for name, format in (("maven-internal", "maven2"), ("npm-internal", "npm")):
            self.open.hosted(name, format, "ALLOW")
        script = documented("docs/admin-guide.md", "Manual Uploads (Web UI / REST)", "bash")
        result = self.paste(script.replace("curl ", "curl --fail-with-body ").replace("$TOKEN", self.open.token(self.open.deployer)), {
            "my-lib-1.0.0.jar": artifacts.jar("x"), "my-pkg-1.2.3.tgz": artifacts.npm_tarball("my-pkg", "1.2.3", "x"),
            "MyPackage.1.0.0.nupkg": artifacts.nupkg("MyUpload", "1.0.0", "x")}, local)
        check(result.ok, "The uploads of the admin guide failed", result)
