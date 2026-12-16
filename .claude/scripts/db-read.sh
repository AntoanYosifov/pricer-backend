#!/usr/bin/env bash
# Claude's only way into the local DB (db-guard.sh blocks docker exec and psql otherwise).
# Connects as pricer_readonly, a SELECT-only role (db-readonly-role.sql).
set -euo pipefail
[[ $# -eq 1 ]] || { echo "usage: db-read.sh '<sql>'" >&2; exit 64; }
# psql -c runs a leading backslash as a client meta-command (\! is a shell, \copy writes files),
# which the read-only role cannot stop.
[[ $1 != \\* ]] || { echo "db-read.sh: psql backslash commands are not allowed" >&2; exit 64; }
# No shell runs inside the container: the SQL reaches psql as one argument.
exec docker -H "${PRICER_DOCKER_HOST:-unix:///var/run/docker.sock}" exec \
  -e PGOPTIONS='-c default_transaction_read_only=on' pricer_postgres \
  psql -X -v ON_ERROR_STOP=1 -U pricer_readonly -d pricer -c "$1"
