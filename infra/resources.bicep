// Everything inside rg-whereuat except the Key Vault (core.bicep). Design §3, §6.4, §11.3, §11.5, §16.
param environmentName string
param location string
param tags object
param principalId string
param principalType string
param alertEmail string
param keyVaultName string
@description('Whether the backend container app exists already (azd sets SERVICE_BACKEND_RESOURCE_EXISTS)')
param backendExists bool
param backendCpu int
param backendMaxReplicas int
param redisSku string
@description('Load tests only: lets the deployer seed synthetic users straight into Redis (Entra ID)')
param deployerRedisAccess bool
param budgetStartDate string
@description('GitHub repository (owner/name) whose `main` branch may deploy and tear down (#16, #17)')
param githubRepository string
@description('The same repository as GitHub identifies it with ids (owner@ownerId/name@repoId), for OIDC subjects')
param githubRepositoryIds string

var suffix = take(uniqueString(subscription().id, environmentName), 8)
var roles = {
  acrPull: '7f951dda-4ed3-4680-a7ca-43fe172d538d'
  keyVaultSecretsUser: '4633458b-17de-408a-b874-0445c86b69e6'
  emailServiceOwner: '09976791-48a7-449e-bb21-39d1a415f350'
  storageBlobDataOwner: 'b7e6dc6d-f1e8-4753-8033-0f276bb0955b'
  storageBlobDataContributor: 'ba92f5b4-2d11-453d-a403-e96b0029c9fe'
  contributor: 'b24988ac-6180-42a0-ab88-20f7382dd24c'
  acrPush: '8311e382-0749-4cb8-b61a-304f252e45ec'
}
// Until the first `azd deploy` the app runs a placeholder. It listens on 8080 like the backend, so ingress is right
// from the start and the first `azd up` serves the backend at once; it has no /actuator endpoints, so the health
// probes are only added by the next provision.
var placeholderImage = 'mcr.microsoft.com/dotnet/samples:aspnetapp'
var backendName = 'ca-backend-${suffix}'

resource vault 'Microsoft.KeyVault/vaults@2023-07-01' existing = {
  name: keyVaultName
}

// ---------------------------------------------------------------------------------------------------------------
// Monitoring: Log Analytics capped at 1 GB/day, App Insights with sampling (design §16.4)

resource logs 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: 'log-whereuat-${suffix}'
  location: location
  tags: tags
  properties: {
    sku: { name: 'PerGB2018' }
    retentionInDays: 30
    workspaceCapping: { dailyQuotaGb: 1 }
  }
}

resource appInsights 'Microsoft.Insights/components@2020-02-02' = {
  name: 'appi-whereuat-${suffix}'
  location: location
  tags: tags
  kind: 'web'
  properties: {
    Application_Type: 'web'
    WorkspaceResourceId: logs.id
    SamplingPercentage: 50
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Identities and the registry

resource backendIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-backend-${suffix}'
  location: location
  tags: tags
}

resource functionIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-func-${suffix}'
  location: location
  tags: tags
}

resource registry 'Microsoft.ContainerRegistry/registries@2023-07-01' = {
  name: 'crwhereuat${suffix}'
  location: location
  tags: tags
  sku: { name: 'Basic' }
  properties: { adminUserEnabled: false }
}

resource backendAcrPull 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(registry.id, backendIdentity.id, roles.acrPull)
  scope: registry
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.acrPull)
    principalId: backendIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

resource backendSecretsUser 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(vault.id, backendIdentity.id, roles.keyVaultSecretsUser)
  scope: vault
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.keyVaultSecretsUser)
    principalId: backendIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Azure Managed Redis: Balanced B1 with HA, hourly RDB, OSS cluster policy, Entra ID only (design §3, §6.4, §8.2.5)

