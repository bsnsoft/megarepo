"""
Small packages in all formats. Each contains a marker, by which a test recognizes what it has
downloaded: publishing a version again with another marker shows whether it was replaced.
"""

import base64
import gzip
import hashlib
import io
import json
import tarfile
import zipfile


def _tar(files, mode="w:gz"):
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode=mode) as archive:
        for name, content in files.items():
            content = content.encode() if isinstance(content, str) else content
            info = tarfile.TarInfo(name)
            info.size = len(content)
            info.mode = 0o644
            archive.addfile(info, io.BytesIO(content))
    return buffer.getvalue()


def _zip(files):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in files.items():
            archive.writestr(name, content)
    return buffer.getvalue()


def npm_manifest(name, version):
    return {"name": name, "version": version, "description": "A test of MegaRepo", "license": "MIT",
            "main": "index.js", "files": ["index.js"]}


def npm_tarball(name, version, marker):
    return _tar({"package/package.json": json.dumps(npm_manifest(name, version)),
                 "package/index.js": f"module.exports = '{marker}';\n"})


def npm_document(name, version, marker, registry):
    """The body of `npm publish`."""
    tarball = npm_tarball(name, version, marker)
    filename = f"{name.split('/')[-1]}-{version}.tgz"
    manifest = {**npm_manifest(name, version), "_id": f"{name}@{version}", "dist": {
        "integrity": "sha512-" + base64.b64encode(hashlib.sha512(tarball).digest()).decode(),
        "shasum": hashlib.sha1(tarball).hexdigest(),
        "tarball": f"{registry}/{name}/-/{filename}"}}
    return {"_id": name, "name": name, "dist-tags": {"latest": version}, "versions": {version: manifest},
            "_attachments": {filename: {"content_type": "application/octet-stream", "length": len(tarball),
                                        "data": base64.b64encode(tarball).decode()}}}


def wheel_name(name, version):
    return f"{name.replace('-', '_')}-{version}-py3-none-any.whl"


def wheel(name, version, marker):
    module = name.replace("-", "_")
    info = f"{module}-{version}.dist-info"
    files = {
        f"{module}/__init__.py": f"MARKER = '{marker}'\n",
        f"{info}/METADATA": f"Metadata-Version: 2.1\nName: {name}\nVersion: {version}\nSummary: A test of MegaRepo\n",
        f"{info}/WHEEL": "Wheel-Version: 1.0\nGenerator: megarepo-tests\nRoot-Is-Purelib: true\nTag: py3-none-any\n",
    }
    record = [f"{path},sha256={_urlsafe(hashlib.sha256(content.encode()).digest())},{len(content)}"
              for path, content in files.items()]
    files[f"{info}/RECORD"] = "\n".join([*record, f"{info}/RECORD,,"]) + "\n"
    return _zip(files)


def _urlsafe(digest):
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode()


def nupkg(name, version, marker):
    nuspec = ('<?xml version="1.0" encoding="utf-8"?>\n'
              '<package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd"><metadata>'
              f"<id>{name}</id><version>{version}</version><authors>MegaRepo</authors>"
              "<description>A test of MegaRepo</description></metadata></package>")
    types = ('<?xml version="1.0" encoding="utf-8"?>\n'
             '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
             '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
             '<Default Extension="nuspec" ContentType="application/octet"/>'
             '<Default Extension="txt" ContentType="text/plain"/></Types>')
    relationships = ('<?xml version="1.0" encoding="utf-8"?>\n'
                     '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                     f'<Relationship Id="R1" Target="/{name}.nuspec" '
                     'Type="http://schemas.microsoft.com/packaging/2010/07/manifest"/></Relationships>')
    return _zip({f"{name}.nuspec": nuspec, "[Content_Types].xml": types, "_rels/.rels": relationships,
                 "marker.txt": marker})


def jar(marker):
    return _zip({"META-INF/MANIFEST.MF": "Manifest-Version: 1.0\r\n\r\n", "marker.txt": marker})


