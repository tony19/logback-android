#!/usr/bin/env bash
#
# Measures what this checkout's library adds to an R8-minified app, against
# the library at a reference revision, and fails if it grew by more than
# approvedGrowthPct (see size-check/README.md).
#
#   ./scripts/size-check.sh [--reference REV]
#
#   --reference REV  measure against REV instead of the revision pinned in
#                    size-check/reference.properties (a commit, branch or tag)
#
# Builds, in this order: the reference revision's release AARs in a temporary
# worktree, this checkout's release AARs, the six APKs, then calls
# scripts/size-check.py. Exits 1 if the growth gate or a self-check fails.

set -euo pipefail

cd "$(dirname "$0")/.."

reference=
while [ $# -gt 0 ]; do
  case $1 in
    --reference)
      [ $# -ge 2 ] || { echo "--reference needs a revision" >&2; exit 2; }
      reference=$2
      shift 2
      ;;
    *)
      echo "usage: $0 [--reference REV]" >&2
      exit 2
      ;;
  esac
done
if [ -z "$reference" ]; then
  reference=$(sed -n 's/^reference=//p' size-check/reference.properties)
  [ -n "$reference" ] || { echo "no reference= in size-check/reference.properties" >&2; exit 2; }
fi

ref_sha=$(git rev-parse --verify "$reference^{commit}") || {
  echo "Cannot find revision '$reference'. In a shallow clone, fetch the full history first." >&2
  exit 2
}

aars=$PWD/size-check/build/aars
rm -rf "$aars"
mkdir -p "$aars/reference" "$aars/current"

# The trap comes first, so that nothing created below can be left behind: the
# directory goes whether or not it was registered as a worktree, and prune
# drops the registration of one that a failed add left half made.
worktree=
cleanup() {
  if [ -n "$worktree" ]; then
    git worktree remove --force "$worktree" >/dev/null 2>&1 || true
    rm -rf "$worktree"
  fi
  git worktree prune >/dev/null 2>&1 || true
}
trap cleanup EXIT
worktree=$(mktemp -d)
git worktree add --detach "$worktree" "$ref_sha" >/dev/null

tasks=(:logback-android:assembleJdk11Release :logback-android:assembleJdk8Release)

echo "Building the reference library ($ref_sha)..." >&2
(cd "$worktree" && ./gradlew -q "${tasks[@]}") >&2
for jdk in jdk11 jdk8; do
  cp "$worktree/logback-android/build/outputs/aar/logback-android-$jdk-release.aar" "$aars/reference/$jdk.aar"
done

echo "Building the library from this checkout..." >&2
./gradlew -q "${tasks[@]}" >&2
for jdk in jdk11 jdk8; do
  cp "logback-android/build/outputs/aar/logback-android-$jdk-release.aar" "$aars/current/$jdk.aar"
done

echo "Building the six release APKs..." >&2
rm -rf size-check/build/outputs
./gradlew -q -PsizeCheck \
  -PcurrentAarJdk11="$aars/current/jdk11.aar" -PcurrentAarJdk8="$aars/current/jdk8.aar" \
  -PreferenceAarJdk11="$aars/reference/jdk11.aar" -PreferenceAarJdk8="$aars/reference/jdk8.aar" \
  :size-check:assembleRelease >&2

python3 scripts/size-check.py --reference-sha "$ref_sha" \
  --approved "$(sed -n 's/^approvedGrowthPct=//p' size-check/reference.properties)"