resource redis 'Microsoft.Cache/redisEnterprise@2025-07-01' = {
  name: 'redis-whereuat-${suffix}'
  location: location
  tags: tags
  sku: { name: redisSku }
  properties: {
    minimumTlsVersion: '1.2'
    // No private endpoints for cost (design §11.5): Entra ID + TLS on the public endpoint.
    publicNetworkAccess: 'Enabled'
    // Required for RDB persistence on AMR (design §6.4).
    highAvailability: 'Enabled'
  }
}

resource redisDatabase 'Microsoft.Cache/redisEnterprise/databases@2025-07-01' = {
  parent: redis
  name: 'default'
  properties: {
    clientProtocol: 'Encrypted'
    port: 10000
    // OSS cluster: sharded pub/sub (SPUBLISH/SSUBSCRIBE) needs it; the backend runs a cluster-aware client.
    clusteringPolicy: 'OSSCluster'
    evictionPolicy: 'NoEviction'
    persistence: {
      rdbEnabled: true
      rdbFrequency: '1h'
    }
    accessKeysAuthentication: 'Disabled'
  }
}

resource backendRedisAccess 'Microsoft.Cache/redisEnterprise/databases/accessPolicyAssignments@2025-07-01' = {
  parent: redisDatabase
  name: 'backend'
  properties: {
    accessPolicyName: 'default'
    user: { objectId: backendIdentity.properties.principalId }
  }
}

// Load tests only (#20): the deployer seeds and cleans up synthetic users. Off by default; switched on and off with
// WHEREUAT_DEPLOYER_REDIS_ACCESS + azd provision, never in the portal.
resource deployerRedisAccessPolicy 'Microsoft.Cache/redisEnterprise/databases/accessPolicyAssignments@2025-07-01' = if (deployerRedisAccess && !empty(principalId)) {
  parent: redisDatabase
  name: 'deployer'
  properties: {
    accessPolicyName: 'default'
    user: { objectId: principalId }
  }
}

// The hourly export (#8) calls the ARM export action on the database.
resource functionRedisContributor 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(redis.id, functionIdentity.id, roles.contributor)
  scope: redis
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.contributor)
    principalId: functionIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Email: Azure Communication Services with the Azure-managed sender domain (design §11.3)

resource emailService 'Microsoft.Communication/emailServices@2023-04-01' = {
  name: 'ecs-whereuat-${suffix}'
  location: 'global'
  tags: tags
  properties: { dataLocation: 'Europe' }
}

resource emailDomain 'Microsoft.Communication/emailServices/domains@2023-04-01' = {
  parent: emailService
  name: 'AzureManagedDomain'
  location: 'global'
  tags: tags
  properties: {
    domainManagement: 'AzureManaged'
    userEngagementTracking: 'Disabled'
  }
}

resource communication 'Microsoft.Communication/communicationServices@2023-04-01' = {
  name: 'acs-whereuat-${suffix}'
  location: 'global'
  tags: tags
  properties: {
    dataLocation: 'Europe'
    linkedDomains: [emailDomain.id]
  }
}

resource backendEmail 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(communication.id, backendIdentity.id, roles.emailServiceOwner)
  scope: communication
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.emailServiceOwner)
    principalId: backendIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Backend: Container Apps (Consumption), WebSockets through the default ingress, 1-3 replicas (design §3, §9.4)

resource environment 'Microsoft.App/managedEnvironments@2025-01-01' = {
  name: 'cae-whereuat-${suffix}'
  location: location
  tags: tags
  properties: {
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logs.properties.customerId
        sharedKey: logs.listKeys().primarySharedKey
      }
    }
  }
}

var secretNames = {
  WHEREUAT_JWT_PRIVATE_KEY: 'jwt-private-key'
  WHEREUAT_JWT_PUBLIC_KEY: 'jwt-public-key'
  WHEREUAT_CODE_SECRET: 'code-secret'
}
var secretEnv = [for secret in items(secretNames): { name: secret.key, secretRef: secret.value }]

// Provisioning keeps whatever image runs now: images are shipped by `azd deploy` (locally or from CI, #16).
module currentImage 'modules/current-image.bicep' = if (backendExists) {
  name: 'backend-current-image'
  params: { containerAppName: backendName }
}

