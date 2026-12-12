# WhereUAt QR Function

Run commands from `functions/qr` with Maven 3.9+, a JDK (Java 25 in Azure,
Java 21 bytecode) and Azure Functions Core Tools v4.

```powershell
Copy-Item local.settings.example.json local.settings.json
mvn package
mvn azure-functions:run
```

On macOS or Linux:

```bash
cp local.settings.example.json local.settings.json
mvn package
mvn azure-functions:run
```

With the backend running, use a backend access token as a Bearer token on
`GET /api/qr/{joinCode}?size=512` at http://localhost:7071. The PNG encodes
`whereuat://join/{joinCode}`. Codes accept 1 to 64 Base64URL characters.
Size defaults to 512 and accepts 128 through 1024 pixels. Send the ETag in
`If-None-Match` to revalidate. Invalid credentials return 401, invalid inputs
400 and unavailable key infrastructure 503. No Redis or membership lookup is required.

## Local tests

`mvn test` generates ephemeral ES256 keys, serves a local JWKS and decodes the PNG.
To exercise the real HTTP trigger without the backend, build first and start a
fresh host from the packaged directory in one terminal:

```powershell
$env:FUNCTIONS_WORKER_RUNTIME = 'java'
$env:WHEREUAT_JWKS_URL = 'http://127.0.0.1:18081/.well-known/jwks.json'
Set-Location target/azure-functions/whereuat-qr
func start
```

On macOS or Linux:

```bash
export FUNCTIONS_WORKER_RUNTIME=java
export WHEREUAT_JWKS_URL=http://127.0.0.1:18081/.well-known/jwks.json
cd target/azure-functions/whereuat-qr
func start
```

In another terminal from `functions/qr` run
`mvn test "-Dqr.test.jwksPort=18081"`. Restart the host before repeating
because the test generates a new public key and the worker caches keys.

## Deployment

Deploy the contents of `target/azure-functions/whereuat-qr` to a Java 25
Linux Flex Consumption app provisioned by infrastructure. Set WHEREUAT_JWKS_URL
to the trusted HTTPS backend endpoint and match WHEREUAT_JWT_ISSUER (default
`whereuat`). Use shared backend signing keys across replicas. Keep request URL
collection disabled on the host, proxies and telemetry exporters. Verify with a
synthetic code before enabling production traffic. The path contains a secret.

### Post-deployment check for #15 and #25

The host disables extended HTTP collection and sets `Host.Results` to
`None` to protect join codes. This suppresses standard request telemetry,
including counts, durations and failure rates. For #25, track 5xx responses
using a custom counter without URLs, join codes or user identifiers.

On the deployed app, send an authenticated GET with a fresh synthetic code
and confirm HTTP 200. Record the UTC time. In the application's Logs blade,
replace the marker below with that synthetic code and run the query after
ingestion. Never use a real group code.

```kusto
union withsource=Table requests, traces, exceptions, dependencies, customEvents
| where timestamp > ago(15m)
| extend eventText = tostring(pack_all())
| summarize events=count(), exposed=countif(eventText contains "REPLACE_WITH_SYNTHETIC_CODE") by Table
```

Confirm the telemetry pipeline is active in the same time window. Investigate
any nonzero exposure before rollout. An empty result alone is inconclusive.
Check any edge logs separately.

## Hourly Redis export (`RedisExport`, #8)

A timer (`0 0 * * * *`, UTC) exports the Azure Managed Redis database to `redis-backups/{yyyy-MM-dd-HH}/` in the
Function's storage account (design §6.4). The Function's managed identity calls the AMR `export` action (Contributor
on the cache) and signs a 2-hour user delegation SAS for the folder (Storage Blob Data Owner) with the permissions
AMR export requires (`racwdtm`; AMR also refuses a SAS that ends less than 1 h ahead). A lifecycle rule
deletes exports older than 24 h. A failed export is logged as `SEVERE` (`Redis export failed: …`, SAS signature
removed) and fails the run, which is what the alert in #25 watches. Settings, all set by `infra/`:
`REDIS_DATABASE_ID`, `BACKUP_BLOB_ENDPOINT`, `BACKUP_CONTAINER`.

To run it now, outside the schedule:

```sh
key=$(az functionapp keys list -g rg-whereuat -n <function app> --query masterKey -o tsv)
curl -X POST "https://<function app>.azurewebsites.net/admin/functions/RedisExport" \
  -H "x-functions-key: $key" -H "Content-Type: application/json" -d '{"input":""}'
```

### Restore (runbook)

Expected loss: up to 1 h of sign-ups and group changes; locations come back within seconds of reconnecting.

1. If the cache is gone, recreate it from the templates (`azd provision`), never by hand: same SKU and OSS cluster
   policy.
2. Pick the latest export folder: `az storage blob list --account-name <storage> -c redis-backups --auth-mode login
   --query "[].name" -o tsv`. A cache with several shards writes **one `.rdb.gz` per shard** into the folder; the
   import needs all of them.
3. Import every file of the folder. AMR wants a SAS with `read` + `add` that still has **at least 1 h** left when it
   checks it (and a start time, if any, at least 15 min in the past), so sign one for 2 h without a start time.
   **The import flushes the target database first.**

   ```sh
   storage=<storage>; cache=<cache>; folder=<yyyy-MM-dd-HH>
   expiry=$(date -u -d '+2 hours' +%Y-%m-%dT%H:%MZ)   # macOS: date -u -v+2H +%Y-%m-%dT%H:%MZ
   sas=$(az storage container generate-sas --account-name "$storage" -n redis-backups --as-user --auth-mode login \
     --permissions ra --expiry "$expiry" -o tsv)
   uris=$(az storage blob list --account-name "$storage" -c redis-backups --prefix "$folder/" --auth-mode login \
     --query "[].name" -o tsv | while read -r name; do
       echo "https://$storage.blob.core.windows.net/redis-backups/$name?$sas"; done)
   echo "$uris" | wc -l   # one per shard
   az redisenterprise database import --cluster-name "$cache" -g rg-whereuat --sas-uris $uris
   ```

   Signing a user delegation SAS needs a data role on the storage account (e.g. Storage Blob Data Contributor) for
   whoever runs this.

4. Restart the backend revision so near-caches and pub/sub subscriptions start clean
   (`az containerapp revision restart …`). Clients reconnect and resend their locations.
