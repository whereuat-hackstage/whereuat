# WhereUAt backend

Spring Boot 4.2 / Java 25 service. It contains:

- **Authentication and email** (design doc [§11](../design/architecture.md#11-user-authentication-and-security)):
  sign-up with username, email and password, 6-digit email verification, login, rotating refresh tokens,
  password reset, and the email outbox.
- **Groups** (design doc [§6.3, §7](../design/architecture.md#7-groups-and-qr-codes)): create, join by QR
  code, leave or remove members, rotate the join code, at most 10 groups per user and 50 members per group.
- **Real time** (design doc [§8](../design/architecture.md#8-real-time-architecture)): STOMP over WebSocket for
  live locations, group events and presence, fanned out between replicas through Redis pub/sub.

All state lives in Redis; there is no relational database.

## Run locally

Prerequisites: JDK 25 and Docker.

| Command | What runs |
|---|---|
| `docker compose --profile app up --build` | Redis + Mailpit + backend container on `http://localhost:8080` |
| `./mvnw spring-boot:run` | Starts Redis + Mailpit from `compose.yaml`, backend runs on the host (profile `local`) |
| `./mvnw test` | Integration tests against a throw-away Redis (Testcontainers) |

Verification and reset emails are delivered to **Mailpit**: <http://localhost:8025>.

Stop everything with `docker compose --profile app down` (add `-v` to also delete Redis data).

### Two replicas

To try cross-replica delivery, run two backends against the same Redis. They need the same JWT key pair
(see [Configuration](#configuration)) so each accepts the other's tokens:

```sh
docker compose up -d redis mailpit
./mvnw -DskipTests package
export EMAIL_MODE=log WHEREUAT_CODE_SECRET=local-dev-code-secret-change-me \
  WHEREUAT_JWT_PRIVATE_KEY="$(cat jwt-private.pem)" WHEREUAT_JWT_PUBLIC_KEY="$(cat jwt-public.pem)"
SERVER_PORT=8080 java -jar target/backend-0.0.1-SNAPSHOT.jar &
SERVER_PORT=8081 java -jar target/backend-0.0.1-SNAPSHOT.jar &
```

A client on `:8080` watching a group then sees members who send their location to `:8081`.

## Endpoints

| Method | Path | Notes |
|---|---|---|
| POST | `/auth/register` | `{username, email, password}` → `202`; sends a code. Language from `Accept-Language` (`en`, `ro`). `409 EMAIL_TAKEN` if the email has an account, even an unverified one |
| POST | `/auth/verify-email` | `{email, code}` → tokens |
| POST | `/auth/resend-verification` | `{email}` → always `202` |
| POST | `/auth/login` | `{identifier, password}` (username or email) → tokens; `403 EMAIL_NOT_VERIFIED` if pending |
| POST | `/auth/refresh` | `{refreshToken}` → new tokens; reusing an old token revokes the whole family |
| POST | `/auth/logout` | `{refreshToken}` |
| POST | `/auth/forgot-password` | `{email}` → always `202`; sends a reset code |
| POST | `/auth/reset-password` | `{email, code, newPassword}`; revokes all sessions |
| GET / DELETE | `/me` | Bearer token required. `DELETE` also leaves every group and the festival heatmap |
| PUT / DELETE | `/me/phone` | `{phone}` → stored as E.164 (`+40712345678`; spaces, dashes and a `00` prefix accepted), `400 INVALID_PHONE` otherwise. Group members see it, for location by SMS |
| POST | `/groups` | `{name}` → `201` with `{id, name, joinCode, ownerId, memberCount, createdAt}`; `409 GROUP_LIMIT_REACHED` past 10 groups |
| GET | `/me/groups` | The user's groups, with the current `joinCode` |
| GET | `/groups/{id}` | Members (oldest first) with username, `phone` (or `null`), `joinedAt` and latest location; `404 GROUP_NOT_FOUND` for non-members |
| POST | `/groups/join/{joinCode}` | Join by scanned QR; no-op if already a member. `404 JOIN_CODE_NOT_FOUND`, `409 GROUP_FULL` / `GROUP_LIMIT_REACHED` |
| DELETE | `/groups/{id}/members/{userId}` | Leave (yourself) or remove a member (owner only, `403 NOT_GROUP_OWNER`) |
| POST | `/groups/{id}/join-code` | Rotate the join code (owner only); the old QR stops working |
| GET | `/festival/heatmap` | `[{h3, lat, lng, people}]`: festival cells (Uber H3 hexagons, resolution 11, ~29 m sides) with at least 3 people in the last 5 minutes, with their H3 address and centre; recomputed every 30 s, `[]` before the first run. Area and resolution: `whereuat.festival` in `application.yaml` (design §8.7) |
| GET | `/.well-known/jwks.json` | Public ES256 key (for the QR Function) |
| GET | `/actuator/health/{liveness,readiness}` | Probes |
| POST | `/internal/test/tokens` | **Load tests only.** Not exposed unless `LOADTEST_ENABLED=true`; without the right secret every call is 401. Header `X-Loadtest-Secret`, body `{userIds}` (max 1000) → access tokens; refuses any user that isn't an active `synth-*` user with `synthetic=true` |

Responses use `{ "success": bool, "error": "CODE" | null, "data": ... }`.

### Real time (STOMP on `/ws`)

Connect with the access token in the STOMP `CONNECT` header `Authorization: Bearer …`, subscribe to
`/user/queue/locations`, then subscribe to `/topic/group.{id}` while that group's map is open.

| Destination | Direction | Content |
|---|---|---|
| `/app/location` | send | `{lat, lng, acc?, bat?}`; at most one every 4 s is accepted |
| `/user/queue/locations` | receive | `[{groupIds, userId, lat, lng, acc?, bat?, ts, online?}]`: the snapshot when a map opens (with `online`), then at most one frame per second with the members who moved |
| `/topic/group.{id}` | receive | `{type, groupId, userId}`: `member.joined`, `member.left`, `member.online`, `member.offline`, `group.joinCodeRotated`, `group.deleted` |
| `/user/queue/events` | receive | `{type: "group.removed", groupId, userId}` when you leave or are removed from a group (or it's deleted) while its map is open: the server drops your subscription to its topic |

Logout closes that session's sockets, and password reset and account deletion all of the user's, on every replica
with close code `4001` (`SESSION_REVOKED`); their access tokens are refused at `CONNECT` from then on. A socket is
also closed with `4002` (`TOKEN_EXPIRED`) once its access token expires. Either way the app should refresh its
tokens (or sign in again) before reconnecting. Only members can
subscribe to a group's topic. Locations are only published for groups someone is watching,
on any replica.

Rate limits are per account (login attempts, codes per hour, guesses per code). Per-IP throttling is
left to the deployment edge. Access tokens are stateless: after logout or a password reset they stay
valid until they expire (15 min); refresh tokens are revoked immediately.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `REDIS_SSL` | `localhost`, `6379`, –, `false` | Redis connection |
| `REDIS_AUTH` | `password` | `entra`: authenticate to Azure Managed Redis with the managed identity in `AZURE_CLIENT_ID` (Entra ID token, renewed and re-sent to open connections before it expires). Access keys are disabled on the cache |
| `REDIS_CLUSTER_ANNOUNCED_HOST` | – | AMR OSS cluster only: the cache host name. Shards are advertised by IP, which their TLS certificate doesn't name, so every advertised address is mapped to this host with the shard's port |
| `SPRING_DATA_REDIS_CLUSTER_NODES` | – | `host:port` of a clustered Redis (AMR OSS cluster policy). Switches to the cluster-aware client; `REDIS_HOST`/`REDIS_PORT` are then ignored |
| `REDIS_SHARDED_PUBSUB` | `false` | `SPUBLISH`/`SSUBSCRIBE` between replicas. Needs the AMR OSS cluster policy; leave off with the Enterprise policy |
| `WHEREUAT_CODE_SECRET` | **required** (set in `local` profile and compose) | HMAC key for stored verification codes |
| `WHEREUAT_JWT_PRIVATE_KEY`, `WHEREUAT_JWT_PUBLIC_KEY` | – | EC P-256 key pair (PKCS#8 / X.509 PEM). Required outside local runs |
| `WHEREUAT_JWT_ALLOW_EPHEMERAL_KEY` | `false` | Generate a throw-away key when none is set (local only) |
| `EMAIL_MODE` | **required** (set in `local` profile and compose) | `log` (codes in the log), `smtp` (Mailpit), `acs` (Azure Communication Services). Any other value registers no sender (tests plug in their own) |
| `EMAIL_FROM` | `no-reply@whereuat.local` | Sender address |
| `LOADTEST_ENABLED` | `false` | Registers `/internal/test/tokens`. Turn on only during a load-test run, and only on a separate internal-ingress app, never the public backend (#15) |
| `LOADTEST_SECRET` | – | Shared secret for that endpoint, ≥ 32 chars; startup fails without it when enabled |
| `LOADTEST_TOKEN_TTL` | `2h` | Lifetime of minted tokens, at most `24h` |
| `EMAIL_MAX_PER_MINUTE` | `5` | Mailer send rate (ACS Azure-managed domain limit) |
| `SMTP_HOST`, `SMTP_PORT` | `localhost`, `1025` | Used when `EMAIL_MODE=smtp` |
| `ACS_ENDPOINT` / `ACS_CONNECTION_STRING` | – | Used when `EMAIL_MODE=acs` (endpoint uses the managed identity) |

Generate a key pair for a shared environment:

```sh
openssl ecparam -name prime256v1 -genkey -noout | openssl pkcs8 -topk8 -nocrypt -out jwt-private.pem
openssl ec -in jwt-private.pem -pubout -out jwt-public.pem
```

## Code layout

```
src/main/java/app/whereuat/
├── auth/       controllers, AuthService, JWT keys/tokens, refresh tokens, codes, Argon2id, security config
├── email/      Redis-stream outbox, single-leader MailerWorker, Thymeleaf renderer, log/smtp/acs senders
├── user/       User model, RedisUserStore, /me
├── group/      Groups, join codes, membership (RedisGroupStore Lua scripts), GroupController, GroupEvent
├── location/   /app/location ingest (throttle, loc:{id} writes) and the map snapshot
├── realtime/   STOMP config and guard, Redis pub/sub backplane, watch registry, coalescer, presence, membership cache
├── festival/   Crowd heatmap: festival area and H3 grid, presence store, single-leader HeatmapWorker, endpoint
├── ratelimit/  Redis fixed-window rate limiter
└── common/     response envelope, errors, clock
```
