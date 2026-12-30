FROM eclipse-temurin:21-jre-alpine

ARG VERSION=unknown

LABEL maintainer="bsnsoft.de"
LABEL description="MegaRepo - Affordable Artifact Repository Manager"
LABEL version="${VERSION}"

# Patch Alpine OS-level CVEs
RUN apk upgrade --no-cache

# The numbers are those of 0.11.0 and 0.12.0, to which the volumes belong. Without them the next free ones
# are taken, and they have changed once already: a package of Alpine brought a user of its own, and
# what 0.10.0 had stored was no longer writable. If one is taken, the build fails here.
RUN addgroup -S -g 102 megarepo && adduser -S -u 101 -G megarepo megarepo

WORKDIR /opt/megarepo

COPY megarepo-app/build/libs/megarepo.jar app.jar

RUN mkdir -p data/blobs/default && chown -R megarepo:megarepo /opt/megarepo

# The number, not the name: Kubernetes only believes that it is not root if it can see it.
USER 101:102

EXPOSE 8080

# /actuator/health is public and turns DOWN when the database is unreachable.
# BusyBox wget ships with the Alpine base image; curl does not.
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD wget -q -O /dev/null http://localhost:8080/actuator/health || exit 1

# The base image ships Temurin 21.0.13.1 or newer, which fixes CVE-2026-114938
# ("Java2Shell"), so the -XX:-UseBASE64Intrinsics mitigation is no longer needed.
# JAVA_OPTS (heap size, GC, ...) is read here; docker-compose.prod.yml, the Helm
# chart and the admin guide pass JVM options through it. exec keeps the JVM as
# PID 1 so it receives SIGTERM and shuts down gracefully.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar \"$@\"", "--"]
