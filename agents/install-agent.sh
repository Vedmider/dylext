#!/bin/bash
# Installs the Dylext agents into ~/.kiro/agents with this repo's absolute path and validates them.
#   1) dylext-sestacon-tester  - QA / gap-finding / self-diagnostic agent
#   2) dylext-sestacon-pro      - AI-agnostic production agent that works via the app APIs (token-cheap)
#   --strict  the app-first hook BLOCKS grep/find/cat until the command says `# app-checked: <reason>`
#             (default: it only reminds). Also installs the skill and Claude Code files (see agents/claude/).
set -eu
#   --claude <repo>  also install for Claude Code into <repo>/.claude (agents, skill, hook) + CLAUDE.md pointer
MODE=warn
CLAUDE_TARGET=""
while [ $# -gt 0 ]; do
  case "$1" in
    --strict) MODE=strict ;;
    --claude) CLAUDE_TARGET="$2"; shift ;;
  esac
  shift
done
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
  echo "installed $DEST"
  kiro-cli agent validate --path "$DEST"
done
echo "app-first mode: $MODE"
if [ -n "$CLAUDE_TARGET" ]; then
  C="$CLAUDE_TARGET/.claude"
  mkdir -p "$C/agents" "$C/skills/dylext-app-first" "$C/hooks"
  cp "$HERE"/claude/agents/*.md "$C/agents/"
  cp "$HERE/skills/dylext-app-first/SKILL.md" "$C/skills/dylext-app-first/"
  cp "$HERE/hooks/app-first-guard.py" "$C/hooks/"
  [ -d "$CLAUDE_TARGET/agents/tester" ] || { mkdir -p "$CLAUDE_TARGET/agents/tester"; cp "$HERE/tester/dx" "$CLAUDE_TARGET/agents/tester/dx"; }
  if [ -f "$C/settings.json" ]; then
    echo "kept existing $C/settings.json; merge the PreToolUse hook from $HERE/claude/settings.json"
  else
    sed "s#__APP_FIRST_MODE__#$MODE#g" "$HERE/claude/settings.json" > "$C/settings.json"
  fi
  grep -q "dylext-app-first" "$CLAUDE_TARGET/CLAUDE.md" 2>/dev/null || cat "$HERE/claude/CLAUDE.md" >> "$CLAUDE_TARGET/CLAUDE.md"
  echo "claude code: installed into $C (mode $MODE)"
fi
