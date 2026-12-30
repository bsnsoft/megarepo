"""What the clients talk to: MegaRepo, nginx in front of it, and the upstreams of its proxies."""

import base64
import copy
import json
import os
import re
import tempfile
import urllib.error
import urllib.parse
import urllib.request

import artifacts
from containers import execute

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))

DOMAIN = "test"
#: The name the documentation uses. It leads to the instance with guest access.
DOCUMENTED = "megarepo.example.com"

# With characters that have a meaning in addresses, shells and Basic authentication.
PASSWORD = "s3cure:Pass/w0rd%2B@&$x"

#: What MegaRepo logs about each request, for --record and for the output of a failure.
ACCESS_LOG = "ACCESS|%{Host}i|%u|%m|%U%q|%s|%b|" + "".join(f"{header}: %{{{header}}}i|" for header in (
    "Accept", "Content-Type", "Content-Length", "Content-Range", "Transfer-Encoding", "Expect", "Range",
    "X-NuGet-Client-Version", "X-NuGet-Protocol-Version", "X-NuGet-Session-Id")) + "%{User-Agent}i"


class Http:
    """HTTP from this machine, for preparing things and for asking what a client has left behind."""

    def __init__(self, url, login=None):
        self.url = url.rstrip("/")
        self.login = login

    def send(self, method, path, body=None, content_type="application/json", headers=None):
        if isinstance(body, (dict, list)):
            body = json.dumps(body).encode()
        request = urllib.request.Request(urllib.parse.urljoin(self.url + "/", path), data=body, method=method)
        if self.login:
            request.add_header("Authorization", "Basic " + base64.b64encode(":".join(self.login).encode()).decode())
        if body is not None:
            request.add_header("Content-Type", content_type)
        for name, value in (headers or {}).items():
            request.add_header(name, value)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status, response.headers, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.headers, error.read()

    def must(self, method, path, body=None, **options):
        status, headers, answer = self.send(method, path, body, **options)
        if not 200 <= status < 300:
            raise RuntimeError(f"{method} {path} answered {status}: {answer[:500]!r}")
        return headers, answer

    def is_up(self, path):
        try:
            return self.send("GET", path)[0] < 500
        except OSError:
            return False