var backendImage = backendExists ? currentImage!.outputs.image : placeholderImage
var hasBackendImage = backendImage != placeholderImage

resource backend 'Microsoft.App/containerApps@2025-01-01' = {
  name: backendName
  location: location
  tags: union(tags, { 'azd-service-name': 'backend' })
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: { '${backendIdentity.id}': {} }
  }
  dependsOn: [backendAcrPull, backendSecretsUser]
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        external: true
        targetPort: 8080
        // `auto` serves HTTP/1.1 with WebSocket upgrades.
        transport: 'auto'
        allowInsecure: false
      }
      registries: [
        {
          server: registry.properties.loginServer
          identity: backendIdentity.id
        }
      ]
      // Values live only in Key Vault; they are set by scripts/bootstrap.sh, never by the templates.
      secrets: [for secret in items(secretNames): {
        name: secret.value
        keyVaultUrl: '${vault.properties.vaultUri}secrets/${secret.value}'
        identity: backendIdentity.id
      }]
    }
    template: {
      terminationGracePeriodSeconds: 30
      containers: [
        {
          name: 'backend'
          image: backendImage
          resources: {
            cpu: json(string(backendCpu))
            memory: '${backendCpu * 2}Gi'
          }
          env: concat([
            // Cluster-aware client for the OSS cluster policy, Entra ID instead of keys (#22).
            { name: 'SPRING_DATA_REDIS_CLUSTER_NODES', value: '${redis.properties.hostName}:10000' }
            // Shards are advertised by IP; TLS only names the cache host (#22).
            { name: 'REDIS_CLUSTER_ANNOUNCED_HOST', value: redis.properties.hostName }
            { name: 'REDIS_SSL', value: 'true' }
            { name: 'REDIS_AUTH', value: 'entra' }
            { name: 'REDIS_SHARDED_PUBSUB', value: 'true' }
            { name: 'AZURE_CLIENT_ID', value: backendIdentity.properties.clientId }
            { name: 'EMAIL_MODE', value: 'acs' }
            { name: 'ACS_ENDPOINT', value: 'https://${communication.properties.hostName}' }
            { name: 'EMAIL_FROM', value: 'DoNotReply@${emailDomain.properties.mailFromSenderDomain}' }
            { name: 'APPLICATIONINSIGHTS_CONNECTION_STRING', value: appInsights.properties.ConnectionString }
          ], secretEnv)
          probes: hasBackendImage
            ? [
                {
                  type: 'Startup'
                  httpGet: { path: '/actuator/health/liveness', port: 8080 }
                  periodSeconds: 5
                  failureThreshold: 30
                }
                {
                  type: 'Liveness'
                  httpGet: { path: '/actuator/health/liveness', port: 8080 }
                  periodSeconds: 20
                }
                {
                  type: 'Readiness'
                  httpGet: { path: '/actuator/health/readiness', port: 8080 }
                  periodSeconds: 10
                }
              ]
            : []
        }
      ]
      scale: {
        minReplicas: 1
        maxReplicas: backendMaxReplicas
        // HTTP concurrency doesn't reflect long-lived WebSockets (design §9.4).
        rules: [
          {
            name: 'cpu'
            custom: {
              type: 'cpu'
              metadata: { type: 'Utilization', value: '70' }
            }
          }
        ]
      }
    }
  }
}

// ---------------------------------------------------------------------------------------------------------------
// QR Function (Flex Consumption) and its storage, which also holds the hourly Redis exports (design §6.4, §7.2)

resource storage 'Microsoft.Storage/storageAccounts@2023-05-01' = {
  name: 'stwhereuat${suffix}'
  location: location
  tags: tags
  kind: 'StorageV2'
  sku: { name: 'Standard_LRS' }
  properties: {
    accessTier: 'Hot'
    allowBlobPublicAccess: false
    // Identities only: the Function host and the user delegation SAS for exports (#8).
    allowSharedKeyAccess: false
    minimumTlsVersion: 'TLS1_2'
  }
}

