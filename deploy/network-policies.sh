#!/usr/bin/env bash
# The container-to-container policies the four apps need (PLAN.md, D "CF", post-push). Idempotent.
# Run from the org and space the apps are in, after the first cf push.
set -euo pipefail

for role in coder reviewer deployer; do
  # The orchestrator calls each host over C2C TLS (Envoy, port 61443)
  cf add-network-policy sdlc-agent "sdlc-$role" --protocol tcp --port 61443
  # Each host exchanges the user's token with the broker on the broker's own mTLS port
  cf add-network-policy "sdlc-$role" agent-credential-broker --protocol tcp --port 8443
done
cf add-network-policy sdlc-agent agent-credential-broker --protocol tcp --port 8443

# cloud-foundry-mcp fetches the deployer's build from its one-time bits URL
cf add-network-policy cloud-foundry-mcp-server sdlc-deployer --protocol tcp --port 8080
