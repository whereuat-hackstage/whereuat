# WhereUAt — Architecture Proposal

> Status: **Draft** · Branch: `alexaelenei/architecture-proposal` · Last updated: 2026-12-12

## 1. Overview

WhereUAt is a "Find My iPhone"-style application. Users belong to **groups** and see the
live location of every other member of their groups in real time. Users join a group by
**scanning the group's QR code** — there is no invite or approval flow; scanning joins
immediately.

> **Demonstrator:** WhereUAt is a demonstrator. Only a handful of real accounts are
> expected; the 100k-user scale is proven with **synthetic traffic** for load and
> performance testing, and synthetic users also provide live background movement during
> demos (§17).

The system runs on Azure:

- **Backend** — Spring Boot container on **Azure Container Apps** (ACA).
- **In-memory data store** — **Azure Managed Redis** (AMR).
- **QR code generation** — **Azure Functions**.

We launch with **one backend replica**, but every design decision below assumes **N
stateless replicas**. Scaling out must be a configuration change, not a redesign.

> **⚠️ Budget and lifetime constraints (hard limits)**
>
> - **Total infrastructure budget: €130**, covering everything generated for this project
>   (compute, Redis, Functions, registry, monitoring, bandwidth).
> - **Lifetime: at most 3–4 days** from 2026-12-12. All Azure resources are deleted by
>   **2026-12-16** at the latest.
> - So the budget is **~€130 / 96 h ≈ €1.35 per hour**. The design aims to be **as cheap
>   as possible** (≈ €0.18/h idle, ≈ €1.04/h at the 100k-user peak) while still
>   supporting 100k users. See §16 for the full cost model and guardrails.

