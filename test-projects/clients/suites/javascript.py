"""npm, pnpm and Yarn."""

import json
import time

from servers import PASSWORD, documented
from suite import PackageClient, case, check, find

CA = "/ca.crt"


class Npm(PackageClient):
    """The npm that comes with the image of Node."""

    name = "npm"
    format = "npm"
    job = "packages"
    images = ("node",)
    tool = "npm"
    #: The package on npmjs.org to install the tool from; None if it is in the image.
    package_of_tool = None
    ENVIRONMENT = {}

    SAYS_VERSION_EXISTS = r"does not allow updating"
    SAYS_NOT_LOGGED_IN = r"\bE401\b|\b401\b|incorrect or missing password"
    SAYS_GUEST_MAY_NOT_PUBLISH = r"requires you to be logged in"

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images["node"], env={
            "NODE_EXTRA_CA_CERTS": CA, "CI": "true", "NO_COLOR": "1", "npm_config_update_notifier": "false",
            "PATH": "/tools/node_modules/.bin:/usr/local/bin:/usr/bin:/bin", **self.ENVIRONMENT})
        self.box.write(CA, self.world.nginx.ca)
        self.runs = 0
        if self.package_of_tool:
            package = f"{self.package_of_tool}@{self.world.npm_tools[self.package_of_tool]}"
            self.box.unpack("/tools", self.world.download(
                package.replace("/", "-"), self.box,
                f"npm install --prefix /tmp/tools --no-audit --no-fund {package} >&2 && tar -C /tmp/tools -c ."))

    def find_version(self):
        return self.box.sh(f"{self.tool} --version").output.strip()

    def directory(self, manifest, files=(), box=None):
        """A project of its own for each command, so that nothing is left over from the last one."""
        self.runs += 1
        path = f"/work/{self.runs}"
        for name, content in {"package.json": json.dumps(manifest), **dict(files)}.items():
            (box or self.box).write(f"{path}/{name}", content)
        return path

    def run_in(self, path, command):
        """With a home of its own as well: that is where the caches are."""
        return self.box.sh(command, cwd=path, env={"HOME": path + "/home"})

    def configuration(self, server, repository, account):
        url = server.repository(repository)
        lines = [f"registry={url}"]
        if account:
            lines.append(f"{url.split(':', 1)[1]}:_auth={account.basic}")
        return {".npmrc": "\n".join(lines) + "\n"}

    PUBLISH = "npm publish"
    #: npm looks whether the version is there and does not even try then. This makes it try.
    PUBLISH_AGAIN = PUBLISH + " --force"
    INSTALL = "npm install --no-audit --no-fund"

    def publish(self, server, repository, account, name, version, marker, command=None):
        path = self.directory(
            {"name": name, "version": version, "main": "index.js", "files": ["index.js"], "license": "MIT",
             "description": "A test", "repository": {"type": "git", "url": "git+https://example.com/test.git"}},
            {"index.js": f"module.exports = '{marker}';\n", **self.configuration(server, repository, account)})
        return self.run_in(path, command or (self.PUBLISH_AGAIN if marker.startswith("second") else self.PUBLISH))

    def fetch(self, server, repository, account, name, version):
        path = self.directory({"name": "consumer", "version": "1.0.0", "private": True,
                               "dependencies": {name: version}}, self.configuration(server, repository, account))
        result = self.run_in(path, self.INSTALL)
        if not result.ok:
            return result, None
        found = self.box.sh('node -e "console.log(require(process.argv[1]))" "$1"', name, cwd=path)
        return result, found.output.strip()

    # ── Copied lines ─────────────────────────────────────────────────────

    def paste(self, script, files=(), manifest=None, box=None):
        """Runs lines as somebody would who has copied them into a shell and into files."""
        path = self.directory(manifest or {"name": "consumer", "version": "1.0.0", "private": True}, files, box)
        return (box or self.box).sh(script, cwd=path, env={"HOME": path + "/home"})

    def ours(self, name, version="1.0.0"):
        return {"name": name, "version": version, "main": "index.js", "license": "MIT", "description": "A test"}

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        for number, origin in enumerate(self.origins(self.closed)):
            name = f"{self.name}-pasted-{number}"
            code = {"index.js": f"module.exports = '{origin}';\n"}
            lines = self.ui_lines("publish", origin, "once")["npm"]
            result = self.paste(find(lines, "Log in once") + "\n" + find(lines, "In the directory"), code, self.ours(name))
            check(result.ok, "Publishing with the lines of the web UI failed", result)

            lines = self.ui_lines("install", origin, "all", "group")["npm"]
            login = find(lines, "Log in")
            # pnpm sends no login for a package over plain http, except to the same machine.
            for tool in ("npm", "pnpm") if self.name == "pnpm" and origin.startswith("https") else ("npm",):
                result = self.paste(f"{login}\n{tool} install {name}", {".npmrc": find(lines, ".npmrc")})
                check(result.ok, f"Installing with the .npmrc of the web UI and {tool} failed", result)

            lines = self.ui_lines("component", origin, "all", "group", coordinates=f"|{name}|1.0.0")["npm"]
            for script, files in ((find(lines, "Terminal"), {}), (f"npm install {name}", {".npmrc": find(lines, ".npmrc")})):
                result = self.paste(login + "\n" + script, files)
                check(result.ok, "Installing the component with the lines of the web UI failed", result)

    @case("scoped", "a scoped package, tags, deprecating and unpublishing")
    def manages_a_scoped_package(self):
        """A scope can have a registry of its own, as the web UI shows it for a hosted repository."""
        name, origin = f"@{self.name}/scoped", self.closed.url_inside
        login = find(self.ui_lines("publish", origin, "again")["npm"], "Log in once")
        registry = f"--registry={self.closed.repository(self.repository('again'))}"
        script = [login]
        for version, tag in (("1.0.0", ""), ("1.1.0", ""), ("2.0.0-beta.1", "--tag beta")):
            script.append(f"npm pkg set version={version} && npm publish {tag} {registry}")
        script += [f"npm dist-tag add {name}@1.0.0 stable {registry}", f"npm deprecate {name}@1.1.0 'use 1.0.0' {registry}",
                   f"npm view {name} dist-tags versions deprecated --json {registry}"]
        result = self.paste(" &&\n".join(script), {"index.js": "module.exports = 1;\n"}, self.ours(name))
        check(result.ok, "Managing a scoped package failed", result)
        for expected in ('"stable": "1.0.0"', '"beta": "2.0.0-beta.1"', '"latest": "1.1.0"'):
            check(expected in result.output, f"The tags do not contain {expected}", result)

        lines = self.ui_lines("component", origin, "again", coordinates=f"@{self.name}|scoped|1.0.0")["npm"]
        result = self.paste(login + "\n" + find(lines, "Terminal"))
        check(result.ok, "Installing a scoped package with the line of the web UI failed", result)
        deleter = self.accounts["deleter"]
        result = self.paste(f"npm unpublish {name}@1.1.0 --force {registry}",
                            self.configuration(self.closed, self.repository("again"), deleter))
        check(result.ok, "Unpublishing failed", result)

    def create_repositories(self, server):
        super().create_repositories(server)
        again = self.repository("again")
        self.accounts["deleter"] = server.account(f"{self.name}-deleter", "npm", {again: "browse read add edit delete"})

    @case("docs", "README.md and the migration guide")
    def accepts_the_documentation(self):
        """The README is for localhost, the guide for http://megarepo.example.com:8080."""
        local = self.beside("node", env={"CI": "true"})
        npmrc = documented("README.md", "npm", "ini")
        encoded = local.sh("printf '%s' \"admin:$P\" | base64 | tr -d '\\n'", env={"P": PASSWORD}).output.strip()
        npmrc = npmrc.replace("<base64 of admin:password>", encoded)
        code = {"index.js": "module.exports = 1;\n"}
        result = self.paste(documented("README.md", "npm", "bash"), {".npmrc": npmrc, **code},
                            self.ours(f"{self.name}-readme"), local)
        check(result.ok, "Publishing with the .npmrc of the README failed", result)
        result = self.paste(f"npm install {self.name}-readme", {".npmrc": npmrc}, box=local)
        check(result.ok, "Installing with the .npmrc of the README failed", result)

        guide = "docs/migration-from-nexus.md"
        npmrc = documented(guide, "5.3 npm (`.npmrc`)", "ini").replace("<your-jwt-token>", self.open.token(self.open.deployer))
        install, publish = documented(guide, "npm", "bash").splitlines()
        self.publish_upstream("lodash", "4.0.0", "upstream")
        result = self.paste(publish, {".npmrc": npmrc, **code}, self.ours(f"{self.name}-guide"))
        check(result.ok, "Publishing as in the migration guide failed", result)
        result = self.paste(f"{install} {self.name}-guide", {".npmrc": npmrc})
        check(result.ok, "Installing as in the migration guide failed", result)


