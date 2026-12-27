# npm Test Project

Tests MegaRepo as an npm registry (proxy + hosted).

## What this tests

- **Proxy**: `npm install` fetches packages (lodash, express) through MegaRepo's
  `npm-proxy` which proxies the npmjs.org registry.
- **Hosted**: `npm publish` pushes this package to `npm-hosted`.
- **Config**: `.npmrc` configures the MegaRepo registry and authentication.

## Prerequisites

- MegaRepo running at http://localhost:8080
- Repositories created via `../setup.sh`
- Node.js 18+ with npm installed

## Usage

```bash
# 1. Start MegaRepo
docker compose up  # from project root

# 2. Create repositories (.npmrc reads MEGAREPO_NPM_AUTH, see "Authentication")
export MEGAREPO_PASS='<password>'
export MEGAREPO_NPM_AUTH=$(printf '%s' "admin:$MEGAREPO_PASS" | base64)
cd test-projects && bash setup.sh

# 3. Install packages through proxy
cd npm
npm install

# 4. Verify the app works
npm test

# 5. Publish to hosted repo
npm publish --registry http://localhost:8080/repository/npm-hosted/

# 6. Verify published package
curl -u "admin:$MEGAREPO_PASS" http://localhost:8080/repository/npm-hosted/@megarepo-test/npm-test
```

## Authentication

The `.npmrc` file takes `_auth` from the environment variable `MEGAREPO_NPM_AUTH`,
the Base64 encoding of `user:password`:

```bash
export MEGAREPO_NPM_AUTH=$(printf '%s' "admin:$MEGAREPO_PASS" | base64)
```

## Troubleshooting

- If `npm install` fails with ECONNREFUSED, ensure MegaRepo is running.
- If `npm publish` fails with 401, check `MEGAREPO_NPM_AUTH`.
- If packages are not found through the proxy, ensure `npm-proxy` was created
  with the correct remote URL (https://registry.npmjs.org/).