> **⚠️ Infrastructure as code (hard rule)**
>
> - **All production Azure infrastructure is defined in Bicep** under `infra/` and deployed
>   only from those templates (`azd provision` / `az deployment group create`), locally or
>   from CI (#16).
> - This covers every resource *and* its configuration: SKUs and scale settings, Redis
>   persistence and cluster policy, managed identities and role assignments, Key Vault,
>   lifecycle rules, alerts, the Cost Management budget, and the load-test ACA Jobs.
> - **No production resource is created or changed in the portal or with ad-hoc CLI
>   commands.** A change means editing the Bicep and redeploying. Scaling up for a load test
>   (Redis B1 → B3, more replicas) is a parameter change in Bicep, and so is scaling back.
> - Allowed outside Bicep: data-plane operations (Redis import/export, setting secret
>   *values* in Key Vault so they never live in the repo), one-time subscription setup
>   (resource provider registration, §16.5), and teardown (`azd down --purge`, §16.6).

### Goals

- Real-time location sharing over WebSockets with low latency.
- No relational database; all data in memory (Redis), small footprint per user.
- Horizontal scalability: any client can connect to any replica.
- Target: **100k users**, designed for all of them online at once, each sending a
  location update **every 5 s**, and each in **at most 10 groups** (see §9).
- Sign-up with username, email and password, with **email confirmation** required
  before use (§11).
- Stay within **€130 total** for the **3–4 day** lifetime (§16).

### Non-goals (for now)

- Location history / trails.
- Invites, approvals, expiring or limited-use join links.
- Multi-region active-active deployment.
- Zone redundancy and app-tier high availability. Not affordable within the budget and
  not needed for a 3–4 day deployment.

## 2. Repository layout

```
whereuat/
├── mobile/      Expo (SDK 58) + TypeScript app
├── backend/     Java 25 + Spring Boot 4.2 service (container)
├── functions/   Azure Functions app (QR code generation, hourly Redis export)
├── loadgen/     Synthetic traffic: seeder + Java WebSocket simulator (§17)
├── infra/       Bicep templates + azd config: all production Azure infrastructure
├── design/      Design documents (this file)
├── .gitignore
└── README.md
```

## 3. Azure topology

```mermaid
flowchart LR
    subgraph Clients
        M[Mobile app<br/>Expo]
    end

    subgraph Azure[Azure - Sweden Central - single resource group]
        subgraph ACA[Container Apps environment - Consumption]
            B1[Backend replica 1]
            B2[Backend replica 2]
            BN[Backend replica max 3]
        end
        F[Azure Function<br/>QR generator]
        R[(Azure Managed Redis<br/>Balanced B1, HA, RDB hourly)]
        ST[(Blob Storage<br/>hourly Redis exports)]
        KV[Key Vault]
        ACR[Container Registry<br/>Basic]
        AI[Application Insights<br/>+ Log Analytics, capped]
        ACS[Communication Services<br/>Email]
    end

    M -- HTTPS REST / WSS --> ACA
    M -- HTTPS GET QR --> F
    ACA -. verification emails .-> ACS
    B1 & B2 & BN <-- data + pub/sub --> R
    B1 & B2 & BN -. secrets .-> KV
    F -. public key .-> KV
    F -. hourly export trigger .-> R
    R -. RDB export .-> ST
    ACR -. image .-> ACA
    ACA & F -. telemetry .-> AI
```

All resources live in **one resource group** (`rg-whereuat`) in **Sweden Central**, the
cheapest nearby EU region for both AMR and ACA requests. Every resource is tagged
`expiresOn=2026-12-16`, and every resource below is defined in the Bicep templates under
`infra/` (see the infrastructure-as-code rule in §1).

| Component                  | Azure service / SKU                                  | Notes                                                                 |
| -------------------------- | ---------------------------------------------------- | --------------------------------------------------------------------- |
| Backend API + WebSockets   | Azure Container Apps, **Consumption** plan           | Ingress with WebSockets enabled; min 1 / **max 3** replicas (cost ceiling) |
| Data store + pub/sub       | Azure Managed Redis, **Balanced B1, HA on**          | Clustered, Entra ID auth, public endpoint + TLS; **RDB snapshot every 60 min** (§6.4); scale up to B3 only for load tests |
| Redis backups              | Blob Storage (Standard LRS, Hot) + timer-triggered Function | **Hourly export** of the Redis database, 24 h retention (§6.4) |
| QR generation              | Azure Functions (**Flex Consumption**, no always-ready instances) | Stateless HTTP trigger; covered by the free grant          |
| Images                     | Azure Container Registry **Basic**                   | Pulled by ACA via managed identity                                    |
| Secrets / keys             | Azure Key Vault (Standard)                           | JWT signing key; costs cents at this volume                           |
| Verification emails        | Azure Communication Services + Email Communication Service | Pay per email (~€0.00023); custom domain + quota increase for real users (§11.3) |
| Observability              | Application Insights + Log Analytics                 | Sampling on, **daily ingestion cap 1 GB**                             |
| ~~Private endpoints, VNet~~ | —                                                   | **Dropped for cost** (€0.09/h each); Entra ID auth + TLS instead     |
| ~~Edge (Front Door + WAF)~~ | —                                                   | **Dropped for cost**; not needed for a 3–4 day deployment            |

> **Why Azure Managed Redis:** it is Azure's current managed in-memory offering. Azure
> Cache for Redis (Basic/Standard/Premium) retires on 2028-09-30 and its Enterprise tiers on
> 2027-03-31. AMR is **clustered by default**, which the data model below accounts for.

## 4. Tech stack

### Backend

| Concern            | Choice                                                         |
| ------------------ | -------------------------------------------------------------- |
| Language / runtime | Java 25 (LTS), virtual threads enabled                         |
| Framework          | Spring Boot 4.2.0 (Spring Framework 7)                         |
| Build / packaging  | Maven (`./mvnw`), container image via Buildpacks or Dockerfile |
| Real-time          | Spring WebSocket + STOMP (per-replica simple broker) + Redis pub/sub backplane |
| Data access        | `spring-boot-starter-data-redis` (Lettuce, cluster-aware)      |
| Auth               | Self-issued JWT (**ES256**), Spring Security, Argon2id passwords, email verification (§11) |
| Email              | `azure-communication-email` + `azure-identity` (managed identity) |
| Observability      | Actuator + OpenTelemetry → Application Insights                |
| Local dev infra    | `compose.yaml` + `spring-boot-docker-compose` (Redis locally)  |

Starter dependencies: `web`, `websocket`, `security`, `oauth2-resource-server` (JWT
decoding), `validation`, `data-redis`, `actuator`, `docker-compose`, `devtools`. Extra:
`org.bouncycastle:bcprov-jdk18on` (Argon2), `com.azure:azure-communication-email`,
`com.azure:azure-identity`.

### QR Function

| Concern   | Choice                                                  |
| --------- | ------------------------------------------------------- |
| Runtime   | Azure Functions, Java 25 isolated worker, Flex Consumption |
| Library   | ZXing (`com.google.zxing:core`, `javase`)               |
| Trigger   | HTTP                                                    |

### Mobile

| Concern          | Choice                                                     |
| ---------------- | ---------------------------------------------------------- |
| Framework        | Expo SDK 58 (React Native 0.88), TypeScript                |
| Template         | `default` (Expo Router, file-based navigation)             |
| Runtime          | Development builds (`expo-dev-client`) — required for background location |
| Location         | `expo-location` + `expo-task-manager`                      |
| Maps             | `react-native-maps`                                        |
| QR display       | PNG from the QR Function, **cached on device** with `expo-file-system`, rendered with `expo-image` (§7.3) |
| QR scanning      | `expo-camera` (built-in barcode scanning)                  |
| Deep links       | `expo-linking` with scheme `whereuat://`                   |
| Real-time        | `@stomp/stompjs`                                           |
| State            | Zustand (live data) + TanStack Query (REST)                |
| Token storage    | `expo-secure-store`                                        |
| Auth screens     | Sign up, Verify email (6-digit code, `textContentType="oneTimeCode"`), Log in, Forgot password |

## 5. Design principles for multi-replica

1. **Replicas are stateless.** Anything that must be visible to another replica lives in
   Redis. In-process memory is used only for (a) the replica's own connections and
   (b) caches that can be rebuilt or invalidated.
2. **Any client can connect to any replica.** No session affinity required. Group fan-out
   crosses replicas through Redis pub/sub.
3. **Clients are the recovery mechanism.** On disconnect (deploy, scale-in, crash) clients
   reconnect with exponential backoff + jitter and receive a fresh snapshot.
4. **Avoid cross-slot atomicity.** AMR is clustered; keys for a user and a group live on
   different shards. Writes are ordered and idempotent instead of relying on `MULTI/EXEC`.
5. **Bounded fan-out.** Users are limited to 10 groups and groups to 50 members, and
   outbound location frames are coalesced per user (§9.3), so cost per location update is
   bounded.

## 6. Data model (Azure Managed Redis)

### 6.1 Where each piece of data lives

| Data                              | Where                                    | Lifetime                              |
| --------------------------------- | ---------------------------------------- | ------------------------------------- |
| Users                             | Redis hash                               | Persistent                            |
| Groups, join codes                | Redis hash / string                      | Persistent                            |
| Memberships                       | Redis sets                               | Persistent                            |
| Latest location per user          | Redis hash with TTL                      | Ephemeral (TTL 24 h)                  |
| Presence (online/offline)         | Redis key with TTL, refreshed by heartbeat | Ephemeral (TTL ~60 s)               |
| Rate-limit counters               | Redis `INCR` + `EXPIRE`                  | Ephemeral                             |
| Local WebSocket sessions          | `ConcurrentHashMap` per replica          | Process lifetime                      |
| Membership near-cache             | `ConcurrentHashMap` per replica          | Invalidated via pub/sub, TTL fallback |
| Latest location near-cache        | `ConcurrentHashMap` per replica          | Overwritten by pub/sub, TTL fallback  |

Durability is covered by **RDB snapshots every hour on the cache** plus an **hourly
export to Blob Storage** (§6.4). Redis **HA is enabled** because AMR only supports data
persistence on HA caches.

### 6.2 Key schema

```
user:{userId}             HASH    username, email, passwordHash, status, avatarUrl, createdAt  (auth keys: §11.4)
user:{userId}:groups      SET     groupIds                 (derived index)
group:{groupId}           HASH    name, ownerId, joinCode, createdAt
group:{groupId}:members   ZSET    userId → joinedAt (epoch ms)   (source of truth; member count = ZCARD)
joincode:{joinCode}       STRING  groupId
loc:{userId}              HASH    lat, lng, accuracy, battery, ts (epoch s)  EX 86400
presence:{userId}         HASH    replicaId → 1, each field EX 60 (hash-field TTL, Redis ≥ 7.4)
ratelimit:{scope}:{id}    STRING  counter                              EX window
```

IDs are random (UUIDv7 or 128-bit base64url), so keys spread evenly across cluster slots.
The braces in `group:{groupId}` and `group:{groupId}:members` are real **Redis Cluster hash
tags**: a group's hash and member set share a slot, so every group-side change is a single
Lua script. Other keys (`user:…`, `joincode:…`) are on other slots.

### 6.3 Consistency rules (cluster-safe)

`group:{id}:members` and `user:{id}:groups` hash to different slots, so a single atomic
transaction is not possible. Instead:

- `group:{id}:members` is the **source of truth**; `user:{id}:groups` is a derived index.
- **Join:** (1) reserve the group in `user:{u}:groups` with a Lua script that only adds it
  while the user is in fewer than 10 groups, so the limit holds under concurrent joins;
  (2) a Lua script on the group slot checks the group exists, the user isn't a member and
  `ZCARD < 50` and that the scanned code is **still the group's current join code** (so a
  code rotated mid-request can't be used), then `ZADD`s; (3) if the group is full or gone,
  the reservation is removed. Joining a group you're already in is a no-op.
- **Per-user serialization:** join and leave/remove each hold `lock:membership:{userId}`
  (`SET NX PX 5000`, released with compare-and-delete) for the user whose membership
  changes. Otherwise a concurrent join and leave by the same user could interleave across
  the two slots and leave `user:{u}:groups` and the member set out of sync. Different users
  never contend; if the lock can't be taken within 3 s the request returns `503 TRY_AGAIN`.
- **Leave / remove:** remove from `user:{u}:groups` first, then a Lua script on the group
  slot `ZREM`s the member and applies the rules below. If the second step fails,
  membership is intact and a retry (or the reconciliation job) repairs the index.
- **Ownership and deletion:** when the owner leaves, the **longest-standing member**
  (lowest `joinedAt`) becomes owner. When the **last member leaves**, the group hash, its
  member set and `joincode:{code}` are deleted (`group.deleted`). Account deletion
  (`DELETE /me`) leaves every group the same way.
- **Join code rotation:** claim the new `joincode:` key (`SET NX`), swap it into the group
  hash with an owner check (Lua), then delete the old key only if it still points to the
  group.
- A periodic **reconciliation job** (one replica, elected with a Redis lock
  `SET lock:reconcile NX EX`) repairs any drift between the two sets.
- **Limits:** max **10 groups per user** (product requirement) and max **50 members per
  group** (configurable). Enforced atomically as above; joining or creating an 11th group
  returns `409 GROUP_LIMIT_REACHED`, joining a full group `409 GROUP_FULL`. Non-members
  get `404 GROUP_NOT_FOUND` for a group, so group IDs can't be probed.

### 6.4 Snapshots and backups (hourly)

> **Requirement:** if the Redis instance fails, user and group data must be recoverable
> from a copy taken at most **~1 hour** earlier (RPO ≈ 1 h).

Two complementary layers:

| Layer | What | Protects against | Restore |
| ----- | ---- | ---------------- | ------- |
| **1. RDB persistence** (AMR built-in) | Snapshot of the whole database every **60 min** to a managed disk attached to the cache | Node or shard failure, including primary and replica both down | **Automatic** into the same cache |
| **2. Hourly export** to Blob Storage | Timer-triggered Function calls the AMR **export** operation every hour (`0 0 * * * *`), writing an RDB file to `redis-backups/{yyyy-MM-dd-HH}/` | Loss or corruption of the whole cache instance, accidental deletion or `FLUSHALL`, region-level resource problems | **Manual** import into the same or a new cache (`az redisenterprise database import`) |

Why both:

- AMR persistence files **cannot be accessed or imported elsewhere**; Microsoft
  explicitly says persistence is not a backup. Only exports give a copy outside the cache.
- AMR **requires HA to be enabled for persistence**, so HA is on (see the cost impact in §16).

Details:

- **Export job:** a `RedisExport` timer function in the existing Function app. It uses
  its managed identity to call the ARM export action on the AMR database
  (`Microsoft.Cache/redisEnterprise/databases/export`). For the destination it generates a
  short-lived **user delegation SAS** for the backup container. Export failures raise an
  App Insights alert.
- **Storage:** reuse the Function's Storage account (Standard LRS, Hot), container
  `redis-backups`. A **lifecycle rule deletes blobs older than 24 h**, so at most ~24
  exports of < 200 MB exist at once (well under 5 GB, a few cents).
- **What is exported:** the whole database, including ephemeral keys (`loc:`, `presence:`,
  `ratelimit:`). On restore these either expire on their own via TTL or are
  overwritten by live traffic within seconds.
- **Restore runbook:**
  1. Re-deploy the cache from the Bicep template (same SKU and cluster policy); never
     recreate it by hand.
  2. Run `az redisenterprise database import --cluster-name … --sas-uris <latest export>`.
     This **flushes the target first**.
  3. Restart backend replicas so near-caches are rebuilt. Clients reconnect and resend
     locations automatically.
  - Expected data loss: up to 1 h of user and group changes (sign-ups, joins, leaves).
    Locations are back within 5 s of reconnect.

## 7. Groups and QR codes

### 7.1 Join codes

- On group creation the backend generates a random, URL-safe `joinCode` (≥ 16 chars,
  ~96 bits of entropy) and stores `joincode:{code} → groupId`.
- The code never expires and has no usage limit. The owner can rotate it
  (`POST /groups/{id}/join-code`), which deletes the old `joincode:` key.
- The QR payload is the deep link `whereuat://join/{joinCode}`.

### 7.2 QR generation (Azure Function)

`GET https://<func>/api/qr/{joinCode}?size=512` → `image/png`

- **Stateless and deterministic:** it encodes `whereuat://join/{joinCode}` with ZXing and
  returns the PNG. It does **not** touch Redis — the join code itself is the secret, and a
  caller who already knows it gains nothing by getting a QR image of it.
- **Authenticated:** validates the user's JWT using the backend's **public** ES256 key
  (from Key Vault / a JWKS endpoint exposed by the backend). No shared secret needed.
- **Cache headers:** `Cache-Control: private, max-age=31536000, immutable`,
  `ETag` = hash of code+size. The output for a given join code never changes; a rotated
  code is a different URL.
- The app caches every QR it fetches (§7.3), so the Function is called roughly once per
  group per device, not on every view.
- Scales independently on Flex Consumption; QR views are rare compared to location traffic.
- The join code appears in the URL path; the Function and any edge must **not log full
  paths** (or log a hashed code).

### 7.3 QR caching in the Expo app

> **Note:** QR codes are cached on the device as well as by HTTP caching. Showing a
> group's QR must not depend on the Function being reachable once it has been fetched
> once.

- **Storage:** `expo-file-system` under the app's document directory:
  `qr/{groupId}/{joinCode}.png`. The document directory is persistent, unlike the
  `expo-image` disk cache, which the OS can evict. `expo-image` only renders the local file.
- **Index:** a small map `groupId → { joinCode, path, fetchedAt }` persisted with the
  app's state (e.g. Zustand `persist` to `AsyncStorage`). No secrets are stored; the join
  code is already known to every member.
- **Lookup:** when showing a group's QR, use the cached file if its `joinCode` matches
  the group's current `joinCode`; otherwise download from the Function, write the file,
  update the index, then delete the old file.
- **Invalidation:**
  - **Join code rotated:** the backend sends `group.joinCodeRotated` on
    `/topic/group.{groupId}`; the app deletes the cached file and fetches lazily the next
    time it's shown. `GET /me/groups` also returns the current `joinCode`, so a stale
    cache is corrected after reconnects.
  - **Left / removed / group deleted:** delete `qr/{groupId}/`.
  - **Logout:** delete the whole `qr/` directory.
- **Prefetch:** after creating or joining a group, prefetch its QR in the background so
  it shows instantly and works offline.
- **Fallback:** if there's no cache and the Function fails, show a retry state. The join
  code can still be shared as a deep link `whereuat://join/{joinCode}`.

### 7.4 Join flow

```mermaid
sequenceDiagram
    participant A as Member A (app)
    participant F as QR Function
    participant B as User B (app)
    participant S as Backend (any replica)
    participant R as Azure Managed Redis

    A->>F: GET /api/qr/{joinCode} (JWT)
    F-->>A: PNG (whereuat://join/{joinCode})
    B->>B: Scan QR with expo-camera
    B->>S: POST /groups/join/{joinCode} (JWT)
    S->>R: INCR ratelimit:join:{userId}
    S->>R: GET joincode:{joinCode} → groupId
    S->>R: SADD group members → SADD user groups
    S->>R: PUBLISH membership.invalidate {userId}
    S->>R: PUBLISH grp:{groupId} member.joined (only if watched)
    S-->>B: 200 { group }
    R-->>S: grp:{groupId} delivered to replicas with subscribers
    S-->>A: STOMP /topic/group.{groupId} member.joined
    B->>S: SUBSCRIBE /topic/group.{groupId}
    S-->>B: snapshot of members' latest locations
```

Rules: joining twice is a no-op; join is rate-limited **per user** (Redis counters, shared
across replicas; per-IP throttling is at the edge, §11.5); only the owner can remove
members or rotate the join code.

## 8. Real-time architecture

### 8.1 Protocol

| Destination               | Direction       | Purpose                                        |
| ------------------------- | --------------- | ---------------------------------------------- |
| `/ws`                     | handshake       | WebSocket endpoint; JWT validated on STOMP `CONNECT` |
| `/app/location`           | client → server | Publish own location (accepted at most every 4 s) |
| `/topic/group.{groupId}`  | server → client | Group events; **subscribing = watching** the group's map |
| `/user/queue/locations`   | server → client | Batched location updates for **watched** groups, one frame per 1 s tick |
| `/user/queue/events`      | server → client | Per-user events (e.g. removed from group)      |

Group events: `member.joined`, `member.left`, `member.online`, `member.offline`,
`group.joinCodeRotated`, `group.deleted`, sent as `{type, groupId, userId}` (`userId` is the
member who joined, left, came online or went offline, or who rotated the code). Location
frames contain `[{groupIds, userId, lat, lng, acc, bat, ts}, …]`, de-duplicated per member;
fields without a value are left out. Snapshot entries also carry `online`.

> **Cost-driven rule: send always, receive only while watching.** Every client *sends*
> its location every 5 s (ingress is free). A client only *receives* live locations while
> it has a group's map open: the app subscribes to `/topic/group.{g}` when the map screen
> for group `g` is focused, and unsubscribes when it loses focus or the app goes to the
> background. Outbound bandwidth is the most expensive item at 100k users (§16), and this
> rule cuts it by more than 10×.

### 8.2 Cross-replica fan-out (Redis pub/sub backplane)

Each replica runs Spring's **simple in-memory STOMP broker** for its own connections only.
Redis pub/sub bridges replicas:

```mermaid
flowchart LR
    P[Phone] -->|/app/location| R1[Replica 1]
    R1 -->|HSET loc:u, max every 15 s| RD[(Azure Managed Redis)]
    R1 -->|SPUBLISH grp:g1 only if watched| RD
    RD -->|grp:g1| R2[Replica 2]
    RD -->|grp:g1| R3[Replica 3]
    R2 -->|/user/queue/locations, 1 s batches| C2[Local watchers]
    R3 -->|/user/queue/locations, 1 s batches| C3[Local watchers]
```

1. **Location in:** replica receives `/app/location`, validates and rate-limits it,
   writes `loc:{userId}` at most every 15 s (§9.3), then publishes to `grp:{groupId}`
   **only for the sender's groups that currently have watchers** (≤ 10 groups checked).
2. **Watch registry:** a replica announces on the `watch.events` channel when its first
   local watcher of group `g` appears (`+ replica g`) and when its last one leaves
   (`- replica g`), and re-announces all its watched groups every 10 s (`= replica g1,g2,…`,
   at most 500 per message). Every replica keeps the announcements of the others in memory
   for 30 s, so a sender's replica checks "is this group watched?" with no Redis round
   trip, and a crashed replica's groups age out on their own. A starting replica asks the
   others to re-announce at once (`? replica`). Unwatched groups generate **no** publishes
   and **no** outbound traffic. (No `watch:{g}` keys: re-syncing from them would need a
   `SCAN` over every shard of the clustered cache.)
3. **Dynamic subscriptions:** a replica subscribes to `grp:{groupId}` in Redis **only
   while it has at least one local watcher** of that group (reference-counted), and
   unsubscribes when the last one stops watching. This keeps per-replica Redis traffic
   proportional to what its users are looking at.
4. **Local delivery with coalescing:** messages from Redis go into a per-watcher buffer
   (latest position per member wins). Every **1 s** the replica flushes each non-empty
   buffer as **one frame** to `/user/queue/locations`. Group events skip the buffer and go
   straight to `/topic/group.{g}`.
5. **Sharded pub/sub:** use `SPUBLISH` / `SSUBSCRIBE` (Redis 7 sharded pub/sub), so
   channel traffic is distributed across cluster shards instead of broadcast to every
   shard. This requires the AMR **OSS cluster policy**; with the Enterprise cluster policy,
   fall back to classic `PUBLISH` / `SUBSCRIBE`.
6. **Delivery semantics:** pub/sub is at-most-once. That is acceptable: a newer location
   supersedes a lost one, and clients resync via snapshot on reconnect or resubscribe.

With one replica this path still runs end to end (the replica publishes to and consumes
from Redis), so multi-replica behaviour is exercised from day one.

### 8.3 Subscription guard and snapshot

- A `ChannelInterceptor` rejects `SUBSCRIBE /topic/group.{g}` unless the user is a member,
  checked against `group:{g}:members` itself (`ZSCORE`), not the near-cache: subscribes
  happen once per map open, and this is the privacy boundary.
- After a successful subscribe (and once this replica's Redis subscription to `grp:{g}` is
  confirmed, so nothing published afterwards is missed) the replica sends a **snapshot**:
  `ZRANGE group:{g}:members` + pipelined `HGETALL loc:{u}` + pipelined `EXISTS presence:{u}`,
  as one `/user/queue/locations` frame whose entries carry `online`.

### 8.4 Membership near-cache invalidation

- Each replica caches `userId → groupIds` (from `user:{u}:groups`) for 60 s, for the hot
  path: the groups of every accepted location.
- Every membership change (create, join, leave, removal, deletion) publishes the user id on
  `membership.invalidate`; all replicas evict it. The replica that made the change evicts at
  once, and a load that overlaps an eviction isn't cached. A join that fails after reserving
  the index slot (§6.3) also publishes, since a cache may have loaded the reserved entry.
- When a user is removed from a group, the replica holding their connection also drops
  their STOMP subscription to that group and sends `/user/queue/events`.

### 8.5 Presence

- `presence:{u}` holds **one field per replica** the user is connected to, each with its
  own 60 s TTL: during a reconnect a user is briefly on two replicas (the new socket lands
  on B before A notices the dead one), and each replica must only touch its own field.
- On the user's first session on a replica: `HSET` + `HEXPIRE` its field. Every 20 s (the
  heartbeat interval) each replica renews its fields in one pipeline with `HEXPIRE`, which
  never recreates a field that was removed in the meantime. On the last session: `HDEL`.