resource blobService 'Microsoft.Storage/storageAccounts/blobServices@2023-05-01' = {
  parent: storage
  name: 'default'
}

resource deploymentsContainer 'Microsoft.Storage/storageAccounts/blobServices/containers@2023-05-01' = {
  parent: blobService
  name: 'deployments'
}

resource backupsContainer 'Microsoft.Storage/storageAccounts/blobServices/containers@2023-05-01' = {
  parent: blobService
  name: 'redis-backups'
}

resource backupRetention 'Microsoft.Storage/storageAccounts/managementPolicies@2023-05-01' = {
  parent: storage
  name: 'default'
  properties: {
    policy: {
      rules: [
        {
          name: 'delete-redis-exports-after-24h'
          enabled: true
          type: 'Lifecycle'
          definition: {
            filters: { blobTypes: ['blockBlob'], prefixMatch: ['redis-backups/'] }
            actions: { baseBlob: { delete: { daysAfterCreationGreaterThan: 1 } } }
          }
        }
      ]
    }
  }
}

resource functionStorageOwner 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(storage.id, functionIdentity.id, roles.storageBlobDataOwner)
  scope: storage
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.storageBlobDataOwner)
    principalId: functionIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// `azd deploy` uploads the Function package with the deployer's identity (shared keys are off).
resource deployerStorage 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (!empty(principalId)) {
  name: guid(storage.id, principalId, roles.storageBlobDataContributor)
  scope: storage
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.storageBlobDataContributor)
    principalId: principalId
    principalType: principalType
  }
}

resource functionPlan 'Microsoft.Web/serverfarms@2024-04-01' = {
  name: 'plan-func-${suffix}'
  location: location
  tags: tags
  kind: 'functionapp'
  sku: { name: 'FC1', tier: 'FlexConsumption' }
  properties: { reserved: true }
}

resource qrFunction 'Microsoft.Web/sites@2024-04-01' = {
  name: 'func-whereuat-${suffix}'
  location: location
  tags: union(tags, { 'azd-service-name': 'qr' })
  kind: 'functionapp,linux'
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: { '${functionIdentity.id}': {} }
  }
  dependsOn: [functionStorageOwner]
  properties: {
    serverFarmId: functionPlan.id
    httpsOnly: true
    functionAppConfig: {
      deployment: {
        storage: {
          type: 'blobContainer'
          value: '${storage.properties.primaryEndpoints.blob}${deploymentsContainer.name}'
          authentication: {
            type: 'UserAssignedIdentity'
            userAssignedIdentityResourceId: functionIdentity.id
          }
        }
      }
      scaleAndConcurrency: {
        // Hard cap (design §16.4).
        maximumInstanceCount: 10
        instanceMemoryMB: 2048
      }
      runtime: { name: 'java', version: '25' }
    }
    siteConfig: {
      minTlsVersion: '1.2'
      appSettings: [
        { name: 'AzureWebJobsStorage__accountName', value: storage.name }
        { name: 'AzureWebJobsStorage__credential', value: 'managedidentity' }
        { name: 'AzureWebJobsStorage__clientId', value: functionIdentity.properties.clientId }
        { name: 'AZURE_CLIENT_ID', value: functionIdentity.properties.clientId }
        { name: 'APPLICATIONINSIGHTS_CONNECTION_STRING', value: appInsights.properties.ConnectionString }
        { name: 'WHEREUAT_JWKS_URL', value: 'https://${backend.properties.configuration.ingress.fqdn}/.well-known/jwks.json' }
        { name: 'WHEREUAT_JWT_ISSUER', value: 'whereuat' }
        // Hourly export (#8): the database to export and where to (user delegation SAS on redis-backups).
        { name: 'REDIS_DATABASE_ID', value: redisDatabase.id }
        { name: 'BACKUP_BLOB_ENDPOINT', value: storage.properties.primaryEndpoints.blob }
        { name: 'BACKUP_CONTAINER', value: backupsContainer.name }
      ]
    }
  }
}

