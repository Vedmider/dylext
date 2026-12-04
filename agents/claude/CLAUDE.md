# Working in a repo indexed by Dylext

Use the skill `dylext-app-first` (`.claude/skills/dylext-app-first/SKILL.md`): code, impact, tests, pre-edit
context, review and project docs go to the gateway tools via `agents/tester/dx <tool> '<json>'` (or the
gateway MCP server `http://localhost:18070/mcp`). Plain grep only for a known literal in a known place, files
outside indexed repos, or checking an app answer. Subagents: `dylext-sestacon-pro` (daily work),
`dylext-sestacon-tester` (QA). Never push; commit only when asked.