- `member.online` / `member.offline` go to the user's watched groups when the hash goes
  from empty to non-empty, or removing a field empties it. Sessions are tracked by id, since
  Spring can report one disconnect twice.
- Crashed replicas are covered by TTL expiry; clients treat a stale `ts` on the location
  as offline.

### 8.6 Connection lifecycle and ACA specifics

- ACA ingress supports WebSockets; **session affinity is not required**.
- STOMP heartbeats every **20 s** in both directions keep connections under the ingress
  idle timeout and detect dead peers.
- **Graceful shutdown** (`server.shutdown=graceful`, termination grace period ~30 s):
  stop accepting new connections, close existing ones with a STOMP `ERROR`/close frame so
  clients reconnect to another replica.
- Clients reconnect with exponential backoff (1 s → 30 s) **plus jitter**, to avoid a
  thundering herd after deploys.

## 9. Capacity estimate

### 9.1 Assumptions (planning baseline)

| Parameter                     | Value                                                    |
| ----------------------------- | -------------------------------------------------------- |
| Users                         | **100,000**, sized as if **all online at once** (worst case) |
| Location update interval      | **every 5 s** per online user                            |
| Groups per user               | **max 10** (hard limit); typical average 3               |
| Members per group             | typical average 6; hard cap 50                           |
| Concurrent map viewers ("watchers") | **10% of online users** at peak (10k), one group on screen each |
| Location payload on the wire  | ~150 B as JSON; ~50 B compact (short keys, fixed precision) |