class MegaRepo(Http):
    """One instance: `open` lets guests download, `closed` does not. Both enforce permissions."""

    def __init__(self, containers, name, image, database, networks, guests, environment):
        self.name = name
        self.guests = guests
        self.host = f"{name}.{DOMAIN}"
        self.url_inside = f"https://{self.host}"
        self.image = image
        self.container = containers.run(name, image, aliases=[name, *(["megarepo"] if guests else [])], options=(
            "--publish", "127.0.0.1::8080", "--memory", "1g"), env={
            "SPRING_DATASOURCE_URL": f"jdbc:postgresql://{database}:5432/{name}?stringtype=unspecified",
            "SPRING_DATASOURCE_USERNAME": "megarepo",
            "SPRING_DATASOURCE_PASSWORD": "megarepo",
            "MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD": PASSWORD,
            "MEGAREPO_NETWORK_ALLOWED_PRIVATE_NETWORKS": ",".join(networks),
            "JAVA_OPTS": "-XX:MaxRAMPercentage=60.0",
            "SERVER_TOMCAT_ACCESSLOG_ENABLED": "true",
            "SERVER_TOMCAT_ACCESSLOG_DIRECTORY": "/dev",
            "SERVER_TOMCAT_ACCESSLOG_PREFIX": "stdout",
            "SERVER_TOMCAT_ACCESSLOG_SUFFIX": "",
            "SERVER_TOMCAT_ACCESSLOG_FILEDATEFORMAT": "",
            "SERVER_TOMCAT_ACCESSLOG_BUFFERED": "false",
            "SERVER_TOMCAT_ACCESSLOG_PATTERN": ACCESS_LOG,
            **environment})
        super().__init__("http://" + self.container.port(8080), ("admin", PASSWORD))

    def wait(self):
        self.container.wait_for(lambda: self.is_up("/actuator/health"), "MegaRepo to start")
        if not self.guests:
            self.must("PUT", "/api/v1/security/anonymous",
                      {"enabled": False, "userId": "anonymous", "realmName": "NexusAuthorizingRealm"})

    def repository(self, name):
        """The address for clients in the network of the tests."""
        return f"{self.url_inside}/repository/{name}/"

    def without_nginx(self):
        """The same instance, as clients reach it that go to its port."""
        direct = copy.copy(self)
        direct.url_inside = f"http://{self.name}:8080"
        return direct

    def create(self, name, format, type, **attributes):
        self.must("POST", "/api/v1/repositories", {
            "name": name, "format": format, "type": type, "online": True, "blobStoreName": "default",
            "attributes": attributes})

    def hosted(self, name, format, policy, **attributes):
        self.create(name, format, "HOSTED", storage={"writePolicy": policy}, **attributes)

    def proxy(self, name, format, upstream):
        self.create(name, format, "PROXY", proxy={"remoteUrl": upstream})

    def group(self, name, format, members, writable=None):
        group = {"memberNames": members}
        if writable:
            group["writableMember"] = writable
        self.create(name, format, "GROUP", group=group)

    def account(self, name, format, permissions):
        """An account with a role of its own. `permissions`: the actions by repository."""
        self.must("POST", "/api/v1/security/roles", {
            "id": name, "name": name, "description": "", "roles": [], "privileges": [
                f"nx-repository-view-{format}-{repository}-{action}"
                for repository, actions in permissions.items() for action in actions.split()]})
        self.must("POST", "/api/v1/security/users", {
            "userId": name, "firstName": "Test", "lastName": name, "emailAddress": f"{name}@example.com",
            "password": PASSWORD, "status": "ACTIVE", "roles": [name]})
        return Account(name, PASSWORD)

    def prepare_for_the_guides(self, upstreams):
        """
        What the documentation takes for granted: the repositories of a new installation, those of the
        README, and the account from the admin guide. The proxies get our upstreams instead of the
        internet.
        """
        for name, format in (("maven-central", "maven2"), ("npm-proxy", "npm"), ("pypi-proxy", "pypi"),
                             ("nuget-proxy", "nuget"), ("docker-hub-proxy", "docker")):
            if format in upstreams.url:
                self.must("PUT", f"/api/v1/repositories/{name}", {
                    "online": True, "attributes": {"proxy": {"remoteUrl": upstreams.url[format]}}})
        for format, name in (("maven2", "maven"), ("npm", "npm"), ("pypi", "pypi"), ("raw", "raw")):
            members = [f"my-{name}-hosted"]
            self.create(members[0], format, "HOSTED")
            if format == "maven2":
                members.append("my-maven-snapshots")
                self.create(members[1], format, "HOSTED", maven={"versionPolicy": "SNAPSHOT"})
            if format in upstreams.url:
                self.proxy(f"my-{name}-proxy", format, upstreams.url[format])
                self.group(f"my-{name}-group", format, [*members, f"my-{name}-proxy"])
        deployer = json.loads(re.search(
            r"-d '(\{\s+\"userId\".*?\})'", documented("docs/admin-guide.md", "Creating Users via API", "bash"),
            re.DOTALL).group(1))
        self.must("POST", "/api/v1/security/users", deployer)
        self.deployer = Account(deployer["userId"], deployer["password"])

    def token(self, account):
        _, answer = self.must("POST", "/api/v1/security/auth/login",
                              {"username": account.name, "password": account.password})
        return json.loads(answer)["token"]

    def requests(self, *contains):
        """What clients have asked so far, one dictionary per request."""
        names = ["", "host", "user", "method", "path", "status", "bytes"]
        found = []
        for line in self.container.logs().splitlines():
            if line.startswith("ACCESS|") and all(part in line for part in contains):
                fields = line.split("|")
                request = dict(zip(names[1:], fields[1:7]))
                request["agent"] = fields[-1]
                for field in fields[7:-1]:
                    key, _, value = field.partition(": ")
                    if value != "-":
                        request[key] = value
                found.append(request)
        return found


class Account:

    def __init__(self, name, password):
        self.name = name
        self.password = password

    @property
    def basic(self):
        return base64.b64encode(f"{self.name}:{self.password}".encode()).decode()

    def in_url(self, url):
        quoted = f"{self.name}:{urllib.parse.quote(self.password, safe='')}@"
        return url.replace("://", "://" + quoted)

    def with_wrong_password(self):
        return Account(self.name, "wrong-password")


