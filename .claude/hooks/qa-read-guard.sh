#!/usr/bin/env bash
# PreToolUse guard for the `qa-tester` subagent (Read|Grep): reads only the contract.
# An allowlist, not a blocklist: a new home for production code is blocked loudly instead of leaking silently.
# The tester gets signatures through the LSP tool instead.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "qa-tester: guard error, blocking." >&2; exit 2' ERR

source "$(dirname "$0")/lib-canonical-path.sh"
root=$(canonical_path "${CLAUDE_PROJECT_DIR:?}")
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

allowed_dirs=(src/test src/main/resources docs)
allowed_files=(CLAUDE.md build.gradle)

for d in "${allowed_dirs[@]}"; do
  a=$(canonical_path "$root/$d")
  if [[ "$p" == "$a" || "$p" == "$a/"* ]]; then
    exit 0
  fi
done
for f in "${allowed_files[@]}"; do
  if [[ "$p" == "$(canonical_path "$root/$f")" ]]; then
    exit 0
  fi
done

echo "qa-tester: reads are limited to src/test/, src/main/resources/, docs/, CLAUDE.md, build.gradle (contract-only). Use LSP documentSymbol/hover for signatures; give Grep one of those paths." >&2
exit 2