### 9.2 Throughput

| Metric                                         | Peak (100k online, 10k watchers)      | Notes                                   |
| ---------------------------------------------- | ------------------------------------- | --------------------------------------- |
| Inbound location messages                      | **20k msg/s**                         | Ingress bandwidth is free               |
| Redis location writes (`loc:`)                 | ≤ 7k/s                                | Throttled to 1 per user per 15 s        |
| Watched groups                                 | ≤ 10k of ~50k groups                  | Only these generate publishes           |
| Redis publishes                                | ~12k/s (≤ 40k/s if every user has 10 groups) | Only to watched groups           |
| Outbound frames (1 s coalescing per watcher)   | ≤ 10k frames/s                        | Bounded by watchers, not by users       |
| Egress, compact payload                        | **~0.8 MB/s (~3 GB/h)**               | vs ~15 MB/s if everyone received everything |
| Redis memory (users + groups + locations)      | < 200 MB                              | Fits B1 (1 GB)                          |
| WebSocket connections                          | 100k total, ~33k per replica          | 3 replicas × 2 vCPU / 4 GiB (budget cap) |

Pathological cases (very large groups being watched, or everyone watching at once) are
**not** supported within the budget: e.g. a watched 50-member group costs ~10× the
bandwidth of a 6-member one. The 50-member cap is a guardrail, not a sizing target.

### 9.3 Mitigations built into the design

These keep the 5 s interval affordable:

1. **Send always, receive only while watching (§8.1).** The biggest cost lever: outbound
   traffic scales with people looking at a map, not with total users.
2. **Per-watcher coalescing (server side).** Each replica buffers incoming group updates
   and sends each watcher **one frame per 1 s tick** containing the latest position of
   every member on screen.
3. **Compact payloads.** Short field names, coordinates at 5 decimal places (~1 m), epoch
   seconds; enable WebSocket `permessage-deflate`.
4. **Throttled persistence.** `loc:{userId}` is written to Redis at most every 15 s per
   user (or on significant movement). It's only used for snapshots, so a 15 s staleness
   bound is fine.
5. **Client-side movement filter (optional).** Send every 5 s while moving (> 10 m since
   last send), otherwise a keep-alive every 30–60 s. This reduces load 2–3× in
   practice; the sizing above does **not** depend on it.
6. **Rate limit:** the server drops location messages arriving faster than 1 per 4 s per
   user.

### 9.4 Scaling configuration (budget-bound)

- **ACA Consumption:** `minReplicas: 1`, **`maxReplicas: 3`** as a hard cost ceiling.
  Idle/dev runs 1 replica at **1 vCPU / 2 GiB**; for the 100k-user peak, switch to
  **2 vCPU / 4 GiB** per replica. Scale on CPU / memory (HTTP concurrency rules don't
  reflect long-lived WebSockets).
