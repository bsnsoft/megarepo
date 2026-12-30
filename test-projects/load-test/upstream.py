"""An upstream for proxy repositories of every format, in one process and without the internet.

It is addressed as a forward proxy, so requests name it: GET http://upstream.soak/maven/… MegaRepo does
not connect to an upstream on its own machine, and that is a protection nobody should switch off.

    /maven/  /npm/  /pypi/  /nuget/  /raw/  /v2/

CONTROL_DIRECTORY/upstream.json makes it misbehave:

    {"delay": 20}        waits that many seconds before it answers
    {"status": 503}      answers everything with this status
    {"truncate": true}   announces the whole length, sends half and hangs up
"""

import hashlib
import json
import os
import re
import sys
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import artifacts as a

PORT = int(os.environ.get("PORT", "8000"))
OWN_URL = "http://upstream.soak"


class Control:
    def __init__(self, directory):
        self.path = os.path.join(directory, "upstream.json")
        self.read_at = 0
        self.values = {}

    def __call__(self, key):
        if time.monotonic() - self.read_at > 0.5:
            self.read_at = time.monotonic()
            try:
                with open(self.path, encoding="utf-8") as file:
                    self.values = json.load(file)
            except (OSError, ValueError):
                self.values = {}
        return self.values.get(key)


def maven(path):
    if path.endswith("/maven-metadata.xml"):
        base = path[: -len("/maven-metadata.xml")]
        return a.maven_metadata(base) if re.fullmatch(r"org/upstream/g\d+/library-\d+", base) else None
    match = re.fullmatch(r"org/upstream/g\d+/library-(\d+)/1\.(\d+)\.0/library-\d+-1\.\d+\.0\.(?:pom|jar)(\.sha1)?", path)
    if not match or int(match[1]) >= a.MAVEN_ARTIFACTS or int(match[2]) >= a.VERSIONS:
        return None
    if match[3]:
        return hashlib.sha1(a.content("maven/" + path[: -len(".sha1")])).hexdigest().encode()
    return a.content("maven/" + path)


def npm(path):
    path = path.replace("%2f", "/").replace("%2F", "/")
    match = re.fullmatch(r"(up-(\d+))(?:/-/up-\d+-(1\.\d+\.0)\.tgz)?", path)
    if not match or int(match[2]) >= a.NPM_PACKAGES:
        return None
    if match[3]:
        return a.content("npm/" + path)
    name = match[1]
    versions = {}
    for number in range(a.VERSIONS):
        version = f"1.{number}.0"
        file = f"{name}/-/{name}-{version}.tgz"
        versions[version] = {"name": name, "version": version, "description": "x" * 300, "dist": {
            "tarball": f"{OWN_URL}/npm/{file}",
            "shasum": hashlib.sha1(a.content("npm/" + file)).hexdigest()}}
    return json.dumps({"_id": name, "name": name, "dist-tags": {"latest": version}, "versions": versions}).encode()


def pypi(path):
    match = re.fullmatch(r"simple/up-(\d+)/?", path)
    if match and int(match[1]) < a.PYPI_PACKAGES:
        files = [f"up_{match[1]}-1.{v}.0-py3-none-any.whl" for v in range(a.VERSIONS)]
        links = "".join(
            f'<a href="{OWN_URL}/pypi/packages/{file}#sha256={a.sha256("pypi/" + file)}">{file}</a>\n' for file in files)
        return f"<!DOCTYPE html>\n<html><body>\n{links}</body></html>\n".encode()
    match = re.fullmatch(r"packages/(up_\d+-1\.\d\.0-py3-none-any\.whl)", path)
    return a.content("pypi/" + match[1]) if match else None


def nuget(path):
    if path == "index.json":
        return json.dumps({"version": "3.0.0", "resources": [
            {"@id": f"{OWN_URL}/nuget/flat/", "@type": "PackageBaseAddress/3.0.0"},
            {"@id": f"{OWN_URL}/nuget/registrations/", "@type": "RegistrationsBaseUrl/3.6.0"},
            {"@id": f"{OWN_URL}/nuget/search", "@type": "SearchQueryService"}]}).encode()
    match = re.fullmatch(r"(flat|registrations)/(up\.(\d+))/(.+)", path)
    if not match or int(match[3]) >= a.NUGET_PACKAGES:
        return None
    versions = [f"1.{v}.0" for v in range(a.VERSIONS)]
    if match[4] == "index.json":
        if match[1] == "flat":
            return json.dumps({"versions": versions}).encode()
        name, base = match[2], f"{OWN_URL}/nuget"
        return json.dumps({"@id": f"{base}/registrations/{name}/index.json", "count": 1, "items": [{
            "@id": f"{base}/registrations/{name}/index.json#page", "count": len(versions),
            "lower": versions[0], "upper": versions[-1], "items": [{
                "@id": f"{base}/registrations/{name}/{v}.json",
                "packageContent": f"{base}/flat/{name}/{v}/{name}.{v}.nupkg",
                "catalogEntry": {"id": name, "version": v}} for v in versions]}]}).encode()
    return a.content("nuget/" + path) if path.endswith(".nupkg") and match[4].split("/")[0] in versions else None


BLOBS = {}
MANIFESTS = {}


def build_images():
    for number in range(a.DOCKER_IMAGES):
        for tag in range(a.VERSIONS):
            blobs, manifest = a.upstream_image(number, tag)
            BLOBS.update(blobs)
            MANIFESTS[f"up/app-{number}/manifests/{tag}"] = manifest
            MANIFESTS[f"up/app-{number}/manifests/sha256:{hashlib.sha256(manifest).hexdigest()}"] = manifest


def docker(path):
    if path == "":
        return b"{}"
    if path in MANIFESTS:
        return MANIFESTS[path]
    match = re.fullmatch(r"up/app-\d+/blobs/(sha256:[0-9a-f]{64})", path)
    return a.content(BLOBS[match[1]]) if match and match[1] in BLOBS else None


FORMATS = {"maven": maven, "npm": npm, "pypi": pypi, "nuget": nuget, "v2": docker,
           "raw": lambda path: a.content("raw/" + path) if path.startswith("files/") else None}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    control = None

    def do_GET(self):
        path = urllib.parse.urlsplit(self.path).path.lstrip("/")
        if path == "health":
            return self.answer(200, b"ok")
        if self.control("delay"):
            time.sleep(self.control("delay"))
        if self.control("status"):
            return self.answer(self.control("status"), b"as ordered")
        format_, _, rest = path.partition("/")
        body = FORMATS[format_](rest) if format_ in FORMATS else None
        if body is None:
            return self.answer(404, b"not here")
        self.answer(200, body, truncate=bool(self.control("truncate")) and len(body) > 1000)

    do_HEAD = do_GET

    def answer(self, status, body, truncate=False):
        self.send_response(status)
        path = self.path
        if "/manifests/" in path:
            self.send_header("Content-Type", a.MANIFEST_TYPE)
            self.send_header("Docker-Content-Digest", "sha256:" + hashlib.sha256(body).hexdigest())
        elif "/npm/" in path and not path.endswith(".tgz") or path.endswith(".json"):
            self.send_header("Content-Type", "application/json")
        elif "/simple/" in path:
            self.send_header("Content-Type", "text/html")
        else:
            self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command == "HEAD":
            return
        if truncate:
            self.wfile.write(body[: len(body) // 2])
            self.close_connection = True
        else:
            self.wfile.write(body)

    def log_message(self, *args):
        pass


class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 256


if __name__ == "__main__":
    Handler.control = Control(sys.argv[1])
    build_images()
    Server(("127.0.0.1", PORT), Handler).serve_forever()
