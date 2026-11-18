#!/usr/bin/env bash
# Sends a correctly signed payment notification to the running service.
# Usage: scripts/send-webhook.sh [eventId] [tenantId] [amount]
# Run it twice with the same eventId to see the duplicate being absorbed.
set -euo pipefail

EVENT_ID="${1:-evt_demo_001}"
TENANT="${2:-acme-corp}"
AMOUNT="${3:-2500.00}"
SECRET="${WEBHOOK_SECRET:-dev-shared-secret-change-me}"
URL="${URL:-http://localhost:8080/api/v1/webhooks/payments}"

BODY=$(printf '{"eventId":"%s","tenantId":"%s","amount":"%s","currency":"INR","settledAt":"2026-09-15T10:32:00Z"}' \
  "$EVENT_ID" "$TENANT" "$AMOUNT")

# HMAC-SHA256 over the exact bytes we are about to send.
SIG=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')

curl -i -X POST "$URL" \
  -H "Content-Type: application/json" \
  -H "X-Signature: sha256=$SIG" \
  --data-binary "$BODY"
echo
