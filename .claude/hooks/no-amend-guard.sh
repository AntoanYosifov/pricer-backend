#!/usr/bin/env bash
# PreToolUse guard for the main session (Bash): no `git … --amend`.
# The glob deny rules in settings.json miss quoted or abbreviated forms ('--amend', --am\end, --ame).
# Git accepts any unambiguous prefix of a long option, so --am, --ame and --amen amend too.
# Matching any git command, not just `commit`, also covers aliases like `git ci --amend`.
# A command that only mentions the flag (an echo) is blocked as well: a false block is loud, a missed amend is not.
# Exit 0 = allow, exit 2 = block (stderr is shown to Claude).
set -euo pipefail
# A hook that errors with any code but 2 lets the tool call through, so fail closed.
trap 'echo "no-amend-guard: guard error, blocking." >&2; exit 2' ERR

cmd=$(jq -r '.tool_input.command // ""')
cmd=${cmd//[\'\"\\]/}

# Regexes live in variables: bash 3.2 (macOS /bin/bash) cannot parse them inline.
git_re='(^|[[:space:];&|(])git([[:space:]]|$)'
amend_re='(^|[[:space:];&|(])--am(e|en|end)?(=|[[:space:];&|)]|$)'
if [[ "$cmd" =~ $git_re && "$cmd" =~ $amend_re ]]; then
  echo "no-amend-guard: git --amend is not allowed (CLAUDE.md: never amend). Make a new commit instead." >&2
  exit 2
fi

exit 0
