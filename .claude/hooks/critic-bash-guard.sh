#!/usr/bin/env bash
# PreToolUse guard for the `critic` subagent: Bash may only run read-only git/gh commands.
# Exit 0 = allow, exit 2 = block (stderr is shown to the agent).
set -euo pipefail

cmd=$(jq -r '.tool_input.command // ""')

# No chaining, piping, redirection or substitution: one plain command only.
if [[ "$cmd" =~ [\;\&\|\<\>\`] || "$cmd" == *'$('* ]]; then
  echo "critic: one plain read-only command only (no ; & | < > \` or \$( ))." >&2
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