class Nginx:
    """
    The reverse proxy, with the configurations that we tell people to use: the one of
    docs/nginx-docker-proxy.md, word for word and for the host name used there, the one in it for a
    single Docker repository, and nginx.conf.template for the two instances.
    """

    def __init__(self, containers, image, registries):
        self.directory = tempfile.mkdtemp(prefix="megarepo-clients-")
        documented = documented_nginx_configuration()
        files = {"documented.conf": documented, "plain.conf": (
            # The guides also show addresses with http and the port of MegaRepo itself.
            f"server {{ listen 8080; server_name {DOCUMENTED}; client_max_body_size 0; "
            "location / { proxy_pass http://megarepo; proxy_set_header Host $http_host; } }\n"
            # The upstream of the raw proxies.
            "server { listen 8081; root /files; }\n")}
        with open(os.path.join(ROOT, "nginx.conf.template"), encoding="utf-8") as file:
            template = file.read()
        for instance in ("open", "closed"):
            files[f"{instance}.conf"] = (template.replace("YOUR_DOMAIN", f"{instance}.{DOMAIN}")
                                         .replace("http://megarepo:8080", f"http://{instance}:8080"))
        registry = documented_registry_configuration()
        for host, (instance, repository) in registries.items():
            files[f"{host}.conf"] = (registry.replace("http://megarepo/", f"http://{instance}:8080/")
                                     .replace("http://megarepo;", f"http://{instance}:8080;")
                                     .replace("team-images.example.com", host).replace("team-images", repository))
        names = [DOCUMENTED, f"open.{DOMAIN}", f"closed.{DOMAIN}", *registries]
        self._certificates(names)
        self.container = containers.run_idle("nginx", image, aliases=names)
        for name, content in files.items():
            self.container.write(f"/etc/nginx/conf.d/{name}", content)
        for name in names:
            for file, source in (("fullchain.pem", "server.crt"), ("privkey.pem", "server.key")):
                self.container.write(f"/etc/letsencrypt/live/{name}/{file}", self.file(source))
        self.container.write("/ca.crt", self.ca)
        # The same again at port 9443, but slowly: enough time to interrupt a transfer.
        started = self.container.sh("""
            echo "stream { server { listen 9443; proxy_pass 127.0.0.1:443;
                proxy_upload_rate 30m; proxy_download_rate 30m; } }" >> /etc/nginx/nginx.conf
            rm -f /etc/nginx/conf.d/default.conf; nginx -g 'error_log /dev/stderr warn;'""")
        if not started.ok:
            raise RuntimeError(f"nginx does not start with the documented configuration\n{started}")

    def file(self, name):
        with open(os.path.join(self.directory, name), encoding="utf-8") as file:
            return file.read()

    def _certificates(self, names):
        """An authority of our own and a certificate for all names."""
        path = lambda name: os.path.join(self.directory, name)
        with open(path("openssl.cnf"), "w", encoding="utf-8") as file:
            file.write("[req]\ndistinguished_name=name\nprompt=no\n[name]\nCN=MegaRepo tests\n"
                       "[authority]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\n"
                       "subjectKeyIdentifier=hash\n"
                       "[server]\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\n"
                       "extendedKeyUsage=serverAuth\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n"
                       "subjectAltName=" + ",".join(f"DNS:{name}" for name in names) + "\n")
        for command in (
                ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650", "-config", path("openssl.cnf"),
                 "-extensions", "authority", "-keyout", path("ca.key"), "-out", path("ca.crt")],
                ["req", "-newkey", "rsa:2048", "-nodes", "-config", path("openssl.cnf"), "-subj", "/CN=megarepo.test",
                 "-keyout", path("server.key"), "-out", path("server.csr")],
                ["x509", "-req", "-in", path("server.csr"), "-CA", path("ca.crt"), "-CAkey", path("ca.key"),
                 "-CAcreateserial", "-days", "365", "-extfile", path("openssl.cnf"), "-extensions", "server",
                 "-out", path("server.crt")]):
            result = execute(["openssl", *command])
            if not result.ok:
                raise RuntimeError(str(result))
        self.ca = self.file("ca.crt")


def code_blocks(document, language):
    """The code blocks of a document in docs/, as they are printed there."""
    with open(os.path.join(ROOT, document), encoding="utf-8") as file:
        return re.findall(rf"^```{language}\n(.*?)^```$", file.read(), re.MULTILINE | re.DOTALL)


def documented(document, heading, language, number=0):
    """A code block of the documentation, word for word: the `number`th below a heading."""
    with open(os.path.join(ROOT, document), encoding="utf-8") as file:
        text = file.read()
    start = re.search(rf"^#+ {re.escape(heading)}$", text, re.MULTILINE)
    if not start:
        raise RuntimeError(f"{document} has no heading '{heading}' any more")
    level = start.group().index(" ")
    section = re.split(rf"^#{{1,{level}}} ", _without_code(text[start.end():]), maxsplit=1, flags=re.MULTILINE)[0]
    section = text[start.end():start.end() + len(section)]
    blocks = re.findall(rf"^```{language}\n(.*?)^```$", section, re.MULTILINE | re.DOTALL)
    if number >= len(blocks):
        raise RuntimeError(f"{document}, '{heading}' has only {len(blocks)} blocks of {language}")
    return blocks[number]


def _without_code(text):
    """The text with the same length, but without the comments in scripts, which look like headings."""
    return re.sub(r"^```.*?^```$", lambda block: "`" * len(block.group()), text, flags=re.MULTILINE | re.DOTALL)


