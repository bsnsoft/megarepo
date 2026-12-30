"""What the upstream serves and what the clients publish.

The content follows from the name alone, so the load generator knows what a download has to
contain without asking the upstream. It is random, which means that nothing gets smaller on the
way and that a mixed-up file is noticed.
"""

import base64
import functools
import gzip
import hashlib
import io
import json
import random
import tarfile
import zipfile

MANIFEST_TYPE = "application/vnd.docker.distribution.manifest.v2+json"

# How much the upstream has: some 10,000 files, 100 MB. The caches of the proxies have all of it after
# an hour or two and do not grow any more, so what still grows is worth a look.
MAVEN_ARTIFACTS = 800
NPM_PACKAGES = 300
PYPI_PACKAGES = 150
NUGET_PACKAGES = 150
DOCKER_IMAGES = 15
VERSIONS = 4


def size_of(name, largest=1_000_000):
    """Most files are small, a few are large. All of them are smaller than in real life, for the disk."""
    r = random.Random("size:" + name)
    return min(largest, int(r.lognormvariate(8.3, 1.4)) + 200)  # median 4 KB, 1 of 100 above 100 KB


@functools.lru_cache(maxsize=256)
def content(name, size=None):
    return random.Random("content:" + name).randbytes(size_of(name) if size is None else size)


@functools.lru_cache(maxsize=100_000)
def sha256(name, size=None):
    return hashlib.sha256(content(name, size)).hexdigest()


# --- Maven -----------------------------------------------------------------------------------


def maven_paths(number, version):
    group, artifact = f"org/upstream/g{number % 40}", f"library-{number}"
    base = f"{group}/{artifact}/1.{version}.0/{artifact}-1.{version}.0"
    return base + ".pom", base + ".jar"


def maven_metadata(path):
    group, artifact = path.rsplit("/", 1)
    versions = [f"1.{v}.0" for v in range(VERSIONS)]
    return metadata_xml(group.replace("/", "."), artifact, versions)


def metadata_xml(group, artifact, versions):
    listed = "".join(f"      <version>{v}</version>\n" for v in versions)
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n<metadata>\n'
        f"  <groupId>{group}</groupId>\n  <artifactId>{artifact}</artifactId>\n  <versioning>\n"
        f"    <latest>{versions[-1]}</latest>\n    <release>{versions[-1]}</release>\n"
        f"    <versions>\n{listed}    </versions>\n    <lastUpdated>20260101000000</lastUpdated>\n"
        "  </versioning>\n</metadata>\n").encode()


def pom(group, artifact, version):
    return (
        '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
        f"<groupId>{group}</groupId><artifactId>{artifact}</artifactId><version>{version}</version></project>").encode()


# --- Archives as the clients of the formats build them ---------------------------------------


def _info(name):
    return zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))


def zipped(files):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_STORED) as archive:
        for name, data in files.items():
            archive.writestr(_info(name), data)
    return buffer.getvalue()


def tarred(files):
    buffer = io.BytesIO()
    with gzip.GzipFile(fileobj=buffer, mode="wb", compresslevel=1, mtime=0) as packed:
        with tarfile.open(fileobj=packed, mode="w") as archive:
            for name, data in files.items():
                data = data if isinstance(data, bytes) else data.encode()
                info = tarfile.TarInfo(name)
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


def multipart(fields, file_field, filename, data):
    boundary = "megarepo-soak-boundary"
    head = b"".join(
        f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
        for name, value in fields.items())
    head += (
        f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; filename="{filename}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n").encode()
    return head + data + f"\r\n--{boundary}--\r\n".encode(), f"multipart/form-data; boundary={boundary}"


def npm_publication(url, name, version, payload):
    file = f"{name.split('/')[-1]}-{version}.tgz"
    manifest = {"name": name, "version": version, "main": "index.js"}
    tarball = tarred({"package/package.json": json.dumps(manifest), "package/index.js": payload})
    document = {
        "_id": name, "name": name, "dist-tags": {"latest": version},
        "versions": {version: manifest | {"dist": {
            "shasum": hashlib.sha1(tarball).hexdigest(), "tarball": f"{url}/{name}/-/{file}"}}},
        "_attachments": {file: {
            "content_type": "application/octet-stream", "length": len(tarball),
            "data": base64.b64encode(tarball).decode()}}}
    return json.dumps(document).encode(), tarball, f"-/{file}"


def wheel(name, version, payload):
    module = name.replace("-", "_")
    metadata = f"Metadata-Version: 2.1\nName: {name}\nVersion: {version}\n"
    data = zipped({f"{module}/data.bin": payload, f"{module}-{version}.dist-info/METADATA": metadata})
    return data, f"{module}-{version}-py3-none-any.whl"


def nupkg(name, version, payload):
    nuspec = (
        '<?xml version="1.0"?><package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">'
        f"<metadata><id>{name}</id><version>{version}</version><authors>soak</authors>"
        "<description>Load test</description></metadata></package>")
    return zipped({f"{name}.nuspec": nuspec, "lib/netstandard2.0/data.bin": payload})


def docker_manifest(config, layers):
    def described(digest, size, media_type):
        return {"mediaType": media_type, "size": size, "digest": digest}

    return json.dumps({
        "schemaVersion": 2, "mediaType": MANIFEST_TYPE,
        "config": described(*config, "application/vnd.docker.container.image.v1+json"),
        "layers": [described(*layer, "application/vnd.docker.image.rootfs.diff.tar.gzip") for layer in layers],
    }).encode()


# --- Docker images of the upstream: two of the four layers are shared, like a base image -------


def upstream_image(number, tag):
    """The blobs by digest, and the manifest."""
    names = [f"docker/config/{number}/{tag}", "docker/base/0", f"docker/base/{1 + number % 3}",
             f"docker/layer/{number}", f"docker/layer/{number}/{tag}"]
    blobs = {"sha256:" + sha256(name): name for name in names}
    digests = list(blobs)
    described = [(digest, size_of(blobs[digest])) for digest in digests]
    return blobs, docker_manifest(described[0], described[1:])