- **Per-replica tuning for ~33k connections:** Tomcat `max-connections` 40k, virtual
  threads on, small WebSocket buffers (`setMaxTextMessageBufferSize` ~8 KB,
  `setSendBufferSizeLimit` ~64 KB), STOMP heartbeats 20 s. Target ≤ 40 KB memory per
  connection. If load tests show this isn't enough, raising `maxReplicas` to 4 adds
  ~€0.2/h and is still within budget for a limited peak window.
- **AMR:** Balanced **B1 with HA** (required for RDB persistence) by default; scale to **B3** only for the 100k load
  test or demo peak, then scale back.
- **Function:** Flex Consumption, no always-ready instances, `maximumInstanceCount: 10`.
- **Load testing:** synthetic traffic from our own Java simulator running as ACA Jobs in
  the same environment (§17). Do **not** use Azure Load Testing, which is billed per
  virtual-user-hour (100k VUs for 1 h would cost far over the budget). Don't use k6 for
  the 100k-connection run either: at ~1–5 MB per VU it would need hundreds of GB of RAM.

## 10. REST API

| Method | Path                               | Description                              |
| ------ | ---------------------------------- | ---------------------------------------- |
| POST   | `/auth/register`                   | Sign up `{ username, email, password }` → `202`, sends verification code |
| POST   | `/auth/verify-email`               | `{ email, code }` → activates account, returns access + refresh tokens |
| POST   | `/auth/resend-verification`        | `{ email }` → always `202` (no account enumeration) |
| POST   | `/auth/login`                      | `{ identifier (username or email), password }` → tokens; `403 EMAIL_NOT_VERIFIED` if pending |
| POST   | `/auth/refresh`                    | Rotate refresh token → new access + refresh tokens |
| POST   | `/auth/logout`                     | Revoke refresh token family, disconnect sockets |
| POST   | `/auth/forgot-password`            | `{ email }` → always `202`; emails a reset code |
| POST   | `/auth/reset-password`             | `{ email, code, newPassword }` → revokes all sessions |
| GET    | `/me`                              | Current user profile                     |
| DELETE | `/me`                              | Delete account and all memberships       |
| GET    | `/.well-known/jwks.json`           | Public key(s) for the QR Function        |
| GET    | `/me/groups`                       | Groups of the current user               |
| POST   | `/groups`                          | Create group → `{ id, name, joinCode }`  |
| GET    | `/groups/{id}`                     | Members + latest locations               |
| POST   | `/groups/join/{joinCode}`          | Join via scanned QR                      |
| DELETE | `/groups/{id}/members/{userId}`    | Leave (self) or remove (owner)           |
| POST   | `/groups/{id}/join-code`           | Rotate join code (owner)                 |
| GET    | `/actuator/health/{liveness,readiness}` | ACA probes                          |
| POST   | `/internal/test/tokens`           | **Load tests only** (`LOADTEST_ENABLED=true`, internal ingress, shared secret): tokens for `synthetic=true` users (§17.2) |

QR images are served by the Function: `GET /api/qr/{joinCode}`.

## 11. User authentication and security

Users sign up with a **username, email and password**. The account stays **pending**
until the email address is confirmed with a **6-digit code** sent by email. Only verified
users can log in, open WebSockets, create or join groups, or fetch QR codes.

### 11.1 Sign-up and email confirmation flow

```mermaid
sequenceDiagram
    participant U as App
    participant S as Backend
    participant R as Redis
    participant Q as Email outbox (Redis stream)
    participant E as ACS Email

    U->>S: POST /auth/register {username, email, password}
    S->>S: Validate input, hash password (Argon2id)
    S->>R: SET username:{u} NX, SET email:{e} NX (24 h TTL while pending)
    S->>R: HSET user:{id} status=PENDING + PEXPIRE 24 h (one Lua script)
    S->>R: Lua: cooldown check + HSET verify:{id} codeHash + PEXPIRE 10 min
    S->>Q: XADD email:outbox {type: verify, to, code}
    S-->>U: 202 Accepted
    Q->>E: Outbox worker sends email (rate-limited)
    E-->>U: Email with 6-digit code
    U->>S: POST /auth/verify-email {email, code}
    S->>R: Lua: check code hash, count attempt, DEL verify:{id} on match
    S->>R: PERSIST username/email keys, status=ACTIVE, PERSIST user (retried with jitter)
    S-->>U: 200 {accessToken, refreshToken}
```

Rules:

- **Username:** 3–20 chars, `[a-z0-9_.]`, case-insensitive unique. **Email:** normalized
  to lowercase, unique. **Password:** ≥ 10 chars, checked against a small common-password
  list.
- **Uniqueness without transactions (cluster-safe):** `SET username:{u} {id} NX EX 86400`,
  then `SET email:{e} {id} NX EX 86400`. If the second fails, delete the first and return
  `409`. Index keys and the user hash are made permanent (`PERSIST`) on verification.
- **Pending accounts expire after 24 h** if not verified. Their username and email
  become free again automatically through TTL.
- **Verification code:** 6 random digits, stored only as an HMAC-SHA256 hash, valid
  **10 min**, max **5 attempts** (then the code is burned and a new one must be
  requested). Resend has a **60 s cooldown** and a limit of **5 per hour** per account.
- **Atomic code handling:** issuing (cooldown check + write + expiry) and verifying (check,
  count the attempt, delete on success or when burned) are each **one Lua script**. Under
  concurrent requests a code is valid exactly once, only one code is issued per cooldown,
  and parallel guesses can't exceed 5 per code (max 25 guesses per hour per account).
- **An email can't be registered twice**, even while its account is still pending:
  `409 EMAIL_TAKEN`. Replacing a pending account's password would let anyone who knows
  the email set the password its owner then activates. Lost codes are handled by
  `/auth/resend-verification`; mistyped passwords are prevented by a **confirm-password
  field** in the app's sign-up screen. A pending account nobody can use expires after 24 h.
- **Activation** touches `username:`, `email:` and `user:` keys on different cluster slots,
  so it can't be one transaction. The steps are idempotent and ordered (index keys first,
  then the user), and are **retried automatically with exponential backoff and full
  jitter** on Redis errors. If they still fail, the request returns `503 TRY_AGAIN` and the
  user (still pending) requests a new code.
- **No account enumeration:** resend and forgot-password always return `202`. Login
  returns a generic `401` for unknown user or wrong password.
- **Expiries are set atomically** with the value (`SET … PX`, or a Lua script for hashes
  and counters), so no auth key can be left without a TTL.
- **Password reset** reuses the same code mechanism (`reset:{userId}`, 10 min,
  5 attempts). A successful reset revokes all refresh tokens by setting
  `sessionsRevokedAt` on the user; refresh tokens issued before it are rejected.

### 11.2 Passwords and tokens

- **Hashing:** Argon2id (Spring Security `Argon2PasswordEncoder`, OWASP parameters
  m = 19 MiB, t = 2, p = 1). A semaphore limits concurrent hashes per replica (e.g. 4) so
  sign-up spikes can't exhaust the 2–4 GiB replicas.
- **Access token:** JWT, **ES256**, 15 min, claims `sub`, `username`, `email_verified`.
  The private key is in Key Vault; the public key is at `/.well-known/jwks.json` for the
  QR Function.
- **Accepted trade-off:** access tokens are stateless, so after logout or a password reset
  an already-issued access token stays valid until it expires (**at most 15 min**).
  Refresh tokens are revoked immediately. Checking every request (and later every
  WebSocket frame) against Redis isn't worth it for that window.
- **Refresh token:** opaque 256-bit random value, stored only as a SHA-256 hash in Redis
  (`refresh:{hash}` → `userId, familyId`, EX 7 days). **Rotated on every use**; reusing
  an old token revokes the whole family (theft detection).
- **WebSockets:** the access token is checked on STOMP `CONNECT`. The app reconnects with
  a fresh token after refresh. Logout and password reset publish `user.revoked` so every
  replica closes that user's sockets.
- **Mobile:** tokens are kept in `expo-secure-store`; refresh happens automatically
  before expiry.

### 11.3 Email delivery (Azure Communication Services Email)

- **Service:** Azure Communication Services + Email Communication Service, called from
  the backend with its **managed identity** (no connection strings).
