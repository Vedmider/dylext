#!/usr/bin/env bash
# Re-ingest every spec and the transformation docs into Sestacon via the gateway (after a sestacon rebuild wipes data).
set -uo pipefail
cd "$(dirname "$0")/../.."
ok=0; fail=0
for f in specs/S*.md docs/transformation/GAP-FIX-PLAN.md; do
  c=$(curl -s -o /dev/null -w '%{http_code}' -m 30 -X POST "http://localhost:${DX_PORT:-18070}/api/ingest" \
      -F "files=@$f;type=text/markdown" -F "sourceSystem=dylext-transformation")
  if [ "$c" = 200 ]; then ok=$((ok+1)); else fail=$((fail+1)); echo "FAIL $f $c"; fi
  sleep 1.1   # ingest bucket is 60 rpm
done
echo "ingested ok=$ok fail=$fail"
