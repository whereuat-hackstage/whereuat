#!/bin/sh
# preprovision hook: deploys core.bicep (resource group + Key Vault), then creates the secret values that don't
# exist yet. Values are generated here and go straight to Key Vault; they never appear in the repo or templates.
set -eu

: "${AZURE_ENV_NAME:?run through azd}"
location="${AZURE_LOCATION:-swedencentral}"
principal="${AZURE_PRINCIPAL_ID:-$(az ad signed-in-user show --query id -o tsv)}"
principal_type="${AZURE_PRINCIPAL_TYPE:-User}"
tags="{\"azd-env-name\":\"$AZURE_ENV_NAME\",\"project\":\"whereuat\",\"expiresOn\":\"2026-12-16\"}"

vault=$(az deployment sub create --name "whereuat-core-$AZURE_ENV_NAME" --location "$location" \
  --template-file "$(dirname "$0")/../core.bicep" \
  --parameters environmentName="$AZURE_ENV_NAME" location="$location" principalId="$principal" \
    principalType="$principal_type" tags="$tags" \
  --query properties.outputs.keyVaultName.value -o tsv)
echo "Key Vault: $vault"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

# A new role assignment can take a minute to apply.
for attempt in 1 2 3 4 5 6 7 8 9 10 11 12; do
  if existing=$(az keyvault secret list --vault-name "$vault" --query "[].name" -o tsv 2>"$tmp/err"); then
    break
  fi
  [ "$attempt" = 12 ] && { cat "$tmp/err" >&2; exit 1; }
  echo "Waiting for Key Vault access..."; sleep 10
done

has() { printf '%s\n' "$existing" | grep -qx "$1"; }
put() { az keyvault secret set --vault-name "$vault" --name "$1" --file "$2" --output none; echo "Created secret $1"; }

get() { az keyvault secret show --vault-name "$vault" --name "$1" --query value -o tsv > "$2"; }

# The pair is only kept if the stored public key belongs to the stored private key. A run that stopped between the
# two writes (or two provisions at once) leaves a mismatch, which is detected here and repaired by a new pair. Both
# halves are then written private first: a public key is never stored without its private key.
pair_ok=false
if has jwt-private-key && has jwt-public-key; then
  get jwt-private-key "$tmp/stored-private.pem"
  get jwt-public-key "$tmp/stored-public.pem"
  # Compared without whitespace: Key Vault returns the PEM without openssl's trailing newline.
  derived=$(openssl ec -in "$tmp/stored-private.pem" -pubout 2>/dev/null | tr -d ' \n\r')
  if [ -n "$derived" ] && [ "$derived" = "$(tr -d ' \n\r' < "$tmp/stored-public.pem")" ]; then
    pair_ok=true
  else
    echo "JWT key pair in Key Vault doesn't match: replacing it (issued access tokens become invalid)" >&2
  fi
fi
if [ "$pair_ok" = false ]; then
  # EC P-256, PKCS#8 / X.509 PEM (backend README).
  openssl ecparam -name prime256v1 -genkey -noout | openssl pkcs8 -topk8 -nocrypt -out "$tmp/private.pem"
  openssl ec -in "$tmp/private.pem" -pubout -out "$tmp/public.pem" 2>/dev/null
  put jwt-private-key "$tmp/private.pem"
  put jwt-public-key "$tmp/public.pem"
fi
if ! has code-secret; then
  openssl rand -base64 48 | tr -d '\n' > "$tmp/code"
  put code-secret "$tmp/code"
fi
echo "Key Vault secrets ready"
