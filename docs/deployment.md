# MegaRepo Deployment

## Docker Images

MegaRepo is published on [Docker Hub](https://hub.docker.com/r/bsnsoft/megarepo/tags) as
`bsnsoft/megarepo`, for everybody and without a login.

| Tag | What it is |
|---|---|
| `X.Y.Z` | A release. Run one of these |
| `X.Y.Z-N-g<commit>` | A build of the main branch, `N` commits after the tag |
| `latest` | The newest of all builds. It moves: any `docker compose pull` installs a new version and migrates the database, with or without a backup |

### Quick Start

Use `docker-compose.prod.yml` from the repository, or this short version of it:

```yaml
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
      - db
  db:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: megarepo
      POSTGRES_USER: megarepo
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    volumes:
      - pgdata:/var/lib/postgresql/data

volumes:
  megarepo-data:
  pgdata:
```

Create the password of the database before the first start:
`echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)" > .env`

The first start writes the initial password of `admin` to
`/opt/megarepo/data/admin.password`.

## Docker Hub Publishing

GitHub Actions builds and publishes the image: every push to `main` and every tag, once
the tests are green (`.github/workflows/ci.yml`, job `package`). The repository secrets
`DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` are required. How a release is made is in
[release-checklist.md](release-checklist.md).