// ---------------------------------------------------------------------------------------------------------------
// GitHub Actions (OIDC, no stored secrets). Two identities, each trusted only by one GitHub environment of this
// repository, so the deploy workflow can never act as the teardown:
// - deploy (#16, environment `production`): Contributor on this resource group, AcrPush, blob upload.
// - teardown (#17, environment `teardown`): Contributor on this resource group (deletes it) plus a custom
//   subscription role in main.bicep that can only read deployments and purge deleted Key Vaults.

var githubIdentities = {
  deploy: 'production'
  teardown: 'teardown'
}

resource github 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = [for item in items(githubIdentities): {
  name: 'id-github-${item.key}-${suffix}'
  location: location
  tags: tags
}]

// GitHub sends either subject format depending on the repository's settings: by name, or by owner/repository ids
// (`repo:owner@id/name@id:...`, what this repository sends today). Each identity trusts both.
var githubSubjectFormats = [
  { repository: githubRepository, suffix: '' }
  { repository: githubRepositoryIds, suffix: '-ids' }
]
// One credential per identity and subject format.
var githubCredentials = flatten(map(range(0, length(githubIdentities)), i => map(githubSubjectFormats, format => {
  identity: i
  environment: items(githubIdentities)[i].value
  repository: format.repository
  suffix: format.suffix
})))

@batchSize(1) // Azure rejects concurrent writes of federated credentials on one identity.
resource githubCredential 'Microsoft.ManagedIdentity/userAssignedIdentities/federatedIdentityCredentials@2023-01-31' = [for credential in githubCredentials: {
  parent: github[credential.identity]
  name: 'github-${credential.environment}${credential.suffix}'
  properties: {
    issuer: 'https://token.actions.githubusercontent.com'
    subject: 'repo:${credential.repository}:environment:${credential.environment}'
    audiences: ['api://AzureADTokenExchange']
  }
}]

resource githubGroupContributor 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for (item, i) in items(githubIdentities): {
  name: guid(resourceGroup().id, github[i].id, roles.contributor)
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.contributor)
    principalId: github[i].properties.principalId
    principalType: 'ServicePrincipal'
  }
}]

// items() sorts by key: index 0 is deploy, 1 is teardown.
resource githubAcrPush 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(registry.id, github[0].id, roles.acrPush)
  scope: registry
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.acrPush)
    principalId: github[0].properties.principalId
    principalType: 'ServicePrincipal'
  }
}

resource githubStorage 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(storage.id, github[0].id, roles.storageBlobDataContributor)
  scope: storage
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.storageBlobDataContributor)
    principalId: github[0].properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Budget: €130 with alerts at 50/80/100 % actual and 100 % forecast (design §16.4)

resource budget 'Microsoft.Consumption/budgets@2023-11-01' = {
  name: 'budget-whereuat'
  properties: {
    category: 'Cost'
    amount: 130
    timeGrain: 'Monthly'
    timePeriod: { startDate: budgetStartDate }
    notifications: {
      actual50: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 50, thresholdType: 'Actual', contactEmails: [alertEmail] }
      actual80: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 80, thresholdType: 'Actual', contactEmails: [alertEmail] }
      actual100: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 100, thresholdType: 'Actual', contactEmails: [alertEmail] }
      forecast100: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 100, thresholdType: 'Forecasted', contactEmails: [alertEmail] }
    }
  }
}

output registryLoginServer string = registry.properties.loginServer
output containerAppsEnvironmentName string = environment.name
output backendUrl string = 'https://${backend.properties.configuration.ingress.fqdn}'
output qrUrl string = 'https://${qrFunction.properties.defaultHostName}/api/qr'
output redisHost string = redis.properties.hostName
output githubDeployPrincipalId string = github[0].properties.principalId
output githubDeployClientId string = github[0].properties.clientId
output githubTeardownPrincipalId string = github[1].properties.principalId
output githubTeardownClientId string = github[1].properties.clientId
