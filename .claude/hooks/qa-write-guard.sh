#!/usr/bin/env bash
# PreToolUse guard for the `qa-tester` subagent (Write|Edit): it may only write under src/test/.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "qa-tester: guard error, blocking." >&2; exit 2' ERR

source "$(dirname "$0")/lib-canonical-path.sh"
root=$(canonical_path "${CLAUDE_PROJECT_DIR:?}")
p=$(jq -r '.tool_input.file_path // ""')
[[ "$p" == /* ]] || p="$root/$p"

if [[ "$p" == *"/../"* || "$p" == *"/.." ]]; then
  echo "qa-tester: no '..' in paths." >&2
  exit 2
fi

p=$(canonical_path "$p")
shopt -s nocasematch
if [[ "$p" == "$root/src/test/"* ]]; then
  exit 0
fi

echo "qa-tester: you may only write under src/test/. Production code, migrations and config are off-limits - report what needs changing instead." >&2
exit 2
