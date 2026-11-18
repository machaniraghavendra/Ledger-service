#!/usr/bin/env bash
# End-to-end demo against a running service: create, retry (idempotent), unbalanced, reverse, balance, tenant isolation.
set -euo pipefail
BASE="${BASE:-http://localhost:8080/api/v1}"
KEY="demo-$(date +%s)"
BODY='{"entryDate":"2026-09-15","description":"Customer payment received","lines":[{"accountCode":"1000-BANK","amount":"10000.00","direction":"DEBIT"},{"accountCode":"4000-SALES","amount":"10000.00","direction":"CREDIT"}]}'
H=(-H "Content-Type: application/json" -H "X-Tenant-Id: acme-corp")

echo "== 1. create (expect 201)";  curl -s -o /tmp/e1.json -w "%{http_code}\n" "${H[@]}" -H "Idempotency-Key: $KEY" -d "$BODY" "$BASE/journal-entries"
echo "== 2. same request again (expect 200, same id)"; curl -s -w "\n%{http_code}\n" "${H[@]}" -H "Idempotency-Key: $KEY" -d "$BODY" "$BASE/journal-entries"
echo "== 3. unbalanced (expect 422)"
curl -s -w "\n%{http_code}\n" "${H[@]}" -H "Idempotency-Key: bad-$KEY" \
  -d '{"entryDate":"2026-09-15","description":"x","lines":[{"accountCode":"1000-BANK","amount":"100.00","direction":"DEBIT"},{"accountCode":"4000-SALES","amount":"99.00","direction":"CREDIT"}]}' "$BASE/journal-entries"
ID=$(sed -E 's/.*"id":"([^"]+)".*/\1/' /tmp/e1.json)
echo "== 4. balance before reverse";  curl -s "${H[@]}" "$BASE/accounts/1000-BANK/balance"; echo
echo "== 5. reverse (expect 201)";    curl -s -w "\n%{http_code}\n" "${H[@]}" -X POST "$BASE/journal-entries/$ID/reverse"
echo "== 6. reverse again (expect 409)"; curl -s -w "\n%{http_code}\n" "${H[@]}" -X POST "$BASE/journal-entries/$ID/reverse"
echo "== 7. balance after reverse";   curl -s "${H[@]}" "$BASE/accounts/1000-BANK/balance"; echo
echo "== 8. other tenant reads it (expect 404)"; curl -s -w "\n%{http_code}\n" -H "X-Tenant-Id: globex" "$BASE/journal-entries/$ID"
