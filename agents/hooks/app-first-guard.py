#!/usr/bin/env python3
"""Optional preToolUse hook (install-agent.sh --strict): make the agent justify grep/find/cat before running it.

stdin: the hook event JSON (tool_name, tool_input). Mode from argv[1] or DYLEXT_APP_FIRST: warn | strict | off.
warn   -> exit 0, prints a one-line reminder (shown to the agent).
strict -> exit 2 (blocks) unless the command carries `# app-checked: <reason>` or targets a non-repo path.
"""
import json
import re
import sys
import os

SEARCH = re.compile(r"(^|[;&|(]\s*|\bxargs\s+)(grep|egrep|fgrep|rg|ag|ack|find|locate|cat|head|tail|less|more|"
                    r"sed\s+-n|awk)\b")
# Kiro: grep/glob/grep_search/file_search; Claude Code: Grep/Glob. Read stays allowed (needed to edit).
SEARCH_TOOLS = {"grep", "glob", "grep_search", "file_search", "Grep", "Glob"}
OUTSIDE = re.compile(r"(^|\s)(/tmp/|/var/log|/proc/|/etc/|~/.kiro|\$HOME/.kiro|/home/[^/\s]+/.kiro)")
HINT = ("APP FIRST? Simple literal lookup in a known place = grep is fine. Needs structure, callers, tests, "
        "history or docs = app: search_symbols / outline / get_digest+expand, analyze_impact / explain_symbol / "
        "prepare_implementation_context, find_files / search_text / read_file, working_changes / review_change, "
        "search_knowledge / resolve_context.")


def main():
    mode = (sys.argv[1] if len(sys.argv) > 1 else os.environ.get("DYLEXT_APP_FIRST", "warn")).lower()
    if mode == "off":
        return 0
    try:
        event = json.load(sys.stdin)
    except ValueError:
        return 0
    tool = str(event.get("tool_name") or event.get("toolName") or "")
    args = event.get("tool_input") or event.get("toolInput") or {}
    command = str(args.get("command") or "") if isinstance(args, dict) else ""
    if tool in SEARCH_TOOLS:
        target = json.dumps(args)
    elif command and SEARCH.search(command):
        target = command
    else:
        return 0
    if "app-checked:" in target or OUTSIDE.search(target):
        return 0
    if mode == "strict":
        sys.stderr.write("BLOCKED (strict app-first): " + HINT + " If the app tool was tried and failed, or the "
                         "target is not in an indexed repo, re-run with `# app-checked: <reason>` appended.\n")
        return 2
    if event.get("hook_event_name") == "PreToolUse":   # Claude Code: feed the reminder to the model, allow
        print(json.dumps({"hookSpecificOutput": {"hookEventName": "PreToolUse", "permissionDecision": "allow",
                                                 "additionalContext": HINT}}))
    else:
        print(HINT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
