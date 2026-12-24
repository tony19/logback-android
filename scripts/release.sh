#!/usr/bin/env bash
#
# Releases logback-android and logback-android-jdk8. Publishing to Maven
# Central happens in CI (.github/workflows/release.yml) when the release tag is
# pushed, so no signing key or Central Portal token is needed on this machine.
#
# Usage:
#   scripts/release.sh prepare [VERSION]
#       Open the release PR: set VERSION in gradle.properties and README.md on
#       a release/v_VERSION branch. VERSION defaults to VERSION_NAME in
#       gradle.properties without its -SNAPSHOT suffix, e.g. 4.0.0.
#
#   scripts/release.sh tag
#       Once the release PR is merged: tag main as v_VERSION and push the tag,
#       which starts the Release workflow (it waits for approval in the
#       `central` environment, then publishes). Then open the PR that sets the
#       next -SNAPSHOT version.
#
# Environment:
#   NEXT_VERSION  For `tag`: the development version to set after the release.
#                 Defaults to the next patch version, e.g. 4.0.1-SNAPSHOT.
#   DRY_RUN=1     Print the commands that commit, push, tag or open a PR
#                 instead of running them. Files are still edited on the new
#                 branch; delete it with `git checkout main && git branch -D <branch>`.
#
# Needs git and the GitHub CLI (gh), logged in with push access.

set -Eeuo pipefail

cd "$(dirname "$0")/.."

TAG_PREFIX=v_
GRADLE_PROPS=gradle.properties
README=README.md

die() { echo "error: $*" >&2; exit 1; }

usage() { sed -n '7,26p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

# Prints the value of key $1 in gradle.properties. The file is parsed, not
# sourced (#433).
prop() {
  sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$GRADLE_PROPS" | tail -n 1
}

# Runs "$@", or prints it when DRY_RUN=1.
run() {
  if [ "${DRY_RUN:-}" = 1 ]; then
    echo "[dry run] $*"
  else
    "$@"
  fi
}

confirm() {
  local reply
  read -r -p "$1 [y/N] " reply
  [[ "$reply" =~ ^[Yy]([Ee][Ss])?$ ]]
}

# In-place sed that works with both GNU and BSD (macOS) sed.
sed_inplace() {
  local file=$1; shift
  sed -E "$@" "$file" > "$file.tmp" && mv "$file.tmp" "$file"
}

set_version() {
  sed_inplace "$GRADLE_PROPS" \
    -e "s/^version=.*/version=$1/" \
    -e "s/^VERSION_NAME=.*/VERSION_NAME=$1/"
}

tag_exists() {
  git rev-parse -q --verify "refs/tags/$1" >/dev/null \
    || [ -n "$(git ls-remote --tags origin "refs/tags/$1")" ]
}

branch_exists() {
  git rev-parse -q --verify "refs/heads/$1" >/dev/null \
    || [ -n "$(git ls-remote --heads origin "$1")" ]
}

# Requires a clean main that matches origin/main.
require_clean_main() {
  command -v gh >/dev/null || die "the GitHub CLI (gh) is not on PATH"
  [ -z "$(git status --porcelain)" ] || die "working tree is not clean"
  [ "$(git rev-parse --abbrev-ref HEAD)" = main ] || die "run this on main"
  git fetch --quiet origin main
  git fetch --quiet --tags origin
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] \
    || die "main is not level with origin/main; run git pull first"
}

# Commits the changed files on a new branch $1 with message $2, pushes it, and
# opens a PR titled $2 with body $3. Leaves main checked out.
open_pr() {
  local branch=$1 title=$2 body=$3
  run git add "$GRADLE_PROPS" "$README"
  run git commit -m "$title"
  run git push -u origin "$branch"
  run gh pr create --base main --head "$branch" --title "$title" --body "$body"
  if [ "${DRY_RUN:-}" != 1 ]; then
    git checkout --quiet main
  fi
}

