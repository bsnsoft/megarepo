"""Servers that speak S3, each of them written independently of the others."""

import json

from common import S3, wait_for

BUCKET, REGION = "megarepo", "eu-test-1"
ROOT = ("ENVIRONMENTTEST0001", "environment-test-root-secret-0001")
USER = ("ENVIRONMENTTEST0002", "environment-test-user-secret-0002")

IMAGES = {
    "seaweedfs": "chrislusf/seaweedfs:4.59",  # Apache-2.0
    "garage": "dxflrs/garage:v2.6.0",         # AGPL-3.0
    "versitygw": "versity/versitygw:v1.12.0",  # Apache-2.0
    "rustfs": "rustfs/rustfs:1.1.0",          # Apache-2.0
}


class Server:
    """A running server with a bucket. "endpoint" is its address for MegaRepo."""

    def __init__(self, lab, kind, port, tls):
        self.lab, self.kind = lab, kind
        self.protocol = "https" if tls else "http"
        self.endpoint = f"{self.protocol}://s3:{port}"
        self.port = port
        self.reconnect()

    def reconnect(self):
        """The published port is another one after a restart."""
        self.client = S3(f"{self.protocol}://127.0.0.1:{self.lab.port('s3', self.port)}", *ROOT, REGION)

    def objects(self, prefix=""):
        return self.client.objects(BUCKET, prefix)


def start(lab, kind, tls=False):
    port = globals()["_" + kind](lab, tls)
    server = Server(lab, kind, port, tls)
    if kind != "garage":
        location = (f"<CreateBucketConfiguration><LocationConstraint>{REGION}</LocationConstraint>"
                    "</CreateBucketConfiguration>").encode()
        wait_for(f"a bucket on {kind}", lambda: server.client.must("PUT", f"/{BUCKET}", body=location), 60)
    wait_for(kind, lambda: server.client.send("GET", f"/{BUCKET}")[0] == 200, 60)
    return server


def _files(lab, tls, *names):
    options = [o for name in names for o in ("-v", f"{lab.directory / name}:/test/{name}:ro")]
    if tls:
        authority, certificate, key = lab.certificate("s3", f"{BUCKET}.s3")
        options += ["-v", f"{certificate}:/test/server.crt:ro", "-v", f"{key}:/test/server.key:ro"]
    return options


def _seaweedfs(lab, tls):
    actions = ["Admin", "Read", "List", "Tagging", "Write"]
    (lab.directory / "s3.json").write_text(json.dumps({"identities": [
        {"name": "root", "credentials": [{"accessKey": ROOT[0], "secretKey": ROOT[1]}], "actions": actions}]}))
    secure = ["-s3.cert.file=/test/server.crt", "-s3.key.file=/test/server.key"] if tls else []
    lab.start("s3", IMAGES["seaweedfs"], "server", "-dir=/data", "-ip.bind=0.0.0.0", "-volume.max=0",
              "-master.volumeSizeLimitMB=256", "-s3", "-s3.config=/test/s3.json", "-s3.domainName=s3", *secure,
              options=("-p", "127.0.0.1::8333", *_files(lab, tls, "s3.json")))
    return 8333


def _garage(lab, tls):
    assert not tls, "Garage leaves TLS to a reverse proxy"
    (lab.directory / "garage.toml").write_text(f"""
metadata_dir = "/var/lib/garage/meta"
data_dir = "/var/lib/garage/data"
db_engine = "sqlite"
replication_factor = 1
rpc_bind_addr = "127.0.0.1:3901"
rpc_secret = "{'0123456789abcdef' * 4}"
[s3_api]
s3_region = "{REGION}"
api_bind_addr = "0.0.0.0:3900"
root_domain = ".s3"
""")
    lab.start("s3", IMAGES["garage"], "/garage", "-c", "/test/garage.toml", "server", "--single-node",
              options=("-p", "127.0.0.1::3900", *_files(lab, tls, "garage.toml")))

    def garage(*command):
        return lab.exec("s3", "/garage", "-c", "/test/garage.toml", *command)

    # It only takes keys of the form it makes itself.
    global ROOT
    wait_for("Garage", lambda: garage("status"), 60)
    key = garage("key", "create", "root")
    ROOT = tuple(line.split(":", 1)[1].strip() for line in key.splitlines()
                 if line.startswith(("Key ID:", "Secret key:")))
    garage("bucket", "create", BUCKET)
    garage("bucket", "allow", "--read", "--write", "--owner", BUCKET, "--key", ROOT[0])
    return 3900


def _versitygw(lab, tls):
    secure = ["--cert", "/test/server.crt", "--key", "/test/server.key"] if tls else []
    lab.start("s3", IMAGES["versitygw"], "--port", ":7070", "--region", REGION, *secure,
              "--iam-dir", "/iam", "posix", "/data",
              options=("-p", "127.0.0.1::7070", "-e", f"ROOT_ACCESS_KEY={ROOT[0]}", "-e", f"ROOT_SECRET_KEY={ROOT[1]}",
                       "--tmpfs", "/iam", "-v", "/data", *_files(lab, tls)))
    return 7070


def _rustfs(lab, tls):
    secure = ["-e", "RUSTFS_TLS_PATH=/tls"] if tls else []
    files = _files(lab, tls)
    if tls:
        _, certificate, key = (lab.directory / f for f in ("ca.crt", "server.crt", "server.key"))
        files = ["-v", f"{certificate}:/tls/rustfs_cert.pem:ro", "-v", f"{key}:/tls/rustfs_key.pem:ro"]
    lab.start("s3", IMAGES["rustfs"],
              options=("-p", "127.0.0.1::9000", "-e", f"RUSTFS_ACCESS_KEY={ROOT[0]}", "-e", f"RUSTFS_SECRET_KEY={ROOT[1]}",
                       "-e", f"RUSTFS_REGION={REGION}", *secure, *files))
    return 9000
