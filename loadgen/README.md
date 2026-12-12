# WhereUAt loadgen

Synthetic traffic for load tests (design §17): the **seeder** and **cleanup** (#18) and the WebSocket **simulator** (#19).

## Seeder and cleanup

| Command | What it does |
|---|---|
| `seed` | Writes `SEED_USERS` synthetic users and their groups straight to Redis, in the backend's key layout. 100k users take about 6 s on a laptop |
| `cleanup` | Deletes every synthetic key (`SCAN` on every node, `UNLINK` in batches) |

What gets seeded (design §17.2):

- Users `synth-000001…`: `status=ACTIVE`, `synthetic=true`, email `synth-…@loadtest.invalid` (a domain that can't receive mail), with their `username:` / `email:` index keys. All share one password hash, of `synthetic-load-test`.
- Groups `synth-g-000001…`: 2–12 members (about 6 on average). Each user is in 1–10 groups (about 3 on average). The first member is the owner and joined first. Each group has a random `synth-…` join code.
- Keys follow the backend exactly: `group:{id}` (hash tag), `group:{id}:members` (ZSET of join times), `user:{id}:groups`, `joincode:{code}`. This is the layout from the groups PR (#31); if it changes, the seeder must change with it.

Seeding refuses to run if synthetic users already exist; run `cleanup` first.

Cleanup only deletes keys built from `synth-` ids or codes, so real users' data is safe. First it removes memberships that cross between synthetic and real data (synthetic users in real groups, real users in synthetic groups), so real groups and users don't keep phantom entries. It doesn't find:

- groups that synthetic users create through the API, or join codes rotated through the API (they get backend ids and codes, not `synth-` ones);
- a `synth-g-…` id left in a real user's `user:{id}:groups` by an interrupted join (no matching membership to find it by; #24's reconciliation clears it);
- refresh tokens (keyed by token hash) if a synthetic user logged in with the password; those expire on their own.

To get access tokens for seeded users without logging in, use the backend's `POST /internal/test/tokens` (#6).

## Simulator

`simulate` connects seeded users to the backend over STOMP/WebSocket and behaves like the app (design §17.3):

- One virtual thread and one WebSocket per user. A location every 5 s, at a fixed cadence after a random 0–5 s start offset (per-message jitter would put gaps under the backend's 4 s throttle).
- Movement: 50 % stationary (±5 m GPS noise), 35 % walking (1.4 m/s), 15 % driving (10 m/s), between random waypoints in `SIM_BBOX`.
- `SIM_WATCHER_SHARE` of users keep one group map open, switching group every 1–5 min.
- Membership churn: leave a group and rejoin it 10–30 s later with its join code, through the real REST API.
- Connection churn: `SIM_RECONNECT_SHARE_PER_MINUTE` of users drop their connection each minute and reconnect with backoff (1 s → 30 s, plus jitter).

Each user's groups come from the same deterministic plan as the seeder, so **`SEED_USERS` and `SEED_RANDOM_SEED` must match the seeded data**, and Redis must match the plan: run `cleanup` and `seed` before each run. At the end of a run, users that are between leaving and rejoining rejoin immediately. Access tokens come from `POST /internal/test/tokens`, so the backend needs `LOADTEST_ENABLED=true`, the same `LOADTEST_SECRET`, and a `LOADTEST_TOKEN_TTL` longer than the run.

**What it measures.** When a user sends a location, every user in the same process watching one of its groups expects that exact position. Coordinates are rounded to 5 decimals like the backend does, so a received entry matches the one that was sent:

- latency (send → received by the watcher) as p50 / p95 / p99;
- lost updates (not received within 10 s) and out-of-order ones;
- connect time, failed connects, send errors and STOMP `ERROR` frames, with the most common failure reasons.

With several instances, only senders and watchers on the same instance are measured, so the numbers are a sample. It prints a line every 10 s and a summary against the client-side targets of §17.6 (latency p95 ≤ 1.5 s and p99 ≤ 3 s, failed connects, message errors and lost updates each < 0.1 %; lost is a share of expected deliveries). The exit code is 1 when a target is missed, or when nothing was measured (no watcher on this instance received a tracked location, e.g. `SIM_WATCHER_SHARE=0`).

**Capacity.** A user costs about 25 KB of heap. The JDK HTTP client's 16 KB socket and WebSocket buffers are set to 2 KB, because frames are under 2 KB. One instance with 1 vCPU / 2 GiB and `-XX:MaxRAMPercentage=75` (set in the image) held 25k connected users in a local test, at about 75 % CPU and 1.6 GiB. In that test the single local backend replica (main before #42) was the limit: its latency stayed under 300 ms up to about 20k users, then it saturated at about 16 cores.

## Run locally

Tests use Testcontainers, so Docker must be running:

```sh
cd loadgen
./mvnw test
```

Against the Redis from `backend/compose.yaml`:

```sh
./mvnw -q -DskipTests package
SEED_USERS=1000 java -jar target/loadgen-0.0.1-SNAPSHOT.jar seed
java -jar target/loadgen-0.0.1-SNAPSHOT.jar cleanup
```

Simulator against the compose stack. Start the backend with `LOADTEST_ENABLED=true` and `LOADTEST_SECRET` set, then run the simulator inside the compose network. Docker Desktop's port forwarding (`host.docker.internal`) refuses connections beyond about 2,000:

```sh
docker run --rm --network backend_default -e REDIS_HOST=redis -e SEED_USERS=2000 whereuat-loadgen seed
docker run --rm --network backend_default -e SEED_USERS=2000 -e SIM_API_URL=http://backend:8080 \
  -e LOADTEST_SECRET=... -e SIM_MINUTES=3 whereuat-loadgen simulate
```

As a container (the image runs `seed` by default):

```sh
docker build -t whereuat-loadgen .
docker run --rm -e REDIS_HOST=host.docker.internal whereuat-loadgen cleanup
```

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `REDIS_SSL` | `localhost`, `6379`, –, `false` | Redis connection |
| `REDIS_CLUSTER` | `false` | `true` for a clustered Redis (Azure Managed Redis with the OSS cluster policy) |
| `SEED_USERS` | `100000` | Number of synthetic users, at most 999,999 (ids have 6 digits) |
| `SEED_RANDOM_SEED` | `42` | Same seed, same group layout |
| `SEED_PASSWORD_HASH` | hash of `synthetic-load-test` | Argon2id hash shared by all synthetic users |
| `SIM_API_URL` | `http://localhost:8080` | Backend base URL (`http://backend` on the ACA internal ingress) |
| `LOADTEST_SECRET` | **required** for `simulate` | Secret for `/internal/test/tokens` |
| `SIM_FIRST_USER`, `SIM_USERS` | `0`, all seeded users | This instance simulates users `[SIM_FIRST_USER, SIM_FIRST_USER + SIM_USERS)`; split ranges across instances |
| `SIM_MINUTES` | `10` | Run length |
| `SIM_CONNECTS_PER_SECOND` | `500` | Ramp-up rate for first connects |
| `SIM_WATCHER_SHARE` | `0.10` | Share of users with a map open |
| `SIM_MEMBERSHIP_CHURN_PER_SECOND` | `1` | Leave + rejoin cycles started per second (0 turns it off) |
| `SIM_RECONNECT_SHARE_PER_MINUTE` | `0.01` | Share of users that drop and reconnect each minute |
| `SIM_BBOX` | `44.38,26.02,44.48,26.18` | minLat,minLng,maxLat,maxLng that users move in |

Running it in Azure (ACA jobs, Entra ID auth to Redis) is part of #15, #16, #20 and #22. Azure Managed Redis there has access keys disabled, so `REDIS_PASSWORD` won't connect: before #20 can run in Azure, the loadgen needs the same Entra token credentials provider #22 adds to the backend (`DefaultAzureCredential`, user = the job's managed identity object id). The simulator doesn't use Redis.
