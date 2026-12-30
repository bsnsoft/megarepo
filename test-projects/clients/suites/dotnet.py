"""The NuGet client of the .NET SDK."""

import artifacts
from servers import documented
from suite import PackageClient, case, check, find, must


class Dotnet11(PackageClient):

    name = "dotnet11"
    format = "nuget"
    job = "dotnet"
    images = ("dotnet11",)
    framework = "net11.0"

    PUBLISHES_OVER_HTTP = False

    #: A version is never replaced, whatever the write policy says.
    ALWAYS_ONCE = True
    SAYS_VERSION_EXISTS = r"already exists"
    #: Of a refusal of the index, which comes before everything else, it prints the status only.
    SAYS_MAY_NOT_USE = r"\b403\b"

    def start(self):
        # MSBuild leaves processes behind for the next command. They have read the NuGet.Config of the home
        # directory they were started with, and `paste` has a new one each time: without the credentials of
        # that one they send an empty name and password.
        self.box = self.containers.run_idle(self.name, self.world.images[self.images[0]], env={
            "DOTNET_CLI_TELEMETRY_OPTOUT": "1", "DOTNET_NOLOGO": "1", "DOTNET_CLI_HOME": "/home-of-dotnet",
            "MSBUILDDISABLENODEREUSE": "1"})
        self.box.write("/usr/local/share/ca-certificates/tests.crt", self.world.nginx.ca)
        must(self.box.sh("update-ca-certificates"))
        self.runs = 0

    def find_version(self):
        return self.box.sh("dotnet --version").output.strip()

    def configuration(self, server, repository, account):
        credentials = "" if not account else (
            '  <packageSourceCredentials>\n    <tested>\n'
            f'      <add key="Username" value="{account.name}" />\n'
            f'      <add key="ClearTextPassword" value="{account.password.replace("&", "&amp;")}" />\n'
            "    </tested>\n  </packageSourceCredentials>\n")
        return ('<?xml version="1.0" encoding="utf-8"?>\n<configuration>\n  <packageSources>\n    <clear />\n'
                f'    <add key="tested" value="{server.repository(repository)}index.json" />\n'
                f"  </packageSources>\n{credentials}</configuration>\n")

    def project(self, server, repository, account):
        self.runs += 1
        path = f"/work/{self.runs}"
        self.box.write(f"{path}/nuget.config", self.configuration(server, repository, account))
        return path

    def publish(self, server, repository, account, name, version, marker):
        path = self.project(server, repository, account)
        self.box.write(f"{path}/{name}.{version}.nupkg", artifacts.nupkg(name, version, marker))
        return self.box.sh('dotnet nuget push "$1" --source tested', f"{name}.{version}.nupkg", cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.project(server, repository, account)
        self.box.write(f"{path}/consumer.csproj", (
            f'<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>{self.framework}</TargetFramework>'
            f'</PropertyGroup><ItemGroup><PackageReference Include="{name}" Version="{version}" /></ItemGroup></Project>'))
        result = self.box.sh("dotnet restore --packages packages --no-http-cache", cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh("cat packages/$1/$2/marker.txt", name.lower(), version, cwd=path).output.strip()

    # ── More than publishing and restoring ───────────────────────────────

    CONSUMER = ('<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>{framework}</TargetFramework>'
                "</PropertyGroup></Project>")

    def paste(self, script, files=()):
        """Runs lines as somebody would who has copied them, with a home directory of their own."""
        self.runs += 1
        path = f"/work/{self.runs}"
        for name, content in {"consumer.csproj": self.CONSUMER.format(framework=self.framework), **dict(files)}.items():
            self.box.write(f"{path}/{name}", content)
        return self.box.sh(script, cwd=path, env={"HOME": path + "/home", "DOTNET_CLI_HOME": path + "/home"})

    @case("key", "pushing with an API key, --skip-duplicate, search, delete")
    def works_with_an_api_key(self):
        name, repository = self.package("key"), self.repository("once")
        deleter = self.closed.account(f"{self.name}-deleter", "nuget", {repository: "browse read add edit delete"})
        path = self.project(self.closed, repository, deleter)
        self.box.write(f"{path}/{name}.1.0.0.nupkg", artifacts.nupkg(name, "1.0.0", "key"))
        result = self.box.sh("""
            set -e
            dotnet nuget push "$1.1.0.0.nupkg" --source tested --api-key "$2"
            dotnet nuget push "$1.1.0.0.nupkg" --source tested --api-key "$2" --skip-duplicate
            dotnet package search "$1" --source tested | grep "$1"
            dotnet nuget delete "$1" 1.0.0 --source tested --api-key "$2" --non-interactive""",
                             name, self.closed.token(deleter), cwd=path)
        check(result.ok, "Working with an API key failed", result)
        result, _ = self.fetch(self.closed, repository, self.publisher, name, "1.0.0")
        check(not result.ok, "The deleted version can still be restored", result)

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        for number, origin in enumerate(self.origins(self.closed)):
            name = f"Pasted.{self.name}.{number}"
            lines = self.ui_lines("publish", origin, "once")["nuget"]
            result = self.paste(find(lines, "Once per machine") + "\n" + find(lines, "Terminal"),
                                {"MyPackage.1.0.0.nupkg": artifacts.nupkg(name, "1.0.0", "pasted")})
            check(result.ok, "Pushing with the lines of the web UI failed", result)
            source = find(self.ui_lines("install", origin, "all", "group")["nuget"], "Terminal")
            lines = self.ui_lines("component", origin, "all", "group", coordinates=f"|{name}|1.0.0")["nuget"]
            result = self.paste(f"dotnet nuget remove source nuget.org\n{source}\n{find(lines, 'Terminal')}")
            check(result.ok, "Adding the package with the lines of the web UI failed", result)

    @case("docs", "the admin guide")
    def accepts_the_documentation(self):
        """For http://megarepo:8080. The package is MyPackage 1.0.0 there."""
        register, push, restore = (documented("docs/admin-guide.md", "NuGet", "bash", number) for number in range(3))
        login = push.split("dotnet nuget push")[0]
        check("api/v1/security/auth/login" in login, "The guide does not log in any more")
        push = push[len(login):].replace("$TOKEN", self.open.token(self.open.deployer))
        self.open.send("DELETE", "/repository/nuget-hosted/api/v2/package/MyPackage/1.0.0")
        result = self.paste(push, {"MyPackage.1.0.0.nupkg": artifacts.nupkg("MyPackage", "1.0.0", "guide")})
        check(result.ok, "Pushing as in the guide failed", result)
        consumer = self.CONSUMER.format(framework=self.framework).replace(
            "</Project>", '<ItemGroup><PackageReference Include="MyPackage" Version="1.0.0" /></ItemGroup></Project>')
        result = self.paste(f"dotnet nuget remove source nuget.org\n{register}\n{restore}", {"consumer.csproj": consumer})
        check(result.ok, "Restoring as in the guide failed", result)


class Dotnet10(Dotnet11):

    works_with_an_api_key = None

    name = "dotnet10"
    images = ("dotnet10",)
    framework = "net10.0"
