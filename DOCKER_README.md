# MegaRepo

**The affordable artifact repository manager.** Maven, PyPI, npm, NuGet, Docker, Raw — all in one.

[![License](https://img.shields.io/badge/license-BSL--1.1-blue)](https://bsnsoft.de/megarepo)

## Quick Start

```yaml
# docker-compose.yml
services:
  megarepo:
    image: bsnsoft/megarepo:0.13.0
    ports:
      - "8080:8080"
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/megarepo?stringtype=unspecified
      SPRING_DATASOURCE_USERNAME: megarepo
      SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    volumes:
      - megarepo-data:/opt/megarepo/data
    depends_on:
      db:
        condition: service_healthy
  db:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: megarepo
      POSTGRES_USER: megarepo
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    volumes:
      - pgdata:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U megarepo"]
      interval: 5s
      timeout: 5s
      retries: 5
volumes:
  megarepo-data:
  pgdata:
```

```bash
echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)" > .env
docker compose up -d
# Initial password of "admin", generated on the first start:
docker compose exec megarepo cat /opt/megarepo/data/admin.password
# Open http://localhost:8080, log in and choose your own password. The file is deleted then.
```

To set the initial password yourself, add
`MEGAREPO_SECURITY_DEFAULT_ADMIN_PASSWORD` to the environment. The key that signs
login tokens is generated too; it is kept in the database.

## Tags

Run a released version, as above, and follow the
[upgrade guide](https://github.com/bsnsoft/megarepo/blob/main/docs/upgrade-guide.md)
to get to the next one: a backup first, then the new tag. `latest` is the newest build of
the main branch. With it, any `docker compose pull` installs a new version and migrates
the database.

**Updating from a version with the password `admin123`?** Your login keeps
working, but the web UI asks for a new password. See the
[upgrade guide](https://github.com/bsnsoft/megarepo/blob/main/docs/upgrade-guide.md#default-credentials-removed).

## Features

- **6 formats**: Maven, PyPI, npm, NuGet, Docker, Raw
- **3 repo types**: Hosted, Proxy (with caching), Group
- **18 default repos** preconfigured on first startup
- **RBAC security** with JWT, LDAP support
- **Docker Registry V2** API compatible
- **Cleanup policies** with presets
- **Prometheus metrics** at `/actuator/prometheus`
- **Swagger API** at `/swagger-ui.html`
- **Zero CVEs** (Trivy verified)

## Pricing

**Free for everyone** below version 1.0. After 1.0: 600 EUR/year per company. Free forever for <50 employees, universities, testing.

## Links

- **Website**: [bsnsoft.de/megarepo](https://bsnsoft.de/megarepo)
- **Docs**: [bsnsoft.de/megarepo/docs](https://bsnsoft.de/megarepo/docs.html)
- **Company**: [bsnsoft.de](https://www.bsnsoft.de)
- **Support**: ticket@bsnsoft.de
