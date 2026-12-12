targetScope = 'subscription'

// The part that must exist before secret values can be set: resource group and Key Vault.
// Deployed by the preprovision hook (scripts/bootstrap.sh) and again as part of main.bicep.

@description('azd environment name')
param environmentName string

param location string

@description('Object id of the person or pipeline running the deployment; gets Key Vault Secrets Officer')
param principalId string

@allowed(['User', 'ServicePrincipal'])
param principalType string = 'User'

param tags object

var resourceGroupName = 'rg-whereuat'

resource rg 'Microsoft.Resources/resourceGroups@2024-03-01' = {
  name: resourceGroupName
  location: location
  tags: tags
}

module keyVault 'modules/keyvault.bicep' = {
  name: 'keyvault'
  scope: rg
  params: {
    name: 'kv-whereuat-${take(uniqueString(subscription().id, environmentName), 8)}'
    location: location
    tags: tags
    officerPrincipalId: principalId
    officerPrincipalType: principalType
  }
}

output resourceGroupName string = rg.name
output keyVaultName string = keyVault.outputs.name
output keyVaultUri string = keyVault.outputs.uri
