targetScope = 'subscription'

// All production infrastructure of WhereUAt (design §3, §16). Nothing is created or changed outside these templates:
// scaling for a load test is a parameter change here followed by `azd provision` (design §1).

@minLength(1)
@description('azd environment name')
param environmentName string

@description('Sweden Central: cheapest nearby EU region for AMR and ACA (design §3)')
param location string = 'swedencentral'

@description('Object id of the person or pipeline running the deployment')
param principalId string

@allowed(['User', 'ServicePrincipal'])
param principalType string = 'User'

@description('Receives the budget alerts')
param alertEmail string

@description('Set by azd: whether the backend container app exists (then its current image is kept)')
param backendExists bool = false

@description('Backend replica size: 1 vCPU / 2 GiB idle, 2 vCPU / 4 GiB for the 100k-user peak (design §9.4)')
@allowed([1, 2])
param backendCpu int = 1

@minValue(1)
@maxValue(3)
@description('Hard cost ceiling (design §16.4)')
param backendMaxReplicas int = 3

@allowed(['Balanced_B1', 'Balanced_B3'])
@description('B3 only for load tests and demos, then back to B1 (design §16.4)')
param redisSku string = 'Balanced_B1'

@description('Budget alerts and dates (design §16)')
param budgetStartDate string = '2026-12-01'

@description('GitHub repository whose main branch deploys and tears down through OIDC')
param githubRepository string = 'whereuat-hackstage/whereuat'

var tags = {
  'azd-env-name': environmentName
  project: 'whereuat'
  expiresOn: '2026-12-16'
}

module core 'core.bicep' = {
  name: 'core'
  params: {
    environmentName: environmentName
    location: location
    principalId: principalId
    principalType: principalType
    tags: tags
  }
}

resource rg 'Microsoft.Resources/resourceGroups@2024-03-01' existing = {
  name: 'rg-whereuat'
}

module resources 'resources.bicep' = {
  name: 'resources'
  scope: rg
  params: {
    environmentName: environmentName
    location: location
    tags: tags
    principalId: principalId
    principalType: principalType
    alertEmail: alertEmail
    keyVaultName: core.outputs.keyVaultName
    backendExists: backendExists
    backendCpu: backendCpu
    backendMaxReplicas: backendMaxReplicas
    redisSku: redisSku
    budgetStartDate: budgetStartDate
    githubRepository: githubRepository
  }
}

// The teardown (#17) deletes the resource group and purges the soft-deleted Key Vault, which is a subscription-level
// action; deploying code (#16) only needs the resource group.
resource githubContributor 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(subscription().id, 'github-actions', environmentName)
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', 'b24988ac-6180-42a0-ab88-20f7382dd24c')
    principalId: resources.outputs.githubPrincipalId
    principalType: 'ServicePrincipal'
  }
}

output AZURE_RESOURCE_GROUP string = rg.name
output AZURE_KEY_VAULT_NAME string = core.outputs.keyVaultName
output AZURE_CONTAINER_REGISTRY_ENDPOINT string = resources.outputs.registryLoginServer
output AZURE_CONTAINER_APPS_ENVIRONMENT_NAME string = resources.outputs.containerAppsEnvironmentName
output BACKEND_URL string = resources.outputs.backendUrl
output QR_URL string = resources.outputs.qrUrl
output REDIS_HOST string = resources.outputs.redisHost
output GITHUB_ACTIONS_CLIENT_ID string = resources.outputs.githubClientId
