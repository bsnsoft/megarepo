# Environment Tests

MegaRepo where companies run it: with its artifacts on servers that speak S3, in Kubernetes, and
with several instances. Everything is real, in containers that are removed at the end. Uploads and
downloads are those of the [upgrade test](../upgrade-test/README.md), in all formats.

| | What it covers | Takes |
|---|---|---|
| `s3.py [SERVER ...]` | SeaweedFS, Garage, versitygw, RustFS: wrong settings, all formats, ranges, a large file in parts, 100 slow downloads, delayed deletion, *Check blob stores*, a server that stops or hangs, MegaRepo killed during an upload, another key, a certificate of a private authority | 4 min each |
| `instances.py [files] [s3]` | Two instances: first start at the same moment, uploads of the same file, deletion while the other uploads, tasks, changed permissions | 5 min each |
| `kubernetes.py [CASE ...]` | The Helm chart in k3s: new installation under the pod security standard `restricted`, upgrade from the chart of 0.11.0 and 0.12.0 and back, a pod and a database that die, a database and a Secret of one's own, two replicas, ingress with TLS | 3 to 9 min each |

Active Directory and S3 permissions are covered by tests that run with every build:
`ActiveDirectoryTest` with a domain controller of Samba, `S3BlobStoreServersTest` and
`S3PermissionsTest`. `SeveralInstancesEndToEndTest` does the most important part of `instances.py`.

## Running Them

Docker, Python 3.11 or newer and `openssl`; for Kubernetes also `helm` and `kubectl`. Build the image first:

```bash
cd app && ./gradlew :megarepo-app:bootJar && docker build -t megarepo:test . && cd -
export MEGAREPO_IMAGE=megarepo:test
python3 test-projects/environment-test/s3.py garage
python3 test-projects/environment-test/kubernetes.py refused fresh
```

| Variable | |
|---|---|
| `MEGAREPO_IMAGE` | The image under test |
| `MEGAREPO_IMAGE_0_12_0`, `MEGAREPO_IMAGE_0_11_0` | Another image for the old version, where the one on Docker Hub does not run (it is for amd64 only) |
| `KEEP=1` | Leaves the containers, to look at them. Remove them yourself |
| `PREFIX`, `WORK` | Begin of the names of containers and networks; directory for temporary files |

`kubernetes.py` starts a cluster of its own with a kubeconfig of its own. It does not touch yours.

In GitHub Actions, two of the Kubernetes cases run with every change, and everything once a week
(`.github/workflows/environments.yml`).

## What They Do Not Cover

- **Amazon S3 itself.** It addresses buckets by host name, encrypts, limits requests and has roles instead of keys.
- **A Windows Server.** Samba speaks the same protocols, but it is not the same program.
- **Several nodes, network file systems and other storage classes.** The cluster has one node.
