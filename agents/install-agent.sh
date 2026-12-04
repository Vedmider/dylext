#!/bin/bash
# Installs the Dylext agents into ~/.kiro/agents with this repo's absolute path and validates them.
#   1) dylext-sestacon-tester  - QA / gap-finding / self-diagnostic agent
#   2) dylext-sestacon-pro      - AI-agnostic production agent that works via the app APIs (token-cheap)
#   default   no hook: the agents follow the app-first rule from their prompt + skill
#   --strict  opt-in pre-tool hook that BLOCKS grep/find/cat until the command says `# app-checked: <reason>`
set -eu
MODE=off
[ "${1:-}" = "--strict" ] && MODE=strict
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
DEST_DIR="${KIRO_AGENTS_DIR:-$HOME/.kiro/agents}"
mkdir -p "$DEST_DIR"
chmod +x "$HERE"/tester/*.sh "$HERE"/tester/dx "$HERE"/hooks/*.py
mkdir -p "$HOME/.kiro/skills/dylext-app-first"
cp "$HERE/skills/dylext-app-first/SKILL.md" "$HOME/.kiro/skills/dylext-app-first/SKILL.md"

for agent in dylext-sestacon-tester dylext-sestacon-pro; do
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
echo "app-first hook: $([ "$MODE" = strict ] && echo 'on (strict)' || echo 'off (rule via prompt + skill; --strict to enforce)')"
