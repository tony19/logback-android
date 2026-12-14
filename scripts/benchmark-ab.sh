#!/usr/bin/env bash
#
# Measures a change against the revision it started from: builds the library
# at BASE and at the working tree, runs the JMH benchmarks against each on
# this machine, and compares them.
#
#   ./scripts/benchmark-ab.sh [BASE] [FLAVOR]
#
#   BASE    a commit, branch or tag (default: the merge-base with origin/main)
#   FLAVOR  jdk11 (default) or jdk8
#
# Environment:
#   ROUNDS    how many times to run each side (default 3). The sides
#             alternate, one JMH fork per round, so that a machine that
#             speeds up or slows down during the run affects both alike.
#   JMH_ARGS  extra JMH arguments, e.g. a benchmark name to run just that one
#   OUT       where the results go (default benchmarks/build/ab)
#
# Exits 1 if allocations per call grew (see scripts/benchmark-compare.py).
# Time differences are printed, and are for a person to judge.

set -euo pipefail

cd "$(dirname "$0")/.."

base=${1:-$(git merge-base HEAD origin/main)}
flavor=${2:-jdk11}
rounds=${ROUNDS:-3}
out=${OUT:-benchmarks/build/ab}/$flavor
out=$(mkdir -p "$out" && cd "$out" && pwd)
rm -f "$out"/*.json

base_sha=$(git rev-parse --verify "$base^{commit}")
worktree=$(mktemp -d)
trap 'git worktree remove --force "$worktree" >/dev/null 2>&1 || true' EXIT
git worktree add --detach "$worktree" "$base_sha" >/dev/null

assemble=":logback-android:assemble$(tr '[:lower:]' '[:upper:]' <<<"${flavor:0:1}")${flavor:1}Release"
echo "Building the base library ($base_sha)..." >&2
(cd "$worktree" && ./gradlew -q "$assemble") >&2
base_aar="$worktree/logback-android/build/outputs/aar/logback-android-$flavor-release.aar"

run() { # side, round, extra Gradle arguments...
  local side=$1 round=$2
  shift 2
  echo "Round $round of $rounds: $side..." >&2
  ./gradlew -q :benchmarks:jmh -Pflavor="$flavor" "$@" \
    -PjmhResult="$out/$side-$round.json" -PjmhArgs="-f 1 ${JMH_ARGS:-}" >"$out/$side-$round.log" 2>&1 || {
    tail -n 60 "$out/$side-$round.log" >&2
    exit 1
  }
}

for round in $(seq "$rounds"); do
  run base "$round" -PlogbackAar="$base_aar"
  run head "$round"
done

python3 scripts/benchmark-compare.py compare --base "$out"/base-*.json --head "$out"/head-*.json
