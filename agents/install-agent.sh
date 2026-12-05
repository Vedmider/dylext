#!/bin/bash
# Installs the DYLEXT-ONLY agent into ~/.kiro/agents with this repo's absolute path and validates it.
#   dylext  - code-context agent that talks directly to Dylext :18090 (no gateway, no Sestacon).
# For the full stack agent (Dylext + Sestacon via the gateway) install from the dylext-gateway repo.
#   default   app-first hook ON: BLOCKS grep/find/cat until the command says `# app-checked: <reason>`
#   --no-hook disable the hook (the agent still follows the app-first rule from its prompt + skill)
#   --strict  kept as a no-op alias (the hook is now default-on)
set -eu
MODE=strict
case "${1:-}" in
  --no-hook) MODE=off ;;
  --strict) MODE=strict ;;
esac
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
DEST_DIR="${KIRO_AGENTS_DIR:-$HOME/.kiro/agents}"
mkdir -p "$DEST_DIR"
chmod +x "$HERE"/tester/*.sh "$HERE"/tester/dx "$HERE"/hooks/*.py
mkdir -p "$HOME/.kiro/skills/dylext-code"
cp "$HERE/skills/dylext-code/SKILL.md" "$HOME/.kiro/skills/dylext-code/SKILL.md"

for agent in dylext; do
  DEST="$DEST_DIR/$agent.json"
  [ -f "$DEST" ] && cp "$DEST" "$DEST.bak"
  sed -e "s#__REPO__#$REPO#g" -e "s#__APP_FIRST_MODE__#$MODE#g" "$HERE/$agent.json" > "$DEST"
  [ "$MODE" = strict ] || python3 - "$DEST" <<'PY'
import json, sys
p = sys.argv[1]; d = json.load(open(p))
d["hooks"] = [h for h in d.get("hooks", []) if not h["name"].startswith("app-first")]
json.dump(d, open(p, "w"), indent=2)
PY
  echo "installed $DEST"
  kiro-cli agent validate --path "$DEST"
done
echo "app-first hook: $([ "$MODE" = strict ] && echo 'on (default; --no-hook to disable)' || echo 'off (--no-hook; rule still active via prompt + skill)')"
