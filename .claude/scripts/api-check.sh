#!/usr/bin/env bash
# Does the API work in the real, running app? Starts this checkout with invented prices, calls every endpoint, stops it.
# Usage: api-check.sh [--keep]. --keep leaves the app running for calls by hand and prints how to stop it.
# Needs Docker and no credentials: the database exists only for this run (ThrowawayDevApplication in src/test).
# Exit 0: all checks passed. 1: a check failed. 2: nothing was checked. 64: usage.
set -euo pipefail

keep=false
[[ $# -le 1 ]] || { echo "usage: api-check.sh [--keep]" >&2; exit 64; }
case "${1-}" in
  "") ;;
  --keep) keep=true ;;
  *) echo "usage: api-check.sh [--keep]" >&2; exit 64 ;;
esac

command -v python3 >/dev/null || { echo "api-check.sh: python3 is missing, so nothing was checked" >&2; exit 2; }

scripts=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$scripts/../.."
log=$(mktemp "${TMPDIR:-/tmp}/api-check.XXXXXX")
app_pid=""

stop() {
  # Without an app to stop, ending Gradle cancels the start.
  kill "${app_pid:-$gradle_pid}" 2>/dev/null || true
  for _ in $(seq 30); do
    kill -0 "$gradle_pid" 2>/dev/null || return 0
    sleep 1
  done
  kill "$gradle_pid" 2>/dev/null || true
}

# Port 0 lets the system pick a free port. A fixed one could answer from another checkout's app.
SERVER_PORT=0 ./gradlew bootTestRun >"$log" 2>&1 &
gradle_pid=$!
trap stop EXIT

port=""
for _ in $(seq 120); do
  app_pid=$(sed -nE 's/.* INFO ([0-9]+) --- .*Starting PricerBackendApplication.*/\1/p' "$log" | head -1)
  port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$log" | head -1)
  # The invented data is written after the port opens, the trend last.
  if [[ -n $port ]] && grep -q 'Dev trend:' "$log"; then break; fi
  kill -0 "$gradle_pid" 2>/dev/null || break
  port=""
  sleep 1
done
if [[ -z $port ]]; then
  echo "api-check.sh: the app didn't start. Full output: $log" >&2
  # The cause sits above Gradle's own closing lines.
  grep -E 'Caused by:|error:|ERROR|Description:|Reason:|Could not find a valid Docker' "$log" | tail -8 | cut -c1-300 >&2 || tail -20 "$log" >&2
  exit 2
fi

base="http://localhost:$port"
echo "App with invented prices: $base"
status=0
python3 "$scripts/api_check.py" "$base" || status=1

if $keep; then
  trap - EXIT
  echo "Still running. Stop it with: kill $app_pid"
elif [[ $status -eq 0 ]]; then
  rm "$log"
fi
exit $status
