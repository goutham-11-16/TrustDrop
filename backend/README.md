# TrustDrop Backend

REST API, identity & trust enforcement, rotating refresh tokens, WebSocket presence hub, PairDrop-compatible WebRTC signalling server, and ephemeral TURN credential generator for TrustDrop.

## Local Quickstart (Zero External DB Required)

Runs immediately on Node 22 using built-in SQLite (`./data/trustdrop.db`):

```bash
cd backend
npm install
npm start
```

Server endpoints:
- Health (includes DB ping): `GET http://localhost:3000/api/v1/health`
- WebSocket Signalling & Presence: `ws://localhost:3000/ws` authenticated via `Authorization: Bearer <JWT>` header (preferred) or `?token=<JWT>`.

## Automated Tests & Verification Scripts

```bash
cd backend
npm test              # Unit + security + route integration suites
npm run smoke         # Live server HTTP/WS smoke test
npm run test:features # End-to-end feature & binary file exchange test
npm run test:all      # Runs all three suites above
```

## Auth, Token Lifecycle & Security Controls

1. **Short-Lived Access JWT + Refresh Token Rotation**:
   - `POST /api/v1/auth/register`, `POST /api/v1/auth/verify`, `POST /api/v1/devices`, and `GET /api/v1/devices/tv-pair/session/:pairToken` issue a short-lived access JWT (`TOKEN_TTL_SECONDS=900`, 15 minutes) plus an opaque rotating `refreshToken` (`REFRESH_TOKEN_TTL_SECONDS=2592000`, 30 days).
   - `POST /api/v1/auth/refresh` rotates the refresh token and revokes the entire token family immediately if reuse is detected.
   - `POST /api/v1/auth/logout` revokes the current access JWT `jti` (`revoked_tokens`), revokes active refresh tokens for the device, and closes its WebSocket.
2. **Contact Request TTL & Pagination**:
   - Pending trust requests expire automatically after 7 days (`CONTACT_REQUEST_TTL_SECONDS=604800`); expired requests return `410 Contact request expired` and are purged on reads/cleanup.
   - `GET /api/v1/contacts?limit=100&offset=0` supports bounded pagination (`total`, `limit`, `offset`, `hasMore`).
3. **Transfer Metadata Bounds & Structured JSON Logs**:
   - `fileSizeBytes` is capped at `50 GiB`; `POST /api/v1/transfers/history` is idempotent on `transferId`.
   - Requests emit single-line JSON logs with `requestId`, `method`, `path`, `status`, and `durationMs` (set `DISABLE_REQUEST_LOGS=true` to silence).
4. **Production Hardening (`NODE_ENV=production`)**:
   - Fails fast if `TOKEN_SECRET` is missing, `< 32` chars, or a known placeholder, or if `CORS_ORIGINS` contains `*`.
   - `DATABASE_URL` non-localhost PostgreSQL connections enforce `rejectUnauthorized: true` (provide `PG_CA_CERT` for private CAs).
   - `TRUST_PROXY` defaults to `false` (enable `TRUST_PROXY=1` only behind a sanitizing reverse proxy).
   - Rate limits: `/users/lookup` (`15 req/min`), `/auth`, `/usernames`, `/devices/tv-pair` (`30 req/min`), `/api/v1` (`180 req/min`). WebSocket caps: `128 KiB` `maxPayload`, Zod frame/payload schemas, `3` sockets/device (`15`/user), and `250` frames/`5s`.
5. **Containers**: Run via `docker compose up --build` (requires `TOKEN_SECRET` env var). `Dockerfile` runs as non-root `node` with a `/api/v1/health` `HEALTHCHECK`.