class Npm12(Npm):

    accepts_the_documentation = None

    name = "npm12"
    package_of_tool = "npm"


class Pnpm(Npm):

    manages_a_scoped_package = accepts_the_documentation = None

    name = "pnpm"
    tool = "pnpm"
    package_of_tool = "pnpm"
    SAYS_GUEST_MAY_NOT_PUBLISH = None
    PUBLISH = "pnpm publish --no-git-checks"
    PUBLISH_AGAIN = PUBLISH + " --force"
    INSTALL = "pnpm install"


class Yarn4(Npm):
    """
    Yarn "Berry". It has a configuration of its own and does not read .npmrc. Unless told otherwise
    it leaves out versions that were published recently, wherever they come from.
    """

    manages_a_scoped_package = accepts_the_documentation = None

    name = "yarn4"
    tool = "yarn"
    package_of_tool = "@yarnpkg/cli-dist"
    SAYS_NOT_LOGGED_IN = "invalid authentication"
    SAYS_GUEST_MAY_NOT_PUBLISH = "no authentication configured"
    ENVIRONMENT = {"YARN_ENABLE_IMMUTABLE_INSTALLS": "false"}
    PUBLISH = PUBLISH_AGAIN = "touch yarn.lock && yarn install && yarn npm publish"
    INSTALL = "touch yarn.lock && yarn install"

    def configuration(self, server, repository, account):
        lines = [f'npmRegistryServer: "{server.repository(repository)}"', "nodeLinker: node-modules",
                 "npmMinimalAgeGate: 0", "enableTelemetry: false", f"httpsCaFilePath: {CA}", "enableGlobalCache: false",
                 "unsafeHttpWhitelist: ['*']"]
        if account:
            lines += [f'npmAuthIdent: "{account.basic}"', "npmAlwaysAuth: true"]
        return {".yarnrc.yml": "\n".join(lines) + "\n"}

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        for number, origin in enumerate(self.origins(self.closed)):
            name = f"yarn4-pasted-{number}"
            # The note below the lines says that Yarn leaves out what is less than a day old, and what to do.
            ca = f"\nhttpsCaFilePath: {CA}\n"
            approved = 'npmPreapprovedPackages: ["yarn4-*"]\n'
            lines = self.ui_lines("publish", origin, "once")["yarn"]
            result = self.paste("touch yarn.lock && yarn install && " + find(lines, "In the directory"),
                                {".yarnrc.yml": find(lines, ".yarnrc.yml") + ca, "index.js": "module.exports = 1;\n"},
                                self.ours(name))
            check(result.ok, "Publishing with the lines of the web UI failed", result)
            lines = self.ui_lines("install", origin, "all", "group")["yarn"]
            result = self.paste(f"touch yarn.lock && yarn add {name}", {".yarnrc.yml": find(lines, ".yarnrc.yml") + ca + approved})
            check(result.ok, "Installing with the .yarnrc.yml of the web UI failed", result)

    @case("age", "a minimum age for versions")
    def knows_when_a_version_was_published(self):
        """Clients leave out what was published recently, and need the time of it from the registry."""
        name = self.package("age")
        self.published(self.closed, "once", self.publisher, name, "1.0.0", "old")
        for repository in ("once", "all"):
            configuration = self.configuration(self.closed, self.repository(repository), self.publisher)[".yarnrc.yml"]
            for gate, expected in (("30m", False), ("2s", True)):
                time.sleep(3 if expected else 0)
                result = self.paste(f"touch yarn.lock && yarn add {name}", {
                    ".yarnrc.yml": configuration.replace("npmMinimalAgeGate: 0", f"npmMinimalAgeGate: {gate}")})
                check(result.ok == expected, f"A minimum age of {gate} is not observed", result)


class Yarn1(Npm):
    """Yarn "Classic"."""

    accepts_the_lines_of_the_ui = manages_a_scoped_package = accepts_the_documentation = None

    name = "yarn1"
    tool = "yarn"
    package_of_tool = "yarn"
    SAYS_NOT_LOGGED_IN = "password is wrong|needs a login"
    SAYS_GUEST_MAY_NOT_PUBLISH = "no token found"
    PUBLISH = PUBLISH_AGAIN = "yarn publish --non-interactive --new-version 1.0.0"
    INSTALL = "yarn install --non-interactive"

    def configuration(self, server, repository, account):
        configuration = super().configuration(server, repository, account)[".npmrc"]
        return {".npmrc": configuration + "always-auth=true\n"}
