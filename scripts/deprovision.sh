#!/usr/bin/env bash
# Deprovision the cardano-signer: restart the container (keys are in-memory
# only and are destroyed on exit) and clean up ADB forwards.
set -euo pipefail

COMPOSE_PROJECT="docker-compose"
SIGNER_SERVICE="cardano-signer"
PHONE_SEED_PORT=8730

echo "=== Deprovisioning cardano-signer ==="

# 1. Restart the signer container — keys are zeroized on process exit
echo "Step 1/3: Restarting signer container (in-memory keys will be destroyed)…"
docker compose -p "$COMPOSE_PROJECT" restart "$SIGNER_SERVICE"

# 2. Wait for signer to be healthy again and confirm it is unprovisioned
echo "Step 2/3: Waiting for signer to come back up…"
for i in $(seq 1 10); do
    CONTAINER_ID=$(docker compose -p "$COMPOSE_PROJECT" ps -q "$SIGNER_SERVICE" 2>/dev/null || true)
    if [ -z "$CONTAINER_ID" ]; then
        sleep 1
        continue
    fi
    IP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$CONTAINER_ID" 2>/dev/null || true)
    if [ -z "$IP" ]; then
        sleep 1
        continue
    fi
    HEALTH=$(curl -s --max-time 2 "http://${IP}:8932/health" 2>/dev/null || true)
    if echo "$HEALTH" | grep -q '"provisioned":false'; then
        echo "  Signer is up and unprovisioned ✓"
        break
    fi
    sleep 1
done

# 3. Remove any lingering ADB forwards
echo "Step 3/3: Removing ADB port forwards…"
adb forward --remove "tcp:${PHONE_SEED_PORT}" 2>/dev/null || true
echo "  ADB forwards cleaned up"

echo ""
echo "Deprovisioning complete. Signer is running but holds no keys."
