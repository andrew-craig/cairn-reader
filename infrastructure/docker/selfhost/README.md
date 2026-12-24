# Cairn Self-Hosted

Run all Cairn backend services in a single container alongside PostgreSQL. No Vault, no multi-container orchestration — just two containers.

## Quick Start

```bash
cd infrastructure/docker/selfhost

# 1. Configure
cp .env.example .env
# Edit .env and set DB_PASSWORD to something secure

# 2. Start
docker compose up -d --build

# 3. Verify
curl http://localhost:8099/health/ready
```

## What's Included

The single `cairn` container runs:

- **User Service** — registration, login, JWT authentication
- **Content Service** — article storage and management
- **RSS Ingest** — feed subscriptions, polling, and content extraction
- **Email Ingest** — email-to-article pipeline

All background workers (feed polling, outbox delivery, cleanup jobs) run as goroutines within the same process.

The image also bundles the web app (built from `apps/web`, served from `/app/web`). The binary serves it for any request that is not an `/api/` or `/health/` route, so the stack serves both the API and the UI on port 8099.

## Building From Source

By default the stack pulls the pre-built `cairn-selfhost` image from GHCR (the Build Selfhost workflow publishes `linux/arm64` only, so on an amd64 host build from source as below). To
test local code changes before they are published, build the image from source
with the `docker-compose.build.yml` override. The consolidated binary compiles
every backend service, so a local build picks up changes anywhere in the repo
(including the email-ingest pipeline).

```bash
make build-local   # build the cairn-selfhost image from local source
make up-local      # build, then start the stack using the local image
```

