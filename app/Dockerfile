FROM eclipse-temurin:21-jre-alpine

ARG VERSION=unknown

LABEL maintainer="bsnsoft.de"
LABEL description="MegaRepo - Affordable Artifact Repository Manager"
LABEL version="${VERSION}"

# Patch Alpine OS-level CVEs
RUN apk upgrade --no-cache

RUN addgroup -S megarepo && adduser -S megarepo -G megarepo

WORKDIR /opt/megarepo

COPY megarepo-app/build/libs/megarepo.jar app.jar

RUN mkdir -p data/blobs/default && chown -R megarepo:megarepo /opt/megarepo

USER megarepo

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
