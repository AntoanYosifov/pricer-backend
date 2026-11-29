#!/usr/bin/env bash
# PreToolUse guard for the `qa-tester` subagent (Bash): run tests, read the issue, list changed files.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail

cmd=$(jq -r '.tool_input.command // ""')

if [[ "$cmd" =~ [\;\&\|\<\>\`] || "$cmd" == *'$('* ]]; then
  echo "qa-tester: one plain command only (no ; & | < > \` or \$( ))." >&2
  exit 2
fi

# An init script would run arbitrary build code; a full git diff would show production bodies.
if [[ "$cmd" == *--init-script* || "$cmd" =~ (^|\ )-I(\ |$) || "$cmd" =~ (^|\ )(-p|--patch|-U[0-9]*)(\ |$) ]]; then
  echo "qa-tester: --init-script, -I and patch output are not allowed." >&2
  exit 2
fi

if [[ "$cmd" =~ ^(\./gradlew\ (test|compileTestJava)|gh\ issue\ view|git\ status|git\ diff\ --(stat|name-only))(\ |$) ]]; then
  exit 0
fi

echo "qa-tester: allowed commands are ./gradlew test|compileTestJava, gh issue view, git status, git diff --stat|--name-only." >&2
exit 2