Equivalent without the Makefile:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
```

The default `docker compose up -d` (and `make up`) is unchanged and still pulls
the remote image.

## Architecture

```
┌─────────────────┐     ┌──────────────────┐
│  cairn (:8099)  │────▶│  cairn-db (:5432) │
│                 │     │  PostgreSQL       │
│  All 4 services │     │  4 logical DBs    │
│  All workers    │     └──────────────────┘
│  Single binary  │
└─────────────────┘
```

JWT keys are auto-generated on first start and persisted in the `cairn_data` volume.

## Configuration

All settings go in `.env`. Only `DB_PASSWORD` is required. See `.env.example` for the full list.

`docker-compose.yml` does not use `env_file`: only the variables named in its `environment:` block reach the `cairn` container. Settings that `.env.example` lists but the compose file does not forward (`JWT_ACCESS_EXPIRY`, `JWT_REFRESH_EXPIRY`, `INTERNAL_API_KEY`, `BCRYPT_COST`, `LOG_LEVEL`, `LOG_FORMAT`, `WEB_DIR`) take effect only if you add them to that block.

| Variable | Default | Description |
|----------|---------|-------------|
| `DB_PASSWORD` | *(required)* | PostgreSQL password |
| `DB_USER` | `cairn` | PostgreSQL user |
| `CAIRN_VERSION` | `latest` | Published image tag to run (see [Versioning & Releases](#versioning--releases)) |
| `PORT` | `8099` | Host port published for the app (the container always listens on 8099) |
| `INGEST_API_KEY` | *(generated each start)* | Email ingest API key for the Cloudflare Email Worker, upserted as `selfhost-default`; set a stable value |
| `EMAIL_DOMAIN` | `read.cairnapp.com` | Domain for email ingestion |
| `JWT_ACCESS_EXPIRY` | `15m` | Access token lifetime (not forwarded by compose, see above) |
| `JWT_REFRESH_EXPIRY` | `720h` | Refresh token lifetime, 30 days (not forwarded by compose, see above) |

Two auth settings are fixed in this build: new passwords need at least 8 characters with an uppercase letter, a lowercase letter, a digit and a special character (existing passwords keep working), and `/api/v1/auth/*` allows 10 requests per minute per client IP.

### PostgreSQL tuning

The `cairn-db` container ships with lightweight defaults suited to a small
host (e.g. a 1 GB VPS or Raspberry Pi). Override any of these via `.env`:

| Variable | Default | Description |
|----------|---------|-------------|
| `POSTGRES_MAX_CONNECTIONS` | `20` | Max concurrent backend connections |
| `POSTGRES_SHARED_BUFFERS` | `16MB` | Shared buffer cache |
| `POSTGRES_WORK_MEM` | `512kB` | Per-operation sort/hash memory |
| `POSTGRES_MAINTENANCE_WORK_MEM` | `16MB` | Memory for VACUUM / index builds |
| `POSTGRES_EFFECTIVE_CACHE_SIZE` | `128MB` | Planner hint for OS page cache |
| `POSTGRES_WAL_BUFFERS` | `512kB` | WAL write buffer |
| `POSTGRES_MIN_WAL_SIZE` | `32MB` | WAL recycling floor |
| `POSTGRES_MAX_WAL_SIZE` | `256MB` | WAL recycling ceiling |
| `POSTGRES_SHM_SIZE` | `64mb` | Container `/dev/shm` size |
| `DB_MAX_CONNS` | `3` | Per-service client pool cap |
| `DB_MIN_CONNS` | `1` | Per-service idle pool floor |

The four services share one Postgres instance, so the sum of `DB_MAX_CONNS`
across services (default `4 × 3 = 12`) must stay under
`POSTGRES_MAX_CONNECTIONS`. If you raise one, raise the other.

## Data & Backups

Two Docker volumes store persistent data:

- `cairn_db_data` — PostgreSQL data
- `cairn_data` — JWT keys

**Backup the database:**

```bash
docker compose exec cairn-db pg_dumpall -U cairn > backup.sql
```

**Restore:**

```bash
docker compose exec -i cairn-db psql -U cairn -d postgres < backup.sql
```

**Automate it:** `scripts/backup.sh` wraps the command above with gzip and
30-day retention. Schedule it with cron, e.g. nightly at 2am:

```bash
0 2 * * * BACKUP_DIR=/home/operator/cairn-backups /home/operator/cairn-reader/infrastructure/docker/selfhost/scripts/backup.sh >> /home/operator/cairn-backups/backup.log 2>&1
```

## TLS / HTTPS

The selfhost binary listens on plain HTTP (port 8099 by default). **You must place a TLS-terminating reverse proxy in front of it** before exposing it to the internet.

Each internal service enforces HTTPS by inspecting the `X-Forwarded-Proto` header — the same mechanism used in the multi-container production deployment (where Caddy sets that header). The selfhost binary sets `X-Forwarded-Proto: https` in its middleware layer to satisfy this check, mirroring what a real proxy would do. If your proxy already sets the header, the binary's default is skipped (`if` guard on the header value).

**Example nginx config (minimal):**

```nginx
server {
    listen 443 ssl;
    server_name cairn.example.com;

    ssl_certificate     /etc/ssl/certs/cairn.crt;
    ssl_certificate_key /etc/ssl/private/cairn.key;

    location / {
        proxy_pass http://localhost:8099;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $remote_addr;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

Keep the `X-Forwarded-For` line. Sign-in is limited to 10 auth requests per minute per client IP, and Cairn takes that IP from this header. Without it, all your users share one limit. Don't use `$proxy_add_x_forwarded_for`: it keeps an address the client made up, which gets around the limit. If Cloudflare is in front of nginx, also set nginx's `set_real_ip_from` and `real_ip_header CF-Connecting-IP`, or everyone behind the same Cloudflare address shares a limit.

**Example Caddy config (automatic TLS via Let's Encrypt):**

```caddyfile
cairn.example.com {
    reverse_proxy localhost:8099
}
```

Caddy sets `X-Forwarded-For` by itself. If another proxy, such as Cloudflare, is in front of Caddy, add its addresses to Caddy's [`trusted_proxies`](https://caddyserver.com/docs/caddyfile/options#trusted-proxies), or Caddy replaces the client's address with that proxy's.

> **Why not terminate TLS inside the binary?** TLS certificate lifecycle (renewal, rotation, ACME) is a solved problem for dedicated tools like Caddy and nginx. Keeping the binary plain-HTTP preserves operator flexibility and matches how every other service in this project is deployed.

## API Endpoints

All services share port 8099:

| Prefix | Service |
|--------|---------|
| `/api/v1/auth/*` | User Service |
| `/api/v1/user/*` | User Service |
| `/api/v1/content/*` | Content Service |
| `/api/v1/internal/content/*` | Content Service |
| `/api/v1/source/rss/*` | RSS Ingest |
| `/api/v1/source/email/*` | Email Ingest |
| `/api/v1/internal/source/email/*` | Email Ingest (service-to-service) |
| `/health/live` | Liveness check |
| `/health/ready` | Readiness check (includes DB) |
| everything else | Bundled web app (SPA fallback) |

The `/api/v1/internal/*` and `/api/v1/source/rss/*` routes are service-to-service and are authenticated with `INTERNAL_API_KEY`. The multi-container Caddyfile returns 404 for them; the selfhost binary does not, so consider blocking them at your reverse proxy.

## Versioning & Releases

Published images are tagged from git tags using [SemVer](https://semver.org/).
Pushing a `vMAJOR.MINOR.PATCH` tag triggers the **Build Selfhost** workflow,
which publishes the image to GHCR with these tags:

| Git tag | Image tags produced |
|---------|---------------------|
| `v1.2.3` | `1.2.3`, `1.2`, `1`, `latest`, `sha-<commit>` |
| *(push to `main`)* | `main`, `latest`, `sha-<commit>` |

Pin `CAIRN_VERSION` in `.env` to control how aggressively you upgrade:

- `CAIRN_VERSION=1.2.3` — exact release, never moves
- `CAIRN_VERSION=1.2` — latest patch within the 1.2 line
- `CAIRN_VERSION=1` — latest minor+patch within v1
- `CAIRN_VERSION=latest` (default) — newest build, including `main`

The running version is baked into the binary and reported at `/health/live`
(and via `cairn-selfhost --version`). The workflow passes the GitHub Actions
run number as the build `VERSION`, so the reported value is a build number
rather than the SemVer tag:

```bash
curl -s http://localhost:8099/health/live | jq .version   # e.g. "142"
```

**Cutting a release** (maintainers):

```bash
git tag -a v1.2.3 -m "Cairn v1.2.3"
git push origin v1.2.3
```

## Upgrading

```bash
docker compose pull   # if using published images
# or
docker compose up -d --build  # if building from source
```

To move to a specific release, set `CAIRN_VERSION` in `.env` first, then
`docker compose pull && docker compose up -d`.

Database migrations run automatically on startup.

## Troubleshooting

**Check logs:**

```bash
docker compose logs -f cairn
```

**Check health:**

```bash
curl -s http://localhost:8099/health/ready | jq
```

**Reset everything:**

```bash
docker compose down -v  # removes volumes — all data lost
docker compose up -d --build
```