- **Outbox:** the API never calls ACS directly. It appends to a Redis stream
  `email:outbox`, drained by consumer group `mailer`:
  - Only the holder of `lock:mailer` sends, at the allowed rate. The lock is renewed
    right before every send (TTL ≥ 3× the send interval); a replica that lost it skips
    the send.
  - Each replica reads with its **own consumer name**, one entry at a time. Entries left
    unacknowledged by a replica that died are claimed (`XPENDING` + `XCLAIM` with min idle
    = 2× lock TTL) and sent once.
  - Failed sends are retried; after 5 attempts, or if an entry can't be parsed, it moves
    to `email:dead` **without the code**, capped at ~1,000 entries.
- **Sender domain and limits:**

  | Domain type               | Default send limit   | Use                                            |
  | ------------------------- | -------------------- | ---------------------------------------------- |
  | **Azure-managed subdomain** | 5 / min, 10 / hour | **Chosen for the demonstrator**: only a handful of real sign-ups are expected |
  | Custom domain (SPF + DKIM) | 30 / min, 100 / hour | Only if real sign-ups exceed ~10/hour; quota increase via support request |

  WhereUAt is a **demonstrator**: real accounts will be few (team and demo audience).
  Volume comes from **synthetic users**, which are created pre-verified and never
  trigger emails (§17). If more real sign-ups are expected, add a custom domain.
- **`EMAIL_MODE` is required** (`log`, `smtp` or `acs`); there's no default, so a
  deployment can't silently write codes to the logs. Dev and tests: `log` writes codes
  to the log; `smtp` delivers to the local Mailpit inbox (§13).
  **Load tests never send real email** (cost and sender reputation).
- **Templates:** plain text + minimal HTML, < 10 KB, containing only the code and app
  name.

### 11.4 Auth data in Redis

```
user:{userId}             HASH    username, email, passwordHash, status (PENDING|ACTIVE), locale,
                                  emailVerifiedAt, createdAt, sessionsRevokedAt  (EX 24 h while PENDING)
username:{username}       STRING  userId                               (EX 24 h while PENDING)
email:{email}             STRING  userId                               (EX 24 h while PENDING)
verify:{userId}           HASH    codeHash, attempts, sentAt (epoch ms) EX 600
reset:{userId}            HASH    codeHash, attempts, sentAt (epoch ms) EX 600
refresh:{tokenHash}       HASH    userId, familyId, expiresAt          EX 7 d
revoked-family:{familyId} STRING  1                                    EX 7 d
email:outbox              STREAM  pending emails (consumer group "mailer", one consumer per replica)
email:dead                STREAM  failed / unreadable emails, code removed  MAXLEN ~1000
lock:mailer               STRING  leader replica's consumer name            PX ≥ 30 s
ratelimit:{scope}:{id}    STRING  counter                                   PX window (set with INCR)
```

### 11.5 Other security controls

- **Auth:** see §11. JWT ES256, Argon2id password hashes, rotating refresh tokens, email
  verification required.
- **Redis:** Entra ID authentication via managed identity (no access keys), TLS only.
  Public endpoint (private endpoints dropped for cost, §16). The backend uses Lettuce's
  `TokenBasedRedisCredentialsProvider` (`redis-authx-entraid`): it gets a token for the
  user-assigned identity, renews it before expiry and re-authenticates open connections,
  including pub/sub, with `AUTH` (`REDIS_AUTH=entra`). With the OSS cluster policy the
  client is cluster-aware (`SPRING_DATA_REDIS_CLUSTER_NODES`), and a test runs the main
  flows against Redis in cluster mode so cross-slot commands fail in CI, not in Azure.
- **Network:** no VNet or private endpoints, for cost. Everything is protected by Entra
  ID / managed identity and TLS. Acceptable for a 3–4 day deployment.