prepare() {
  require_clean_main

  local current slf4j_version version tag branch last_tag
  current=$(prop VERSION_NAME)
  slf4j_version=$(prop slf4jVersion)
  [ -n "$current" ] || die "no VERSION_NAME in $GRADLE_PROPS"
  [ -n "$slf4j_version" ] || die "no slf4jVersion in $GRADLE_PROPS"
  [[ "$current" == *-SNAPSHOT ]] \
    || die "VERSION_NAME is $current; a release PR starts from a -SNAPSHOT version"

  version=${1:-${current%-SNAPSHOT}}
  [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] \
    || die "invalid release version: $version (expected MAJOR.MINOR.PATCH)"
  tag=$TAG_PREFIX$version
  branch=release/$tag
  tag_exists "$tag" && die "tag $tag already exists"
  branch_exists "$branch" && die "branch $branch already exists"

  last_tag=$(git describe --tags --abbrev=0 --match "${TAG_PREFIX}*" 2>/dev/null || true)
  if [ -n "$last_tag" ]; then
    echo "Commits since $last_tag:"
    git --no-pager log --oneline --no-merges "$last_tag..HEAD"
    echo
  fi
  echo "Release PR:  $tag (from $current), branch $branch"
  [ "${DRY_RUN:-}" = 1 ] && echo "Dry run:     commit, push and PR are only printed"
  echo
  confirm "Open the release PR for $tag?" || die "aborted"

  git checkout --quiet -b "$branch"
  set_version "$version"
  # The release snippets in the README point at the new version; the snapshot
  # snippet keeps its -SNAPSHOT version until `tag` bumps it.
  sed_inplace "$README" \
    -e "s/(logback-android(-jdk8)?:)[0-9]+\.[0-9]+\.[0-9]+([^-0-9]|$)/\1$version\3/g" \
    -e "s/logback-android-[0-9]+\.[0-9]+\.[0-9]+(-debug\.aar)/logback-android-$version\1/g" \
    -e "s#(com/github/tony19/logback-android/)[0-9]+\.[0-9]+\.[0-9]+/#\1$version/#g" \
    -e "s/(slf4j-api:)[0-9]+\.[0-9]+\.[0-9]+/\1$slf4j_version/g"

  open_pr "$branch" "chore: release $tag" \
"Sets the release version to \`$version\` in \`gradle.properties\` and the README.

Once this is merged, run \`scripts/release.sh tag\` on \`main\`. It pushes the \`$tag\` tag, which starts the Release workflow."

  cat <<EOF

Next: when the release PR is merged, run on main:
  git pull && scripts/release.sh tag
EOF
}

tag() {
  require_clean_main

  local version tag next_version branch
  version=$(prop VERSION_NAME)
  [[ "$version" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] \
    || die "VERSION_NAME is $version; merge the release PR first (scripts/release.sh prepare)"
  tag=$TAG_PREFIX$version
  tag_exists "$tag" && die "tag $tag already exists"

  next_version=${NEXT_VERSION:-${BASH_REMATCH[1]}.${BASH_REMATCH[2]}.$((BASH_REMATCH[3] + 1))-SNAPSHOT}
  [[ "$next_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT$ ]] \
    || die "invalid next version: $next_version (expected MAJOR.MINOR.PATCH-SNAPSHOT)"
  branch=release/$tag-next
  branch_exists "$branch" && die "branch $branch already exists"

  echo "Tag:           $tag at $(git rev-parse --short HEAD) ($(git log -1 --format=%s))"
  echo "Next version:  $next_version, branch $branch"
  [ "${DRY_RUN:-}" = 1 ] && echo "Dry run:       tag, push and PR are only printed"
  echo
  confirm "Push $tag? This starts the Release workflow." || die "aborted"

  run git tag -a "$tag" -m "logback-android-$version"
  run git push origin "refs/tags/$tag"

  git checkout --quiet -b "$branch"
  set_version "$next_version"
  sed_inplace "$README" \
    -e "s/(logback-android(-jdk8)?:)[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT/\1$next_version/g"

  open_pr "$branch" "chore: update SNAPSHOT version to $next_version" \
"Starts development of \`$next_version\` after \`$tag\`."

  cat <<EOF

Pushed $tag. Remaining steps:
  1. Approve the Release workflow's deployment to the central environment:
     https://github.com/tony19/logback-android/actions/workflows/release.yml
  2. When it finishes, add the release notes to the draft release and publish it:
     https://github.com/tony19/logback-android/releases
  3. Check https://repo1.maven.org/maven2/com/github/tony19/logback-android/$version/
     (it can take up to an hour to appear).
  4. Merge the $next_version PR.
  5. Deploy the docs: scripts/deploydocs.sh $version
EOF
}

case "${1:-}" in
  prepare) shift; prepare "$@" ;;
  tag) shift; [ $# -eq 0 ] || usage 1; tag ;;
  -h|--help|help) usage ;;
  *) usage 1 ;;
esac
