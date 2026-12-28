#!/usr/bin/env bash
# PreToolUse guard for the `critic` and `correctness-reviewer` subagents: Bash may only run read-only git/gh commands.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "critic: guard error, blocking." >&2; exit 2' ERR

cmd=$(jq -r '.tool_input.command // ""')

# No chaining, piping, redirection or substitution: one plain command only. A newline chains as well.
if [[ "$cmd" =~ [\;\&\|\<\>\`] || "$cmd" == *$'\n'* || "$cmd" == *'$('* ]]; then
  echo "critic: one plain read-only command only (no newline ; & | < > \` or \$( ))." >&2
  exit 2
fi

# git diff/log/show can still write files or run programs through these flags.
if [[ "$cmd" == *--output* || "$cmd" == *--ext-diff* ]]; then
  echo "critic: --output and --ext-diff are not allowed." >&2
  exit 2
fi

if [[ "$cmd" =~ ^(git\ (diff|log|show|status|merge-base)|gh\ (issue|pr)\ view|gh\ pr\ diff)(\ |$) ]]; then
  exit 0
fi

echo "critic: allowed commands are git diff|log|show|status|merge-base, gh issue view, gh pr view, gh pr diff." >&2
exit 2