- **Abuse:** the backend enforces **per-account** limits only (login attempts per
  username/email, codes per hour, 5 guesses per code), because only the app knows the
  account. **Per-IP** throttling belongs at the deployment edge (Front Door WAF rate-limit
  rules or APIM); ACA ingress has none, and both are out of budget, so it's an accepted
  risk for the demo (#15). Keeping per-IP limits out of the backend also avoids blocking
  festival crowds behind one venue or carrier IP and trusting the spoofable
  `X-Forwarded-For`.
- **Privacy:** locations visible only to group members; location keys expire after 24 h.

## 12. Backend package structure

```
backend/src/main/java/app/whereuat/
├── auth/        Registration, email verification, login, refresh rotation, password reset,
│                JWT issuing/validation, JWKS endpoint, security config, STOMP CONNECT auth
├── email/       EmailOutbox (Redis stream), MailerWorker, ACS client, templates, log mode
├── user/        UserService, UserStore, RedisUserStore
├── group/       GroupService, GroupStore, RedisGroupStore, MembershipCache,
│                JoinCodeService, GroupController, ReconciliationJob
├── location/    LocationService, RedisLocationStore, LocationNearCache, STOMP handler
├── realtime/    WebSocket/STOMP config, SubscriptionGuard, RedisBackplane
│                (dynamic SSUBSCRIBE + forwarding), LocationCoalescer (1 s per-user
│                batches), PresenceService, session listeners
├── ratelimit/   Redis-backed rate limiter
├── loadtest/    Test-only token minting for synthetic users (disabled by default, §17.2)
└── common/      errors, ID generation, clock, replica identity
```

```
functions/qr/
└── src/main/java/app/whereuat/functions/
    ├── QrFunction.java       HTTP trigger, JWT validation, ZXing rendering
    ├── RedisExport.java      planned hourly timer for AMR export to Blob (§6.4, #8)
    └── TokenVerifier.java    ES256 validation with cached public keys
```

## 13. Local development

- `backend/compose.yaml` runs `redis:8` with `--appendonly yes` and **Mailpit** (local
  SMTP inbox, UI on `http://localhost:8025`). `./mvnw spring-boot:run` starts both via
  `spring-boot-docker-compose`; `docker compose --profile app up --build` also runs the
  backend container from `backend/Dockerfile`.
- Multi-replica testing locally: run two backend instances on different ports against the
  same Redis and connect clients to each.
- Functions run locally with Azure Functions Core Tools (`func start`).
- Mobile runs as a development build (`npx expo run:ios` / `run:android`).
- Prerequisites: JDK 25, Node 24, Docker, Azure Functions Core Tools, Azure CLI / `azd`,
  Xcode / Android Studio.

## 14. Trade-offs and risks

| Decision                                  | Consequence / mitigation                                                     |
| ----------------------------------------- | ---------------------------------------------------------------------------- |
| Self-hosted WebSockets on ACA             | Much cheaper than a managed service within the €130 budget; we own reconnection and scaling. **Azure Web PubSub** (managed connections) is not affordable at 100k connections within the budget. |
| Redis pub/sub (at-most-once)              | Lost messages possible; acceptable for locations, covered by snapshots       |
| No cross-slot transactions                | Ordered idempotent writes + reconciliation job                               |
| Locations in Redis instead of in-process  | Required for multi-replica snapshots; near-cache keeps reads local           |
| Permanent join codes, no invites          | Anyone with the QR can join; mitigated by rate limits, rotation, group size cap |
| Email verification via ACS                | Azure-managed domain allows 10 emails/h, enough for a demonstrator with few real sign-ups. Synthetic users skip email entirely |
| Self-managed passwords                    | We own hashing, reset and breach handling; Argon2id + rate limits + rotating refresh tokens. An external IdP (Entra External ID) was not chosen, to keep sign-up fully in-app |
| QR rendered server-side by a Function     | Extra service and round trip; mitigated by HTTP caching and the persistent on-device cache (§7.3), so the Function is hit about once per group per device |
| 5 s update interval at 100k users         | 20k msg/s inbound (free ingress); outbound kept to ~0.8 MB/s by receiving only while watching, coalescing, compact payloads and throttled Redis writes (§9.3) |
| Receive only while watching               | Users see live positions only with the map open; when the map opens, the snapshot fills the gap instantly. Saves >10× egress |
| 1 s coalescing tick                       | Adds up to 1 s of latency to location updates; acceptable against a 5 s update interval |
| Single replica at launch, max 3           | No HA at the app tier; `maxReplicas: 3` caps cost. 100k connections at ~33k per replica must be confirmed by load testing |
| Redis HA on, but no private networking or WAF | HA is required for RDB snapshots (~+€0.03–0.06/h); private networking and WAF are dropped for cost, acceptable for a 3–4 day deployment |
| Hourly snapshots + exports (RPO ≈ 1 h)    | Up to 1 h of sign-ups and group changes can be lost if the cache is lost; locations recover within seconds. Restore from export is manual (§6.4) |
| €130 total budget, 3–4 day lifetime        | Guardrails and a hard teardown date in §16; exceeding the budget is prevented by alerts, replica caps and the subscription spending limit |

## 15. Scaffolding plan

1. `npx create-expo-app@latest mobile --template default`, then `npx expo install` the
   mobile libraries listed above.
2. Generate `backend/` from Spring Initializr: Java 25, Spring Boot 4.2.0, Maven, with the
   listed dependencies; add `compose.yaml` for Redis and a `Dockerfile`.
3. Generate `functions/qr` with the Azure Functions Maven archetype (Java, HTTP trigger and the hourly `RedisExport` timer trigger);
   add ZXing.
4. Add `infra/` with Bicep + `azd` (ACA environment, ACR, AMR, Function app, Storage,
   Key Vault, App Insights, Communication Services + Email, managed identities and role
   assignments, alerts, load-test ACA Jobs) using the **budget SKUs and caps from §16**,
   plus a resource-group budget with alerts and `expiresOn` tags. This is the **only** way
   production infrastructure is created or changed (§1).
5. Add root `.gitignore` and `README.md`.
6. Create `loadgen/` (Java 25, Maven): `seeder` and `simulator` modules, packaged as one
   container image run as ACA Jobs (§17).

## 16. Budget, cost model and teardown

> **Note:** All generated infrastructure must stay under **€130 total** and live for at
> most **3–4 days** (deleted by **2026-12-16**). Every infrastructure choice in this
> document is the cheapest option that still targets 100k users.

### 16.1 Unit prices (Sweden Central, EUR, list prices 2026-12)

| Item                                   | Price                                         |
| -------------------------------------- | --------------------------------------------- |
| ACA Consumption vCPU (active)          | ~€0.079 / vCPU-hour                           |
| ACA Consumption memory (active)        | ~€0.0098 / GiB-hour                           |
| ACA requests                           | €0.36 / million (WebSocket messages are not requests; only connects are) |
| AMR Balanced B1 / B3, single instance  | €0.031 / €0.062 per hour                      |
| AMR Balanced B1 / B3 **with HA** (planned) | ~€0.062 / ~€0.124 per hour (conservatively 2× the single-instance meter) |
| Blob Storage Hot LRS (Redis exports)   | €0.017 / GB-month (≈ €0 at < 5 GB)            |
| Container Registry Basic               | €0.15 / day                                   |
| Internet egress                        | First 100 GB/month free, then €0.073 / GB     |
| Functions Flex Consumption             | ~€0 (QR volume is within the free grant)      |
| Key Vault Standard                     | ~€0.03 / 10k operations                       |
| ACS Email                              | ~€0.00023 / email + ~€0.00011 / MB (no monthly fee) |
| Log Analytics ingestion                | ~€2.5–3 / GB after the free allowance; capped at 1 GB/day |

ACA monthly free grants (180k vCPU-s, 360k GiB-s, 2M requests) reduce costs further but
are not counted below.

### 16.2 Hourly cost by scenario

| Scenario                                   | ACA                         | Redis       | Egress     | Other (ACR, logs, KV, Function) | **Total / h** |
| ------------------------------------------ | --------------------------- | ----------- | ---------- | ------------------------------- | ------------- |
| **Idle / development**                     | 1 × 1 vCPU / 2 GiB ≈ €0.10  | B1 HA ~€0.062 | ~€0      | ~€0.02                          | **≈ €0.18**   |
| **100k-user peak** (10k watchers)          | 3 × 2 vCPU / 4 GiB ≈ €0.59  | B3 HA ~€0.124 | ~€0.21   | ≤ €0.12 (log cap)               | **≈ €1.04**   |

### 16.3 Budget over the lifetime (96 h)

| Plan                                           | Cost       | vs €130 |
| ---------------------------------------------- | ---------- | ------- |
| 96 h idle / development                        | ≈ €17      | ✅      |
| **72 h idle + 24 h at 100k-user peak** (expected) | **≈ €38** | ✅     |
| 96 h continuously at 100k-user peak (worst case) | ≈ €100   | ✅ (~€30 headroom) |
| Worst case + `maxReplicas: 4`                  | ≈ €119     | ⚠️ (tight, avoid) |
| **Synthetic traffic generators** (§17), ~10 h of test runs × €0.39/h | **+ ≈ €4** | Adds to any row above |
| Verification emails (demonstrator: < 500 real sign-ups) | + < €0.15 | Negligible |

Expected total including load tests ≈ **€42**; worst case ≈ **€104**. Keep the 100k
peak time-boxed to test runs and demos, keep `maxReplicas: 3`, and **never send real
emails from load tests** (`EMAIL_MODE=log`).

Not included and **must stay off**: private endpoints (€0.09/h
each), Front Door, ACA Dedicated workload profiles (€0.09/h management fee + vCPU), Azure
Load Testing at 100k VUs, Azure Web PubSub.

### 16.4 Guardrails

1. **Cost Management budget** on `rg-whereuat`: €130, with alerts at 50 %, 80 % and
   100 % of actual spend and at 100 % of forecast.
2. **Hard caps in the Bicep templates:** ACA `maxReplicas: 3`, Function `maximumInstanceCount: 10`,
   Log Analytics daily cap 1 GB, App Insights sampling, 24 h backup retention, no private endpoints.
3. **Subscription spending limit** stays on (Visual Studio Enterprise credit). If the
   credit is used up, Azure disables the resources instead of billing more.
4. **Scale down after peaks:** go back to 1 replica at 1 vCPU / 2 GiB and Redis B1 after
   load tests or demos, by redeploying the Bicep templates with the idle parameters (scale
   changes are never made in the portal, §1).

### 16.5 Subscription readiness (checked 2026-12-12)

Subscription: **Visual Studio Enterprise Subscription** (`MSDN_2014-09-01` offer,
spending limit on).

| Provider                       | Status                     | Relevant quota in Sweden Central            |
| ------------------------------ | -------------------------- | ------------------------------------------- |
| `Microsoft.App`                | Registered (2026-12-12)    | 0 / 20 managed environments                 |
| `Microsoft.Cache`              | Registered (2026-12-12)    | Balanced B0–B500 available, no restrictions |
| `Microsoft.AlertsManagement`   | Registered (2026-12-12)    | Budget / alert rules                        |
| `Microsoft.Communication`      | Registered (2026-12-12)    | ACS Email: 10 emails/h (Azure-managed domain) or 100 emails/h (custom domain) by default |
| `Microsoft.Web`                | Registered                 | Flex Consumption available in region        |
| `Microsoft.Storage`, `ContainerRegistry`, `KeyVault`, `Insights`, `OperationalInsights`, `ManagedIdentity`, `Consumption`, `CostManagement` | Registered | Storage 0 / 250 accounts |
| `Microsoft.SignalRService`, `Microsoft.Cdn` | Intentionally **not** registered | Web PubSub / Front Door are out of scope (§16.3) |

The Consumption-plan core quota is only visible per environment once one exists. The
plan needs at most 6 vCPU (3 × 2 vCPU), far below the default environment limit; check
it right after the environment is created.

**Open items for email verification (demonstrator):**

1. Use the **Azure-managed sender domain** (10 emails/hour), which is enough for the
   expected handful of real sign-ups. A custom domain and quota increase are only needed
   if real sign-ups grow.
2. Confirm that ACS Email can send from this Visual Studio Enterprise subscription
   (no restriction was found, but it's only confirmed when the first resource is
   created).

### 16.6 Teardown (by 2026-12-16)

- Every resource lives in `rg-whereuat` and is tagged `expiresOn=2026-12-16`.
- Teardown: `azd down --purge` (or `az group delete -n rg-whereuat --yes`). `--purge`
  also purges the soft-deleted Key Vault, which has purge protection **disabled** for
  this reason.
- Optional automation: a scheduled GitHub Actions workflow (OIDC to Azure) that runs the
  teardown on 2026-12-16, so resources don't keep billing if it's forgotten.
- After teardown, check Cost Management for any remaining charges (e.g. soft-deleted
  resources).

## 17. Synthetic traffic, load and performance testing

> **Note:** WhereUAt is a demonstrator with few real accounts. The 100k-user target
> (§9) is validated with **synthetic traffic**: simulated users that sign in, move, send
> locations every 5 s, join groups and watch maps exactly like the mobile app. The same
> generator also runs a small **demo mode** so maps show live movement during
> presentations.

### 17.1 Goals

| Test type          | Question it answers                                                         |
| ------------------ | --------------------------------------------------------------------------- |
| **Load**           | Can 3 replicas + Redis B3 hold 100k connections and 20k msg/s within the SLOs? |
| **Performance**    | What are the end-to-end latencies (phone → watcher) and per-component costs? |
| **Soak**           | Is it stable for hours (memory leaks, GC, Redis memory, connection drift)?   |
| **Spike / reconnect storm** | Does the system recover when a replica dies and ~33k clients reconnect at once? |
| **Recovery drill** | Does restoring the latest hourly Redis export (§6.4) work, and how long does it take? |
| **Demo background** | A few hundred synthetic users moving near the demo venue, in the same groups as real demo users |

### 17.2 Components (`loadgen/`)

| Component     | What it does                                                                 |
| ------------- | ---------------------------------------------------------------------------- |
| **Seeder**    | Writes synthetic users and groups **directly to Redis** in pipelined batches (100k users in ~1–2 min). Users are **pre-verified** (`status=ACTIVE`, `synthetic=true`, IDs `synth-000001…`), so no emails and no Argon2 hashing per user (one shared precomputed hash). Group sizes 2–12 (avg 6), 1–10 groups per user (avg 3), respecting the same invariants and limits as the backend (§6.3). |
| **Simulator** | A **Java 25** client using virtual threads and `java.net.http.WebSocket` with minimal STOMP framing. Each simulated user holds one WebSocket, sends `/app/location` every 5 s (a random 0–5 s offset at start to avoid synchronized bursts, then a fixed cadence: per-message jitter would put some gaps under the 4 s throttle of §9.3) and follows a movement model. A configurable share acts as watchers. ~25k simulated users per 1 vCPU / 2 GiB instance. |
| **Token minting** | Synthetic users don't log in through Argon2. The backend exposes `POST /internal/test/tokens` **only** when `LOADTEST_ENABLED=true`, **only** on internal ingress, protected by a shared secret from Key Vault, and **only** for `synthetic=true` users. It returns access tokens valid for the test duration. Enabled only during test runs and demo mode. |
| **Cleanup**   | Deletes all `synth-*` users, their groups, memberships, locations and index keys (`SCAN` per cluster node) after a test. |

Why not k6 or Azure Load Testing: k6 uses ~1–5 MB per VU (100k VUs would need hundreds
of GB of RAM), and Azure Load Testing bills per virtual-user-hour (far over budget at
100k VUs). A purpose-built Java client uses ~20–50 KB per connection. k6 is still fine
for small HTTP scenario tests (register, verify, join via QR) with a few dozen VUs.

### 17.3 Behaviour model

- **Movement:** each synthetic user starts at a random point in a configurable bounding
  box (default: the demo city) and follows a random-walk / waypoint model. Mix: 50 %
  stationary (GPS jitter ±5 m), 35 % walking (~1.4 m/s), 15 % driving (~10 m/s).
- **Sending:** location every 5 s ± 1 s; payload identical to the app's (compact format,
  §9.3). Each message carries a `seq` number and `sentAt` timestamp for measurements.
