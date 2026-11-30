#!/usr/bin/env bash
# PreToolUse guard for the `qa-tester` subagent (Bash): run tests, read the issue, list changed files.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "qa-tester: guard error, blocking." >&2; exit 2' ERR

cmd=$(jq -r '.tool_input.command // ""')

if [[ "$cmd" =~ [\;\&\|\<\>\`] || "$cmd" == *'$('* ]]; then
  echo "qa-tester: one plain command only (no ; & | < > \` or \$( ))." >&2
  exit 2
fi

# Whole-command allowlist: a denylist of flags loses to aliases (git --patch-with-stat, status -v)
# and to extra Gradle tasks (./gradlew test wrapper, --scan, --init-script).
pattern="'[^']+'|[A-Za-z0-9_.*#]+"
ref='[A-Za-z0-9_][A-Za-z0-9_./~^-]*'
allowed=(
  "^\./gradlew (test|compileTestJava)( --tests ($pattern))*$"
  "^gh issue view [0-9]+( --comments)?$"
  "^git status( (-s|--short))?$"
  "^git diff (--stat|--name-only)( $ref(\.\.\.?$ref)?)?$"
)

for re in "${allowed[@]}"; do
  if [[ "$cmd" =~ $re ]]; then
    exit 0
  fi
done

echo "qa-tester: allowed commands are ./gradlew test|compileTestJava [--tests '<pattern>' ...], gh issue view <n> [--comments], git status [-s], git diff --stat|--name-only [<range>]." >&2
exit 2
