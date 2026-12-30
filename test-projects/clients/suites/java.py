"""Maven and Gradle."""

import re

import artifacts
from servers import PASSWORD, documented
from suite import PackageClient, case, check, find, must

GROUP = "com.example"
STORE = "/opt/java/openjdk/lib/security/cacerts"


class Maven3(PackageClient):
    """
    `mvn deploy` of a small project. Maven gets its plugins through a proxy of MegaRepo as well, about
    400 files, so every run also downloads like a real build.
    """

    name = "maven3"
    format = "maven2"
    job = "java"
    images = ("maven3",)

    PLUGINS = {"clean": "3.5.0", "resources": "3.4.0", "compiler": "3.14.1", "surefire": "3.5.4", "jar": "3.4.2",
               "install": "3.1.4", "deploy": "3.1.4", "dependency": "3.9.0"}

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images[self.images[0]], env={
            "MAVEN_ARGS": "-B -ntp", "NO_COLOR": "1"})
        self.box.write("/ca.crt", self.world.nginx.ca)
        must(self.box.sh("keytool -importcert -noprompt -cacerts -storepass changeit -alias tests -file /ca.crt"))
        self.runs = 0
        self.seed_plugins()

    def seed_plugins(self):
        """Puts what Maven needs for a build into the upstream, from where the proxies get it."""
        self.box.write("/seed/pom.xml", self.pom("seed", "1.0.0"))
        self.box.write("/seed/src/main/resources/marker.txt", "seed")
        archive = self.world.download(self.name + "-plugins", self.box, """
            cd /seed
            mvn -q -Dmaven.repo.local=/seed/repository -DaltDeploymentRepository=local::file:/seed/deployed deploy >&2
            mvn -q -Dmaven.repo.local=/seed/repository dependency:copy-dependencies >&2
            cd repository
            rm -rf com/example
            find . -name '*.lastUpdated' -o -name '_remote.repositories' -o -name 'resolver-status.properties' \
                -o -name '*.sha1' -o -name 'maven-metadata-*' | xargs rm -f
            find . -type f | while read -r file; do sha1sum "$file" | cut -d' ' -f1 | tr -d '\\n' > "$file.sha1"; done
            tar -c .""")
        self.upstreams.http["maven2"].container.publish("/usr/share/nginx/html", archive)

    def find_version(self):
        return self.box.sh("mvn --version | sed -n 's/^Apache Maven \\([^ ]*\\).*/\\1/p'").output.strip()

    def pom(self, name, version, more=""):
        plugins = "".join(
            f"      <plugin><artifactId>maven-{plugin}-plugin</artifactId><version>{number}</version></plugin>\n"
            for plugin, number in self.PLUGINS.items())
        return artifacts.pom(GROUP, name, version, more=(
            "  <properties><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>\n"
            f"{more}  <build><pluginManagement><plugins>\n{plugins}    </plugins></pluginManagement></build>\n"))

    def settings(self, server, repository, account):
        """
        Plugins come through the proxy, always with a login. Maven also looks there for what `tested`
        refuses, which is why it is not the group: that has the packages of the cases.
        """
        servers = {"tested": account, "plugins": self.publisher}
        return "".join([
            "<settings>\n  <mirrors><mirror>\n    <id>plugins</id>\n    <mirrorOf>*,!tested</mirrorOf>\n"
            f"    <url>{server.repository(self.repository('remote'))}</url>\n  </mirror></mirrors>\n  <servers>\n",
            *(f"    <server><id>{id}</id><username>{login.name}</username>"
              f"<password>{login.password.replace('&', '&amp;')}</password></server>\n"
              for id, login in servers.items() if login),
            "  </servers>\n</settings>\n"])

    def project(self, server, repository, account, pom, files=()):
        self.runs += 1
        path = f"/work/{self.runs}"
        self.box.write(f"{path}/pom.xml", pom)
        self.box.write(f"{path}/settings.xml", self.settings(server, repository, account))
        for name, content in dict(files).items():
            self.box.write(f"{path}/{name}", content)
        return path

    def publish(self, server, repository, account, name, version, marker):
        url = server.repository(repository)
        path = self.project(server, repository, account, self.pom(name, version, (
            f"  <distributionManagement>\n    <repository><id>tested</id><url>{url}</url></repository>\n"
            f"    <snapshotRepository><id>tested</id><url>{url}</url></snapshotRepository>\n"
            "  </distributionManagement>\n")), {"src/main/resources/marker.txt": marker})
        return self.box.sh("mvn -s settings.xml deploy", cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.project(server, repository, account, self.pom("consumer", "1.0.0", (
            f"  <repositories><repository><id>tested</id><url>{server.repository(repository)}</url>"
            "<snapshots><enabled>true</enabled></snapshots></repository></repositories>\n"
            f"  <dependencies><dependency><groupId>{GROUP}</groupId><artifactId>{name}</artifactId>"
            f"<version>{version}</version></dependency></dependencies>\n")))
        result = self.box.sh('rm -rf ~/.m2/repository/com/example; '
                             "mvn -s settings.xml dependency:copy-dependencies -DoutputDirectory=out", cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh('jar -xf out/*.jar marker.txt && cat marker.txt', cwd=path).output.strip()

    # ── More than one build ──────────────────────────────────────────────

    @case("snapshot", "a snapshot, deployed twice")
    def deploys_a_snapshot(self):
        """Again and again with ALLOW_ONCE as well, and a build gets the last one through a group."""
        name = self.package("snapshot")
        for marker in ("first", "second"):
            self.published(self.closed, "once", self.publisher, name, "1.0-SNAPSHOT", marker)
        self.fetched(self.closed, "all", self.publisher, name, "1.0-SNAPSHOT", "second")

    @case("plus", "a version with a plus sign")
    def deploys_a_version_with_a_plus_sign(self):
        name, version = self.package("plus"), "1.0+build.5"
        self.published(self.closed, "once", self.publisher, name, version, "plus")
        self.fetched(self.closed, "all", self.publisher, name, version, "plus")

    # ── Copied lines ─────────────────────────────────────────────────────

    def paste(self, script, files, box=None):
        self.runs += 1
        home = f"/work/{self.runs}"
        for name, content in files.items():
            (box or self.box).write(f"{home}/{name}", content)
        # What Maven has downloaded already may be used again: only the settings are new.
        return (box or self.box).sh(
            f"mkdir -p {home}/.m2 ~/.m2/repository; rm -rf ~/.m2/repository/com/example; "
            f"ln -sfn ~/.m2/repository {home}/.m2/repository; cd {home} && MAVEN_OPTS=-Duser.home={home} {script}",
            timeout=300)

    def deployed_and_used(self, name, version, distribution, publish_settings, use_settings, repositories="", box=None):
        """`mvn deploy` with these settings, and a build that depends on the result with the others."""
        result = self.paste("mvn deploy", {
            "pom.xml": self.pom(name, version, distribution), ".m2/settings.xml": publish_settings,
            "src/main/resources/marker.txt": name}, box)
        check(result.ok, f"Deploying {version} with the settings as they are printed failed", result)
        dependency = (f"  <dependencies><dependency><groupId>{GROUP}</groupId><artifactId>{name}</artifactId>"
                      f"<version>{version}</version></dependency></dependencies>\n")
        result = self.paste("mvn dependency:copy-dependencies", {
            "pom.xml": self.pom("consumer", "1.0.0", repositories + dependency), ".m2/settings.xml": use_settings}, box)
        check(result.ok, f"Using {version} with the settings as they are printed failed", result)

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        """
        To deploy, Maven also has to download its plugins. Whoever has followed the lines for the group
        has these settings already; the ones for publishing are put next to them.
        """
        for number, origin in enumerate(self.origins(self.closed)):
            name = f"{self.name}-pasted-{number}"
            publish = self.ui_lines("publish", origin, "once")["maven"]
            install = self.ui_lines("install", origin, "all", "group")["maven"]
            use, snapshots = find(install, "~/.m2/settings.xml"), find(install, "Also in <settings>")
            login = re.search(r"<server>.*?</server>", find(publish, "~/.m2/settings.xml"), re.DOTALL).group()
            escaped = self.publisher.password.replace("&", "&amp;")
            use = use.replace(self.publisher.password, escaped)
            both = use.replace("<servers>", "<servers>\n" + login.replace(self.publisher.password, escaped))
            for version, profile in (("1.0.0", ""), ("1.1-SNAPSHOT", snapshots)):
                self.deployed_and_used(name, version, find(publish, "pom.xml"), both,
                                       use.replace("</settings>", profile + "\n</settings>"))

    @case("docs", "README.md and the migration guide")
    def accepts_the_documentation(self):
        """The README is for localhost, the guide for http://megarepo.example.com:8080."""
        settings = documented("README.md", "Maven", "xml", 0).replace("PASSWORD", PASSWORD.replace("&", "&amp;"))
        distribution = documented("README.md", "Maven", "xml", 1)
        local = self.beside(self.images[0], env={"MAVEN_ARGS": "-B -ntp"})
        for version in ("1.0.0", "1.1-SNAPSHOT"):
            self.deployed_and_used(f"{self.name}-readme", version, distribution, settings, settings, box=local)
        guide, heading = "docs/migration-from-nexus.md", "5.1 Maven (`settings.xml`)"
        settings, distribution = documented(guide, heading, "xml", 0), documented(guide, heading, "xml", 1)
        for version in ("1.0.0", "1.1-SNAPSHOT"):
            self.deployed_and_used(f"{self.name}-guide", version, distribution, settings, settings)


class Maven4(Maven3):

    accepts_the_documentation = None

    name = "maven4"
    images = ("maven4",)


class Gradle(PackageClient):

    name = "gradle"
    format = "maven2"
    job = "java"
    images = ("gradle",)

    PUBLISHES_OVER_HTTP = False

    #: Gradle shows the status of a refusal and nothing of what the server says.
    SAYS_VERSION_EXISTS = "status code 400"
    SAYS_MAY_NOT_PUBLISH = SAYS_MAY_NOT_READ = "status code 403"

    def start(self):
        self.box = self.containers.run_idle(self.name, self.world.images["gradle"], options=("--user", "root"))
        self.box.write("/ca.crt", self.world.nginx.ca)
        must(self.box.sh("keytool -importcert -noprompt -cacerts -storepass changeit -alias tests -file /ca.crt"))
        self.runs = 0

    def find_version(self):
        return self.box.sh("gradle --version | sed -n 's/^Gradle //p'").output.strip()

    def project(self, server, repository, account, build, files=()):
        self.runs += 1
        path = f"/work/{self.runs}"
        credentials = f'credentials {{ username = "{account.name}"; password = "{account.password}" }}'.replace("$", "\\$") if account else ""
        self.box.write(f"{path}/settings.gradle.kts", f'rootProject.name = "{build["name"]}"\n')
        self.box.write(f"{path}/build.gradle.kts", build["script"].replace(
            "REPOSITORY", f'maven {{ url = uri("{server.repository(repository)}"); {credentials} }}'))
        for name, content in dict(files).items():
            self.box.write(f"{path}/{name}", content)
        return path

    def publish(self, server, repository, account, name, version, marker):
        path = self.project(server, repository, account, {"name": name, "script": f"""
plugins {{ `java-library`; `maven-publish` }}
group = "{GROUP}"
version = "{version}"
publishing {{
    publications {{ create<MavenPublication>("library") {{ from(components["java"]) }} }}
    repositories {{ REPOSITORY }}
}}
"""}, {"src/main/resources/marker.txt": marker})
        return self.box.sh("gradle publish", cwd=path)

    def fetch(self, server, repository, account, name, version):
        path = self.project(server, repository, account, {"name": "consumer", "script": f"""
repositories {{ REPOSITORY }}
val wanted = configurations.create("wanted")
dependencies {{ wanted("{GROUP}:{name}:{version}") }}
tasks.register<Copy>("fetch") {{ from(wanted); into("out") }}
"""})
        result = self.box.sh("gradle fetch --refresh-dependencies", cwd=path)
        if not result.ok:
            return result, None
        return result, self.box.sh('jar -xf out/*.jar marker.txt && cat marker.txt', cwd=path).output.strip()

    # ── Copied lines ─────────────────────────────────────────────────────

    def paste(self, script, settings, build, password):
        self.runs += 1
        path = f"/work/{self.runs}"
        self.box.write(f"{path}/settings.gradle.kts", f'rootProject.name = "pasted"\n{settings}')
        self.box.write(f"{path}/build.gradle.kts", build)
        self.box.write(f"{path}/src/main/resources/marker.txt", "pasted")
        self.box.sh('mkdir -p ~/.gradle && printf "megarepoPassword=%s\\n" "$1" > ~/.gradle/gradle.properties', password)
        return self.box.sh(script, cwd=path)

    LIBRARY = (f'plugins {{ `java-library`; `maven-publish` }}\ngroup = "{GROUP}"\nversion = "1.0.0"\n'
               'tasks.register<Copy>("fetch") { from(configurations.runtimeClasspath); into("out") }\n')
    PUBLICATION = 'publishing { publications { create<MavenPublication>("library") { from(components["java"]) } } }\n'

    @case("ui", "the lines in the web UI")
    def accepts_the_lines_of_the_ui(self):
        for number, origin in enumerate(self.origins(self.closed)):
            artifact = f'\npublishing {{ publications.withType<MavenPublication> {{ artifactId = "pasted-{number}" }} }}\n'
            lines = find(self.ui_lines("publish", origin, "once")["gradle"], "build.gradle.kts")
            result = self.paste("gradle publish", "", self.LIBRARY + self.PUBLICATION + lines + artifact, self.publisher.password)
            check(result.ok, "Publishing with the lines of the web UI failed", result)

            lines = self.ui_lines("component", origin, "all", "group", coordinates=f"{GROUP}|pasted-{number}|1.0.0")["gradle"]
            settings = re.sub(r"^( *)// (credentials|    username|    password|\})", r"\1\2",
                              find(lines, "settings.gradle.kts"), flags=re.MULTILINE)
            result = self.paste("gradle fetch --refresh-dependencies", settings,
                                self.LIBRARY + find(lines, "build.gradle.kts"), self.publisher.password)
            check(result.ok, "Using the component with the lines of the web UI failed", result)

    @case("docs", "the migration guide")
    def accepts_the_documentation(self):
        lines = documented("docs/migration-from-nexus.md", "5.2 Gradle (`build.gradle.kts`)", "kotlin")
        result = self.paste("gradle publish", "", self.LIBRARY + self.PUBLICATION + lines, "")
        check(result.ok, "Publishing as in the migration guide failed", result)
        result = self.paste("gradle fetch --refresh-dependencies", "",
                            self.LIBRARY + lines + f'\ndependencies {{ implementation("{GROUP}:pasted:1.0.0") }}\n', "")
        check(result.ok, "Downloading as in the migration guide failed", result)

    @case("snapshot", "a snapshot, published twice")
    def publishes_a_snapshot(self):
        name = self.package("snapshot")
        for marker in ("first", "second"):
            self.published(self.closed, "once", self.publisher, name, "1.0-SNAPSHOT", marker)
        self.fetched(self.closed, "all", self.publisher, name, "1.0-SNAPSHOT", "second")

    @case("plus", "a version with a plus sign, from Gradle and from Maven")
    def shares_a_version_with_a_plus_sign(self):
        """Gradle writes %2B into the address and Maven a plus sign. It is the same version."""
        name, version = self.package("plus"), "1.0+build.5"
        self.published(self.closed, "once", self.publisher, name, version, "plus")
        self.fetched(self.closed, "all", self.publisher, name, version, "plus")
        directory = f"/repository/{self.repository('once')}/com/example/{name}/"
        for spelling in ("1.0+build.5", "1.0%2Bbuild.5"):
            status, _, _ = self.closed.send("GET", f"{directory}{spelling}/{name}-{spelling}.pom")
            check(status == 200, f"{spelling} is not found ({status})")
