#!/usr/bin/env bash
# PreToolUse guard for the main session (Bash): Claude may push a feature branch and delete a merged one,
# but never run a git command that can lose commits. .githooks/pre-push is the second layer, inside git.
# Push is an allowlist, everything else a blocklist. Text that only mentions a blocked command is blocked
# as well: a false block is loud, lost work is not.
# Exit 0 = allow, exit 2 = block (stderr is shown to Claude).
set -euo pipefail
trap 'echo "git-guard: guard error, blocking." >&2; exit 2' ERR

block() { echo "git-guard: $1" >&2; exit 2; }

cmd=$(jq -r '.tool_input.command // ""')
cmd=${cmd//[\'\"\\]/}

# Regexes live in variables: bash 3.2 (macOS /bin/bash) cannot parse them inline.
git_re='(^|[[:space:]/])git([[:space:]]+-[^[:space:]]+([[:space:]]+[^-[:space:]][^[:space:]]*)?)*[[:space:]]+'
push_ok_re='^[[:space:]]*git[[:space:]]+push([[:space:]]+(-u|--set-upstream))?[[:space:]]+origin[[:space:]]+[a-z]+/[A-Za-z0-9._-]+([[:space:]]+[0-9]?>.*)?[[:space:]]*$'
branch_force_re='[[:space:]](-[a-zA-Z]*[DMCf][a-zA-Z]*|--force)([[:space:]]|$)'
end='([[:space:]]|$)'

while IFS= read -r part; do
  if [[ "$part" =~ ${git_re}push$end ]] && ! [[ "$part" =~ $push_ok_re ]]; then
    block "only 'git push [-u] origin <type>/<name>' is allowed: no force, no delete, no main, no --no-verify."
  fi
  if [[ "$part" =~ ${git_re}branch$end && "$part" =~ $branch_force_re ]]; then
    block "only 'git branch -d' is allowed: git then refuses to delete unmerged work. If it refuses, ask the user."
  fi
  if [[ "$part" =~ ${git_re}(rebase|clean|filter-branch|update-ref|reflog[[:space:]]+(expire|delete)|stash[[:space:]]+(drop|clear)|gc[[:space:]].*--prune(=[^[:space:]]*)?|reset[[:space:]].*--hard)$end ]]; then
    block "this command can lose work for good. Make a new commit, or ask the user."
  fi
  if [[ "$part" =~ ${git_re}commit([[:space:]].*)?[[:space:]](--no-verify|-[a-zA-Z]*n[a-zA-Z]*)$end ]]; then
    block "hooks are never skipped."
  fi
  if [[ "$part" =~ (^|[[:space:]])gh[[:space:]]+pr[[:space:]]+merge$end ]]; then
    block "merging stays with the user."
  fi
done < <(printf '%s\n' "$cmd" | tr ';&|()`{}' '\n')

exit 0