def pom(group, name, version, packaging="jar", more=""):
    return ('<?xml version="1.0" encoding="UTF-8"?>\n<project xmlns="http://maven.apache.org/POM/4.0.0">\n'
            f"  <modelVersion>4.0.0</modelVersion>\n  <groupId>{group}</groupId>\n  <artifactId>{name}</artifactId>\n"
            f"  <version>{version}</version>\n  <packaging>{packaging}</packaging>\n{more}</project>\n")


def chart(name, version, marker):
    return _tar({f"{name}/Chart.yaml": f"apiVersion: v2\nname: {name}\nversion: {version}\ndescription: {marker}\n",
                 f"{name}/templates/marker.yaml":
                     f"apiVersion: v1\nkind: ConfigMap\nmetadata:\n  name: marker\ndata:\n  marker: {marker}\n"})


class Image:
    """An image for several platforms: the blobs, a manifest for each platform, and an index."""

    MANIFEST = "application/vnd.oci.image.manifest.v1+json"
    INDEX = "application/vnd.oci.image.index.v1+json"

    def __init__(self, marker, platforms=("amd64", "arm64"), filler=b""):
        self.blobs = {}
        self.manifests = {}
        for architecture in platforms:
            files = _tar({"marker": marker + "\n", "platform": architecture + "\n", "filler": filler}, "w")
            layer = gzip.compress(files, 1, mtime=0)
            config = _json({"architecture": architecture, "os": "linux", "config": {"Labels": {"marker": marker}},
                            "rootfs": {"type": "layers", "diff_ids": [digest(files)]}})
            self.manifests[architecture] = _json({
                "schemaVersion": 2, "mediaType": self.MANIFEST,
                "config": self._blob("application/vnd.oci.image.config.v1+json", config),
                "layers": [self._blob("application/vnd.oci.image.layer.v1.tar+gzip", layer)]})
        self.index = _json({"schemaVersion": 2, "mediaType": self.INDEX, "manifests": [
            {**_descriptor(self.MANIFEST, manifest), "platform": {"architecture": architecture, "os": "linux"}}
            for architecture, manifest in self.manifests.items()]})
        self.digest = digest(self.index)

    def _blob(self, media_type, content):
        self.blobs[digest(content)] = content
        return _descriptor(media_type, content)

    def archive(self, name):
        """An OCI layout as a tar file, which docker, containerd, podman, skopeo and crane can read."""
        files = {"oci-layout": '{"imageLayoutVersion":"1.0.0"}', "index.json": _json({
            "schemaVersion": 2, "mediaType": self.INDEX, "manifests": [{
                **_descriptor(self.INDEX, self.index), "annotations": {
                    "io.containerd.image.name": name, "org.opencontainers.image.ref.name": name}}]})}
        for content in [*self.blobs.values(), *self.manifests.values(), self.index]:
            files["blobs/sha256/" + hashlib.sha256(content).hexdigest()] = content
        return _tar(files, "w")


class OciArtifact:
    """Something else than an image in a registry: one file with a config of its own type."""

    INDEX = Image.MANIFEST

    def __init__(self, config_type, config, content_type, content):
        self.blobs = {digest(config): config, digest(content): content}
        self.manifests = {}
        self.index = _json({"schemaVersion": 2, "mediaType": Image.MANIFEST,
                            "config": _descriptor(config_type, config),
                            "layers": [_descriptor(content_type, content)]})


def _json(document):
    return json.dumps(document).encode()


def digest(content):
    return "sha256:" + hashlib.sha256(content).hexdigest()


def _descriptor(media_type, content):
    return {"mediaType": media_type, "digest": digest(content), "size": len(content)}


def multipart(fields, file_field, filename, content):
    boundary = "megarepo-tests-boundary"
    body = b""
    for name, value in fields.items():
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
    body += (f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; filename="{filename}"\r\n'
             "Content-Type: application/octet-stream\r\n\r\n").encode()
    return body + content + f"\r\n--{boundary}--\r\n".encode(), f"multipart/form-data; boundary={boundary}"
