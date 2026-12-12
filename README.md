# WhereUAt

Live location sharing for festival groups: scan a friend's QR code to join their group, then see everyone on a map.

| Folder | What | How to run it |
| ------ | ---- | ------------- |
| [`backend/`](backend/README.md) | Spring Boot 4.2 / Java 25 API + WebSockets, Redis only | `./mvnw spring-boot:run` (starts Redis and Mailpit via Docker) |
| [`mobile/`](mobile/README.md) | Expo app | `npm install`, then see its README |
| [`functions/qr/`](functions/qr/README.md) | Azure Function that renders join-code QR images | `mvn package && mvn azure-functions:run` |
| [`loadgen/`](loadgen/README.md) | Load-test seeder, cleanup and WebSocket simulator | see its README |
| [`infra/`](infra/README.md) | Bicep templates for all Azure resources, deployed with `azd` | `azd up` |
| [`design/`](design/architecture.md) | Architecture doc: the source of truth for decisions | — |

Run each command from its folder. The root `azure.yaml` is the `azd` project that deploys the backend and the QR Function.

Prerequisites: JDK 25, Node 24, Docker, Azure Functions Core Tools v4, Azure CLI / `azd`
([design §13](design/architecture.md#13-local-development)).
