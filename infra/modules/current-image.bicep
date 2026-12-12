// The image the backend runs now, so `azd provision` never rolls back an image deployed by CI (#16).
param containerAppName string

resource app 'Microsoft.App/containerApps@2025-01-01' existing = {
  name: containerAppName
}

output image string = app.properties.template.containers[0].image
