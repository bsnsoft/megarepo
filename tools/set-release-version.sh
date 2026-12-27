#!/usr/bin/env bash
# Sets the released version that the Compose file, the Helm chart and the docs tell
# users to run. Part of every release, see docs/release-checklist.md.
#
#   ./tools/set-release-version.sh 0.12.0
#
# This is not the version of the source: that is `git describe`, in no file (docs/EGB.md).
# RecommendedVersionTest fails if a place is left out.
set -euo pipefail

VERSION=${1:?Usage: $0 X.Y.Z}
[[ $VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[a-z0-9.]+)?$ ]] || { echo "Not a release version: $VERSION" >&2; exit 1; }
cd "$(dirname "$0")/.."
export VERSION

perl -pi -e '
    s{(bsnsoft/megarepo:)\d+\.\d+\.\d+[\w.-]*}{$1$ENV{VERSION}}g;
    s{(MEGAREPO_VERSION(?::-|=))\d+\.\d+\.\d+[\w.-]*}{$1$ENV{VERSION}}g;
    s{^(appVersion: ")[^"]*}{$1$ENV{VERSION}};
' README.md DOCKER_README.md .env.example docker-compose.prod.yml app/helm/megarepo/Chart.yaml docs/*.md

git --no-pager diff --stat
