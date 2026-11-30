#!/usr/bin/env bash
# PreToolUse guard for the `qa-tester` subagent (Read|Grep): no access to production Java bodies.
# The tester works from the spec; it gets signatures through the LSP tool instead.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "qa-tester: guard error, blocking." >&2; exit 2' ERR

source "$(dirname "$0")/lib-canonical-path.sh"
root=$(canonical_path "${CLAUDE_PROJECT_DIR:?}")
main=$(canonical_path "$root/src/main/java")
input=$(cat)
tool=$(jq -r '.tool_name // ""' <<<"$input")

if [[ "$tool" == "Grep" ]]; then
  p=$(jq -r '.tool_input.path // ""' <<<"$input")
  [[ -n "$p" ]] || p="$root"
else
  p=$(jq -r '.tool_input.file_path // ""' <<<"$input")
fi
[[ "$p" == /* ]] || p="$root/$p"

if [[ "$p" == *"/../"* || "$p" == *"/.." ]]; then
  echo "qa-tester: no '..' in paths." >&2
  exit 2
fi

p=$(canonical_path "$p")
shopt -s nocasematch

# Inside src/main/java, or (for Grep) a folder that contains it.
if [[ "$p" == "$main" || "$p" == "$main/"* ]] || [[ "$tool" == "Grep" && "$main" == "${p%/}/"* ]]; then
  echo "qa-tester: src/main/java is off-limits (contract-only). Use LSP documentSymbol/hover for signatures; give Grep a narrower path (src/test, src/main/resources, docs)." >&2
  exit 2
fi

exit 0