def documented_nginx_configuration():
    """The first block of the guide, with the upstream that it gives for Docker Compose."""
    blocks = code_blocks("docs/nginx-docker-proxy.md", "nginx")
    configuration = blocks[0]
    compose = next(block for block in blocks[1:] if block.startswith("upstream megarepo"))
    return re.sub(r"^upstream megarepo .*?^}\n", lambda _: compose, configuration, count=1, flags=re.MULTILINE | re.DOTALL)


def documented_registry_configuration():
    return next(block for block in code_blocks("docs/nginx-docker-proxy.md", "nginx") if "/repository/team-images/v2/" in block)


class Upstreams:
    """
    The registries behind the proxy repositories. Real ones, but small and next to us: what npmjs.org,
    PyPI, nuget.org and Docker Hub do today must not decide whether a pull request is green. They are
    products of others on purpose; a second MegaRepo would share its misunderstandings with the first.
    """

    VERDACCIO = """
storage: /verdaccio/storage
packages: {'**': {access: $all, publish: $all, unpublish: $all}}
max_body_size: 200mb
log: {type: stdout, format: pretty, level: warn}
"""

    def __init__(self, containers, images, formats):
        self.containers = containers
        self.images = images
        self.http = {}
        self.url = {}
        if "docker" in formats:
            self._start("docker", "registry", 5000, "/")
            # One that accepts connections and then says nothing.
            containers.run("hanging", images["busybox"], "nc", "-lk", "-p", "5000", "-e", "sleep", "3600")
        if "npm" in formats:
            self._start("npm", "verdaccio", 4873, "/", "sh", "-c",
                        'echo "$CONFIG" > /tmp/config.yaml; exec verdaccio --config /tmp/config.yaml '
                        "--listen http://0.0.0.0:4873", env={"CONFIG": self.VERDACCIO})
        if "pypi" in formats:
            self._start("pypi", "pypiserver", 8080, "/simple/", "run", "-p", "8080", "-P", ".", "-a", ".",
                        "/data/packages")
        if "nuget" in formats:
            self._start("nuget", "bagetter", 8080, "/v3/index.json")
        if "maven2" in formats:
            self._start("maven2", "nginx", 80, "/")

    def _start(self, format, image, port, path, *command, **options):
        container = self.containers.run(f"upstream-{format}", self.images[image], *command,
                                        options=("--publish", f"127.0.0.1::{port}"), **options)
        self.url[format] = f"http://{container.name}:{port}{path}"
        self.http[format] = Http("http://" + container.port(port))
        self.http[format].container = container

    def wait(self):
        for format, http in self.http.items():
            http.container.wait_for(lambda: http.is_up("/"), f"the upstream for {format}", 60)

    def publish(self, format, name, version, marker):
        """Something that only the upstream has."""
        http = self.http[format]
        if format == "npm":
            http.must("PUT", "/" + name.replace("/", "%2f"), artifacts.npm_document(name, version, marker, http.url))
        elif format == "pypi":
            body, content_type = artifacts.multipart(
                {":action": "file_upload", "protocol_version": "1", "name": name, "version": version},
                "content", artifacts.wheel_name(name, version), artifacts.wheel(name, version, marker))
            http.must("POST", "/", body, content_type=content_type)
        elif format == "nuget":
            body, content_type = artifacts.multipart(
                {}, "package", f"{name}.{version}.nupkg", artifacts.nupkg(name, version, marker))
            http.must("PUT", "/api/v2/package", body, content_type=content_type)
        elif format == "maven2":
            directory = f"/usr/share/nginx/html/com/example/{name}/{version}/{name}-{version}"
            http.container.write(directory + ".pom", artifacts.pom("com.example", name, version))
            http.container.write(directory + ".jar", artifacts.jar(marker))
        elif format == "docker":
            push_image(http, name, version, artifacts.Image(marker))
        else:
            raise ValueError(format)


def push_image(http, name, tag, image):
    """Pushes an image the way the specification describes it, without any client."""
    for digest, content in image.blobs.items():
        headers, _ = http.must("POST", f"/v2/{name}/blobs/uploads/")
        location = headers["Location"]
        http.must("PUT", location + ("&" if "?" in location else "?") + "digest=" + digest, content,
                  content_type="application/octet-stream")
    for manifest in image.manifests.values():
        http.must("PUT", f"/v2/{name}/manifests/{artifacts.digest(manifest)}", manifest, content_type=image.MANIFEST)
    http.must("PUT", f"/v2/{name}/manifests/{tag}", image.index, content_type=image.INDEX)