- **Watching:** 10 % of connected synthetic users watch one of their groups' maps at a
  time (subscribe to `/topic/group.{g}`), switching group or stopping every 1–5 min. This
  exercises the watch registry, snapshots and coalescing.
- **Membership churn:** a small rate of joins via real `POST /groups/join/{joinCode}`
  and leaves (e.g. 5/s) to exercise invalidation and fan-out changes under load.
- **Connection churn:** ~1 % of clients disconnect and reconnect per minute with backoff
  + jitter, like real phones losing signal.

### 17.4 Where it runs and why

- Generators run as **ACA Jobs** defined in the Bicep templates (manual trigger,
  `parallelism` = number of instances)
  in the **same Container Apps environment and region** as the backend.
- They connect to the backend's **internal ingress** (`http://backend` inside the
  environment). This:
  - avoids outbound SNAT port limits of the environment's shared public IPs (100k
    connections through public egress would exhaust them);
  - keeps traffic inside the region, so it's not billed as internet egress;
  - still goes through the ACA ingress proxy, like real traffic.
- A small share (e.g. 1k users) connects through the **public** endpoint to validate the
  real TLS / ingress path.
- Sizing for 100k: **4 instances × 1 vCPU / 2 GiB** (~25k connections each), ≈ **€0.39/h**
  while running. `replicaTimeout` on every job limits runaway cost.

### 17.5 Test plan

| # | Scenario | Load profile | Duration | Redis / backend size |
|---|----------|--------------|----------|----------------------|
| 1 | Smoke | 1k users, 10 % watchers | 10 min | B1, 1 replica |
| 2 | Ramp | 0 → 100k over 20 min, hold 30 min | ~1 h | B3, up to 3 replicas |
| 3 | Spike / reconnect storm | At 100k, stop one replica → ~33k reconnect | 15 min | B3, 3 replicas |
| 4 | Soak | 50k users | 3–4 h | B3, 2–3 replicas |
| 5 | Recovery drill | Import latest export into a fresh B1 cache, run smoke against it | 30 min | B1 (temporary) |
| 6 | Demo background | 200–500 users near the venue, mixed into demo groups | During demos | B1, 1 replica |

Total synthetic-load time ≈ **10 h** (budgeted in §16.3). Scale Redis and replicas back
down right after each run (§16.4).

### 17.6 What we measure and pass criteria

**Client-side (simulator):** connect time, end-to-end latency (`sentAt` → received by a
watcher), lost or out-of-order updates (via `seq`), errors and reconnects. Generators run
in the same environment, so clock skew is small; latency is reported as p50 / p95 / p99.

**Server-side:** Micrometer metrics from the backend (active connections, inbound msg/s,
publishes/s, coalescer queue depth and flush time, outbound frame rate, Redis command
latency, JVM heap / GC, CPU) and Azure Monitor metrics for Redis (server load, ops/s,
memory, connected clients). Metrics are pre-aggregated every 10 s to stay inside the 1 GB/day
Log Analytics cap.

| Metric                                   | Target at 100k users |
| ---------------------------------------- | -------------------- |
| End-to-end latency p95 / p99             | ≤ 1.5 s / ≤ 3 s (includes the 1 s coalescing tick) |
| Failed connects / message errors         | < 0.1 %              |
| Replica CPU / memory                     | < 70 % / < 80 %      |
| Redis server load                        | < 70 %               |
| Reconnect storm recovery (all clients back) | < 60 s            |
| Recovery drill (import + smoke green)    | < 30 min             |

Results (and the settings used) are written to `design/load-test-results.md` after each
run, so the capacity numbers in §9 are backed by measurements.

### 17.7 Safety rules for synthetic traffic

- Synthetic users are always `synthetic=true` with `synth-` IDs. They can never receive
  real emails, and the token-minting endpoint refuses non-synthetic users.
- `LOADTEST_ENABLED=false` is the default; enable it only for the duration of a run.
- Every generator job has a `replicaTimeout`; budget alerts (§16.4) stay active.
- Run the cleanup job after each run unless the data is needed for the next one.
- Never point generators at real users' groups, except the dedicated demo groups in demo
  mode.
