# WhereUAt infrastructure

All production Azure resources, in Bicep (design doc [§1, §3, §16](../design/architecture.md)). Nothing is created or
changed in the portal or with ad-hoc CLI commands: a change means editing these templates and running
`azd provision`. That includes scaling for a load test and scaling back.

| File | Contents |
|---|---|
| `main.bicep` | Entry point (subscription scope): `core.bicep` + `resources.bicep`, parameters, outputs |
| `core.bicep` | Resource group `rg-whereuat` and Key Vault (with *Key Vault Secrets Officer* for the deployer) |
| `resources.bicep` | Everything else: Container Apps, ACR, Azure Managed Redis, Function (Flex Consumption) + Storage, ACS Email, Log Analytics + App Insights, identities, role assignments, budget |
| `scripts/bootstrap.sh` | `preprovision` hook: deploys `core.bicep`, then creates missing secret values in Key Vault |
| `../azure.yaml` | azd project: the hook and the two services (`backend` → Container Apps, `qr` → Function) |

## What gets created

Everything is in `rg-whereuat`, in Sweden Central, tagged `expiresOn=2026-12-16`.

| Resource | Configuration |
|---|---|
| Container Apps environment + `ca-backend-*` | Consumption, external ingress (WebSockets), 1–3 replicas scaled on CPU, 1 vCPU / 2 GiB, startup/liveness/readiness probes on `/actuator/health/*` |
| Container Registry | Basic, no admin user; the backend pulls with its managed identity |
| Azure Managed Redis | Balanced B1, HA on, RDB every hour, **OSS cluster policy**, port 10000, TLS, **access keys disabled**; the backend's identity has the `default` access policy |
| Function app `func-whereuat-*` | Flex Consumption, Java 25, max 10 instances; storage via managed identity; `WHEREUAT_JWKS_URL` points at the backend |
| Storage account | Standard LRS, no shared keys; containers `deployments` (Function packages) and `redis-backups` (deleted after 24 h) |
| Communication Services + Email | Azure-managed sender domain (`DoNotReply@…azurecomm.net`); the backend's identity can send |
| Key Vault | RBAC, purge protection off (so `azd down --purge` removes it); secrets `jwt-private-key`, `jwt-public-key`, `code-secret` |
| Log Analytics + App Insights | 1 GB/day cap, 30-day retention, 50 % sampling |
| Budget `budget-whereuat` | €130, alerts at 50/80/100 % actual and 100 % forecast to `WHEREUAT_ALERT_EMAIL` |

Identities and roles:

- **Backend** (user-assigned identity): AcrPull, Key Vault Secrets User, Communication and Email Service Owner, and the
  Redis access policy.
- **Function**: Storage Blob Data Owner, and Contributor on the cache for the hourly export (#8).
- **Deployer**: Key Vault Secrets Officer, and Storage Blob Data Contributor so `azd deploy` can upload the Function
  package.

Secret values never pass through the templates. `scripts/bootstrap.sh` generates the ES256 key pair and the code
secret with `openssl` on the first run and writes them straight to Key Vault. The backend reads them through Key Vault
references.

## Deploy

Prerequisites: Azure CLI, [azd](https://aka.ms/azd), Docker, JDK 25 and Maven. Sign in with `az login` and
`azd auth login`, and register the resource providers (one-time, design §16.5).

```sh
azd env new whereuat --location swedencentral --subscription <subscription-id>
azd env set WHEREUAT_ALERT_EMAIL <you@example.com>
azd up            # provision (runs the bootstrap hook) + build and deploy backend and Function
```

`azd provision` alone applies template changes and keeps the image the backend runs now (images are only shipped by
`azd deploy`, locally or from CI), so provisioning from an old checkout can't roll the app back. `azd deploy backend`
or `azd deploy qr` ship code only. Outputs
(`azd env get-values`): `BACKEND_URL`, `QR_URL`, `REDIS_HOST`, `AZURE_CONTAINER_REGISTRY_ENDPOINT`.

Point the app at it with `EXPO_PUBLIC_API_URL=$BACKEND_URL`, `EXPO_PUBLIC_WS_URL=wss://<backend host>/ws` and
`EXPO_PUBLIC_QR_URL=$QR_URL`.

## Scale for a load test, then back (design §16.4)

```sh
azd env set WHEREUAT_BACKEND_CPU 2           # 2 vCPU / 4 GiB per replica
azd env set WHEREUAT_REDIS_SKU Balanced_B3
azd provision
# ... run the test ...
azd env set WHEREUAT_BACKEND_CPU 1
azd env set WHEREUAT_REDIS_SKU Balanced_B1
azd provision
```

`WHEREUAT_BACKEND_MAX_REPLICAS` accepts 1–3; the template refuses anything above the cost ceiling.

## Tear down (by 2026-12-16)

```sh
azd down --purge --force
```

`--purge` also removes the soft-deleted Key Vault. Afterwards, check Cost Management for anything left.

## Not here yet

- Load-test ACA Jobs and the internal-ingress token app (§17.2, #34): with the simulator (#19).
- Alert on failed Redis exports: with the export Function (#8).
- Scheduled teardown (#17) and CI/CD (#16): GitHub Actions with OIDC.
