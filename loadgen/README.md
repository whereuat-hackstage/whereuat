# WhereUAt loadgen

Synthetic traffic for load tests (design §17). For now: the **seeder** and **cleanup** (#18). The WebSocket simulator (#19) will live here too.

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

Running it in Azure (job, Entra ID auth to Redis) is part of #15, #16 and #22. Azure Managed Redis there has access keys disabled, so `REDIS_PASSWORD` won't connect: before #20 can run in Azure, the loadgen needs the same Entra token credentials provider #22 adds to the backend (`DefaultAzureCredential`, user = the job's managed identity object id).
