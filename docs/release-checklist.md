# Release Checklist

MegaRepo is an application under [EGB](EGB.md): the version is **not** stored in
any file, it is `git describe --abbrev=10 --tags`. A tag names a development
cycle at its start; every commit after it is `<tag>-<count>-g<sha>`, and that
string is the image tag. There is nothing to "bump" — releasing means tagging and
letting CI build.

Every push to `main` already builds and publishes
`bsnsoft/megarepo:<git describe>` **and** `bsnsoft/megarepo:latest`
(`.github/workflows/ci.yml`, job `package`). A named release is therefore mostly
a decision about what to call the current state, not a separate build.

The weekly run on `main` also rebuilds the current GitHub release under its own tag, so
that installations with a fixed version get the fixes of the base image. If the scan of
that run fails, the finding is in a dependency of the release: publish a new version.

## Pre-release

- [ ] Full local build green: `cd app && ./gradlew build`
      (integration tests need a Postgres — see [deployment.md](deployment.md))
- [ ] **CI on `main` is green.** The `package` job only runs after `build`, `test`,
      `integration` and `clients`; while one of them is red nothing is published, and
      `:latest` silently keeps pointing at the last green commit.
- [ ] The last weekly run is green, too: `clients-weekly` has the largest layers and the
      proxies for the public registries
      ([what it tests](../test-projects/clients/README.md)). `gh workflow run ci.yml --ref main` starts it
      by hand
- [ ] The job `kubernetes` is green as well (nothing waits for it), and so is the last run of the
      workflow *Environments*: S3 servers, several instances, the rest of the Helm chart. Start it by hand
      if it is older than the last change to one of them
- [ ] `test-projects/load-test/soak.py` over two hours: nothing lost, no errors outside of the
      disturbances, memory and response times as [documented](admin-guide.md#sizing)
      ([instructions](../test-projects/load-test/README.md))
- [ ] `CHANGELOG.md` — the `Unreleased` section describes what actually changed,
      including a `Security` section if any authorization or credential handling
      changed
- [ ] `README.md` current
- [ ] [upgrade-guide.md](upgrade-guide.md): every new migration is in the table under
      "Migration History", and whatever an operator notices is under "Breaking Changes"
- [ ] No migration that was in an earlier release has been changed. New ones have higher
      numbers than all released ones. A column is removed one release after the last code
      that reads it
- [ ] `./tools/set-release-version.sh X.Y.Z`, committed: the version that
      `docker-compose.prod.yml`, the Helm chart and the docs tell users to run. The
      image exists a few minutes after the tag, so tag right after merging this

## Tag & build

- [ ] `git tag X.Y.Z` on `main` (dash-format follows automatically)
- [ ] `git push origin X.Y.Z` — the tag push triggers the same workflow
- [ ] CI green for the tag
- [ ] `bsnsoft/megarepo:X.Y.Z` visible on Docker Hub
- [ ] `docker compose -f docker-compose.prod.yml up` works against the published image
- [ ] `test-projects/upgrade-test/test-upgrade.sh bsnsoft/megarepo:<previous> bsnsoft/megarepo:X.Y.Z`
      passes: the published images, with a container that is replaced and volumes that stay

## Post-release

- [ ] Record an installation of this release for the upgrade test of the next one:
      `test-projects/upgrade-test/create-snapshot.sh` with the released JAR, commit the
      new directory, and delete those of versions from which nobody upgrades any more
      ([instructions](../test-projects/upgrade-test/README.md))
- [ ] Download section on bsnsoft.de/megarepo updated
- [ ] Announce, and if the release closes a security gap, say so plainly with
      what operators need to rotate
- [ ] Close the corresponding GitHub issues

## Note on issue tracking

MegaRepo lives on **GitHub** (`github.com/bsnsoft/megarepo`, BSL 1.1). The
GitLab mirror under `claude-managed/` is archived and read-only — do not close
milestones or issues there.
