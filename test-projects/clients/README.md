# Tests with the Real Clients

What a registry is worth shows when somebody types `docker push` or `mvn deploy`. These tests do that:
they start MegaRepo from its image and use it with the tools themselves, each from its official image.

```bash
docker build -t megarepo:tested app/                 # after ./gradlew :megarepo-app:bootJar

cd test-projects/clients
./clients.py --image megarepo:tested                 # everything; needs about 12 GB for the images
./clients.py --image megarepo:tested --sparing       # one tool after the other: 4 GB, but longer
./clients.py --image megarepo:tested --only npm,docker
./clients.py --list
```

Needs Docker, Python 3.9 or newer and openssl, nothing else. Containers, network and volumes are called
`megarepo-clients-…` and are gone at the end. The first run downloads the plugins of Maven and a few other
things from the internet and keeps them in `.cache`; after that only the images come from outside.

## What Runs

CI runs all tools with every pull request (`.github/workflows/ci.yml`, job `clients`), a job for each group
that `--list` shows. Nothing is published before they pass. Once a week, `--thorough` adds a layer that
does not fit into the memory of MegaRepo, and proxies for npmjs.org, PyPI, Maven Central, nuget.org and Docker Hub.

Every tool that publishes and downloads goes through the same cases, see `PackageClient` in `suite.py`: publish,
publish again with both write policies, download from a hosted repository, a proxy and a group, a wrong
password, an account that may only read, guest access on and off, and permissions per repository. A refusal has to
say why, **in what the tool prints**. Further cases are about what is special about a format, and about the
lines we tell people to copy: those of the web UI come from `clientSetup.ts`, those of the documentation from the
documents in `docs/` and `README.md`, word for word. If a heading there changes, change the test.

The servers are

| Container | What |
|---|---|
| `open`, `closed` | MegaRepo, with and without guest access. Permissions per repository are on |
| `nginx` | TLS in front of them, with the configuration of `docs/nginx-docker-proxy.md` and `nginx.conf.template` |
| `upstream-…` | what the proxies ask: the registry of Docker, Verdaccio, pypiserver, BaGetter, and files for Maven |

The upstreams are real ones of other makers, but next to us, so that a pull request does not depend on what
Docker Hub does today.

## New Versions

The versions are in `Dockerfile`, `package.json` and `requirements.txt`. Dependabot raises them every week, and CI
runs with the new ones. If a tool behaves differently then, this is where it shows.

## Looking Closer

| | |
|---|---|
| `--keep` | leaves the containers. `docker exec -it megarepo-clients-npm bash`; the attempts are in `/work` |
| `--case NAME` | only cases of this name, such as `ui`, `docs` or `publishes` |
| `--record FILE` | writes down every request the tools have sent: path, status, `Accept`, `Range` and others. What MegaRepo's code says about the behaviour of clients comes from there |

A new tool is a class in `suites/` that says how it publishes and how it downloads.
