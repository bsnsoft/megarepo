"""Proxies for the public registries. Once a week: what those do today must not turn a pull request red."""

import time

import artifacts
from suite import Suite, case, check, must


class Internet(Suite):
    """A real package with its dependencies from each public registry, through a proxy of MegaRepo."""

    name = "internet"
    job = "internet"
    images = ("node", "python", "maven3", "dotnet10", "crane")
    #: Not without --thorough or --only.
    weekly = True

    UPSTREAMS = {"npm": "https://registry.npmjs.org/", "pypi": "https://pypi.org/simple/",
                 "maven2": "https://repo1.maven.org/maven2/", "nuget": "https://api.nuget.org/v3/index.json",
                 "docker": "https://registry-1.docker.io/"}

    def registries(self):
        return {"internet-docker.open.test": ("open", "internet-docker")}

    def set_up(self):
        for format, upstream in self.UPSTREAMS.items():
            self.open.proxy(f"internet-{format}", format, upstream)
        self.version = ""

    def address(self, format):
        return self.open.repository(f"internet-{format}")

    def attempt(self, image, script, files=(), env=None, **options):
        """In a container of its own. Three attempts, because it is the internet."""
        box = self.containers.run_idle(f"{self.name}-{image}", self.world.images[image], env=env, **options)
        box.write("/ca.crt", self.world.nginx.ca)
        for name, content in {"/work/unused": "", **dict(files)}.items():
            box.write(name, content)
        for attempt in range(3):
            time.sleep(20 * attempt)
            result = box.sh(script, cwd="/work", timeout=600)
            if result.ok:
                break
        self.containers.remove(box.name)
        check(result.ok, "Three attempts have failed", result)
        return result

    @case("npm", "npmjs.org: npm install express")
    def npm(self):
        """And with the abbreviated documents that npm asks for, and the age that newer versions look at."""
        self.attempt("node", 'npm init -y >/dev/null && npm install express && node -e "require(\'express\')()" && npm view express time.created',
                     {"/work/.npmrc": f"registry={self.address('npm')}\n"}, {"NODE_EXTRA_CA_CERTS": "/ca.crt"})

    @case("pypi", "PyPI: pip install requests numpy")
    def pypi(self):
        self.attempt("python", f"pip install --index-url {self.address('pypi')}simple/ requests numpy && "
                               'python -c "import requests, numpy"', env={"PIP_CERT": "/ca.crt"})

    @case("maven", "Maven Central: mvn package with a dependency")
    def maven(self):
        pom = artifacts.pom("com.example", "consumer", "1.0.0", more=(
            "  <dependencies><dependency><groupId>org.apache.commons</groupId><artifactId>commons-text</artifactId>"
            "<version>1.14.0</version></dependency></dependencies>\n"))
        settings = (f"<settings><mirrors><mirror><id>all</id><mirrorOf>*</mirrorOf><url>{self.address('maven2')}</url>"
                    "</mirror></mirrors></settings>")
        self.attempt("maven3", "keytool -importcert -noprompt -cacerts -storepass changeit -alias t -file /ca.crt 2>/dev/null; "
                               "mvn -B -ntp -s settings.xml package", {
                                   "/work/pom.xml": pom, "/work/settings.xml": settings,
                                   "/work/src/main/java/A.java": "class A { String s = org.apache.commons.text.WordUtils"
                                                                 '.capitalize("a"); }\n'})

    @case("nuget", "nuget.org: dotnet add package")
    def nuget(self):
        config = (f'<configuration><packageSources><clear /><add key="m" value="{self.address("nuget")}index.json" />'
                  "</packageSources></configuration>")
        project = ('<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>net10.0</TargetFramework>'
                   "</PropertyGroup></Project>")
        self.attempt("dotnet10", "cp /ca.crt /usr/local/share/ca-certificates/t.crt && update-ca-certificates >/dev/null && "
                                 "dotnet add package Serilog.AspNetCore && dotnet restore --packages packages",
                     {"/work/nuget.config": config, "/work/a.csproj": project})

    @case("docker", "Docker Hub: an official image by its short name")
    def docker(self):
        host = "internet-docker.open.test"
        result = self.attempt("crane", f"crane export {host}/busybox:1.38.0 - | tar -t | grep -c bin/ && "
                                       f"crane ls {host}/library/busybox | grep -x 1.38.0",
                              env={"SSL_CERT_FILE": "/ca.crt", "PATH": "/busybox:/ko-app"}, shell="/busybox/sh")
        must(result)
