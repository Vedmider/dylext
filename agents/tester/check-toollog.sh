#!/usr/bin/env bash
# S5.33 (UC-G33.1): every TOOL-LOG entry is a well-formed FALLBACK/VERIFY/VIOLATION line; exit 1 lists the bad ones.
# Usage: agents/tester/check-toollog.sh [--since YYYY-MM-DD]  (with --since: also fail when no entry exists since then)
set -euo pipefail
LOG="$(dirname "$0")/TOOL-LOG.md"
since=""
[ "${1:-}" = "--since" ] && since="${2:?date}"
bad=$(grep -nE '^(FALLBACK|VERIFY|VIOLATION[A-Z-]*) ' "$LOG" | awk -F'|' 'NF < 5 {print}' || true)
if [ -n "$bad" ]; then
  echo "malformed entries (need >= 5 '|'-separated fields):"; echo "$bad" | cut -c1-160; exit 1
fi
if [ -n "$since" ]; then
  n=$(grep -cE "^(FALLBACK|VERIFY|VIOLATION[A-Z-]*) .*\| ${since}|^(FALLBACK|VERIFY).*${since}" "$LOG" || true)
  [ "$n" -gt 0 ] || { echo "no TOOL-LOG entry since $since: log every built-in read/grep with agents/tester/fallback"; exit 1; }
fi
echo "TOOL-LOG ok ($(grep -cE '^(FALLBACK|VERIFY|VIOLATION)' "$LOG") entries)"
