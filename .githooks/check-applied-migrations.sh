#!/bin/sh
# Refuse changes to a migration that main already has: the real database has run it, and Flyway compares checksums.
# Tests start from an empty database, so they can't notice. Arguments: what to compare, as for git diff.

set -eu

changed=$(git diff --no-renames --diff-filter=a --name-only "$@" -- ':/src/main/resources/db/migration')

if [ -n "$changed" ]; then
  echo "Applied migrations must not be edited, renamed or deleted:" >&2
  echo "$changed" >&2
  echo "Fix: restore the file and put the change in a new V<next number>__<name>.sql." >&2
  exit 1
fi
