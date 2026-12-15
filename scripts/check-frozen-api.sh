#!/usr/bin/env bash
#
# Fails if the working tree changes or deletes the frozen reference of the
# public API (logback-android/api/README.md), compared with a base revision.
# A file the base does not have yet is being added, which is allowed: that is
# the pull request that takes the reference.
#
#   scripts/check-frozen-api.sh <base revision>
#
# CI runs it on every pull request, against the tip of the base branch.

set -euo pipefail

base="${1:?usage: $0 <base revision>}"
cd "$(dirname "$0")/.."

status=0
for f in logback-android/api/pre-migration.api logback-android/api/pre-migration.signatures; do
  if ! git cat-file -e "$base:$f" 2>/dev/null; then
    echo "$f: not in the base, nothing to hold it to."
  elif git diff --quiet "$base" -- "$f"; then
    echo "$f: unchanged."
  else
    echo "::error file=$f::$f is frozen and differs from the base. The public API is held to it for the whole Kotlin migration; record an accepted difference in logback-android/api/approved-changes.txt instead."
    status=1
  fi
done
exit $status
