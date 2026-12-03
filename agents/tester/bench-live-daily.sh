#!/usr/bin/env bash
# S5.20: the real-session benchmark, at most once a day (bench_live.py skips when today's result exists).
# Cron (not installed automatically, it spends credits): 30 2 * * * bash /local/IdeaProjects/dylext/agents/tester/bench-live-daily.sh
# Env: BENCH_TASKS (10) BENCH_REPS (1) BENCH_MODEL (claude-sonnet-5.5) BENCH_CREDIT_CAP (30)
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p e2e/bench-live
log="e2e/bench-live/$(date +%F).log"
{
  bash agents/tester/dylext.sh up
  bash agents/tester/sestacon.sh status | grep -q UP || bash agents/tester/sestacon.sh up
  bash agents/tester/gateway.sh up
  python3 e2e/bench_live.py --tasks "${BENCH_TASKS:-10}" --reps "${BENCH_REPS:-1}" \
    --model "${BENCH_MODEL:-claude-sonnet-5.5}" --credit-cap "${BENCH_CREDIT_CAP:-30}"
} >> "$log" 2>&1
tail -n 1 "$log"
