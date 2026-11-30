# Sourced by the qa-tester path guards.
# canonical_path <path>: resolves ., symlinks and (on macOS) letter case, so equivalent spellings of a
# protected path compare equal. Works for paths that do not exist yet (a Write target) by resolving the
# nearest existing ancestor. BSD realpath has no -m, so no GNU-only flags here.
canonical_path() {
  local p="$1" tail=""
  while [[ ! -e "$p" ]]; do
    tail="/$(basename "$p")$tail"
    p=$(dirname "$p")
  done
  local base
  base=$(realpath "$p") || return 1
  echo "${base%/}$tail"
}
