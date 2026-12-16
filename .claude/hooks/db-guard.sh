#!/usr/bin/env bash
# PreToolUse guard for the main session (Bash): the price history can't be backfilled, so no command
# may write to the DB or destroy its container or volume. The one way in is .claude/scripts/db-read.sh,
# which connects as the SELECT-only role pricer_readonly.
# Blocked: any docker/compose exec, run, cp, rm, kill, prune, debug, attach, `down -v`, and direct
# psql/pg_restore/dropdb (inside the container the superuser logs in without a password).
# Allowed: ps, logs, inspect, up, stop, plain down. A command that only mentions a blocked form
# (a grep, a commit message) is blocked too: a false block is loud, a lost volume is not.
# Exit 0 = allow, exit 2 = block (stderr is shown to Claude).
set -euo pipefail
trap 'echo "db-guard: guard error, blocking." >&2; exit 2' ERR

cmd=$(jq -r '.tool_input.command // ""')
cmd=${cmd//[\'\"\\]/}
cmd=$(printf '%s' "$cmd" | tr '[:upper:]' '[:lower:]')

block() {
  echo "db-guard: $1 is not allowed. Read the DB with .claude/scripts/db-read.sh '<sql>' (read-only role); anything else is the user's to run." >&2
  exit 2
}

# Regexes live in variables: bash 3.2 (macOS /bin/bash) cannot parse them inline.
s='(^|[[:space:];&|(`/])'
e='([[:space:];&|)]|$)'
pg_re="${s}(psql|pg_restore|dropdb|createdb|dropuser|pg_ctl)${e}"
docker_re="${s}(docker|docker-compose|podman|nerdctl|orb)${e}"
bad_re="[[:space:]](exec|run|cp|rm|kill|prune|debug|attach)${e}"
down_re="[[:space:]]down${e}"
volumes_re="[[:space:]](--volumes|-[a-z]*v[a-z]*)(=|${e})"

if [[ "$cmd" =~ $pg_re ]]; then block "direct ${BASH_REMATCH[2]}"; fi
if [[ "$cmd" =~ $docker_re ]]; then
  if [[ "$cmd" =~ $bad_re ]]; then block "docker ${BASH_REMATCH[1]}"; fi
  if [[ "$cmd" =~ $down_re && "$cmd" =~ $volumes_re ]]; then block "docker compose down with volumes"; fi
fi

exit 0
