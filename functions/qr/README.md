# WhereUAt QR Function

Run commands from `functions/qr` with Maven 3.9+, a JDK (Java 25 in Azure,
Java 21 bytecode) and Azure Functions Core Tools v4.

```powershell
Copy-Item local.settings.example.json local.settings.json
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
