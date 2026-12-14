#!/usr/bin/env bash
#
# Releases logback-android and logback-android-jdk8 to Maven Central.
#
# Usage:
#   scripts/release.sh [VERSION]
#
#   VERSION   The version to release, e.g. 4.0.0. Defaults to VERSION_NAME in
#             gradle.properties without its -SNAPSHOT suffix.
#
# Environment:
#   NEXT_VERSION  The development version to set after the release.
#                 Defaults to the next patch version, e.g. 4.0.1-SNAPSHOT.
#   DRY_RUN=1     Print the commands that publish, commit, tag or push
#                 instead of running them. Files are still edited; restore
#                 them with `git checkout -- gradle.properties README.md`.
#
# Steps:
#   1. Check the working tree is clean, on main, and level with origin/main.
#   2. Check the signing and Sonatype credentials are configured.
#   3. Set VERSION in gradle.properties and README.md.
#   4. Build, sign and publish to Maven Central through the Central Portal.
#   5. Commit "chore: release v_VERSION" and tag it v_VERSION.
#   6. Set NEXT_VERSION and commit "chore: update SNAPSHOT version".
#   7. Ask whether to push the commits and the tag.
#
# Credentials are read from local.properties or, when that file does not
# exist, from environment variables (see gradle/publish-root.gradle):
#
#   local.properties            environment variable
#   signing.keyId               SIGNING_KEY_ID
#   signing.password            SIGNING_PASSWORD (may be empty)
#   signing.key                 SIGNING_KEY
#   ossrhUsername               OSSRH_USERNAME   (Central Portal token username)
#   ossrhPassword               OSSRH_PASSWORD   (Central Portal token password)
#   sonatypeStagingProfileId    SONATYPE_STAGING_PROFILE_ID

set -Eeuo pipefail

cd "$(dirname "$0")/.."

TAG_PREFIX=v_
GRADLE_PROPS=gradle.properties
README=README.md

die() { echo "error: $*" >&2; exit 1; }

# Prints the value of key $1 in properties file $2 (empty if absent).
# The file is parsed, not sourced: keys such as signing.key are not valid
# shell names (#433).
prop() {
  [ -f "$2" ] || return 0
  sed -n "s/^[[:space:]]*$(printf '%s' "$1" | sed 's/\./\\./g')[[:space:]]*[=:][[:space:]]*//p" "$2" | tail -n 1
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

set_dev_version() {
  sed_inplace "$GRADLE_PROPS" \
    -e "s/^version=.*/version=$1/" \
    -e "s/^VERSION_NAME=.*/VERSION_NAME=$1/"
}

# --- 1. Repository state ----------------------------------------------------

command -v java >/dev/null || die "java not found on PATH"

[ -z "$(git status --porcelain)" ] || die "working tree is not clean"

branch=$(git rev-parse --abbrev-ref HEAD)
[ "$branch" = main ] || die "releases are cut from main (on $branch)"

git fetch --quiet origin main
git fetch --quiet --tags origin
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] \
  || die "main is not level with origin/main; pull or push first"

# --- 2. Versions ------------------------------------------------------------

current=$(prop VERSION_NAME "$GRADLE_PROPS")
slf4j_version=$(prop slf4jVersion "$GRADLE_PROPS")
[ -n "$current" ] || die "no VERSION_NAME in $GRADLE_PROPS"
[ -n "$slf4j_version" ] || die "no slf4jVersion in $GRADLE_PROPS"

version=${1:-${current%-SNAPSHOT}}
[[ "$version" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] \
  || die "invalid release version: $version (expected MAJOR.MINOR.PATCH)"
next_version=${NEXT_VERSION:-${BASH_REMATCH[1]}.${BASH_REMATCH[2]}.$((BASH_REMATCH[3] + 1))-SNAPSHOT}
[[ "$next_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT$ ]] \
  || die "invalid next version: $next_version (expected MAJOR.MINOR.PATCH-SNAPSHOT)"

tag=$TAG_PREFIX$version
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null \
    || [ -n "$(git ls-remote --tags origin "refs/tags/$tag")" ]; then
  die "tag $tag already exists"
fi

# --- 3. Credentials ---------------------------------------------------------

if [ "${DRY_RUN:-}" != 1 ]; then
  missing=()
  check_key() {
    local key=$1 env=$2 value
    if [ -f local.properties ]; then
      grep -Eq "^[[:space:]]*${key//./\\.}[[:space:]]*[=:]" local.properties || { missing+=("$key"); return; }
      value=$(prop "$key" local.properties)
    else
      value=${!env:-}
    fi
    [ -n "$value" ] || [ "$key" = signing.password ] || missing+=("$key ($env)")
  }
  check_key signing.keyId SIGNING_KEY_ID
  check_key signing.password SIGNING_PASSWORD
  check_key signing.key SIGNING_KEY
  check_key ossrhUsername OSSRH_USERNAME
  check_key ossrhPassword OSSRH_PASSWORD
  check_key sonatypeStagingProfileId SONATYPE_STAGING_PROFILE_ID
  if [ ${#missing[@]} -gt 0 ]; then
    where=local.properties
    [ -f local.properties ] || where="the environment (no local.properties)"
    die "missing credentials in $where: ${missing[*]}"
  fi
fi

# --- Confirm ----------------------------------------------------------------

last_tag=$(git describe --tags --abbrev=0 --match "${TAG_PREFIX}*" 2>/dev/null || true)
if [ -n "$last_tag" ]; then
  echo "Commits since $last_tag:"
  git --no-pager log --oneline --no-merges "$last_tag..HEAD"
  echo
fi
echo "Release:       $tag (from $current)"
echo "Next version:  $next_version"
[ "${DRY_RUN:-}" = 1 ] && echo "Dry run:       publish, commit, tag and push are only printed"
echo
confirm "Release $tag?" || die "aborted"

# Until the release commit exists, put the files back if anything fails.
restore_files() { git checkout -- "$GRADLE_PROPS" "$README"; }
trap 'restore_files' ERR INT

# --- 4. Set the release version ---------------------------------------------

echo
echo "Setting version $version ..."
set_dev_version "$version"
sed_inplace "$README" \
  -e "s/(logback-android(-jdk8)?:)[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT/\1$next_version/g" \
  -e "s/(logback-android(-jdk8)?:)[0-9]+\.[0-9]+\.[0-9]+([^-0-9]|$)/\1$version\3/g" \
  -e "s/logback-android-[0-9]+\.[0-9]+\.[0-9]+(-debug\.aar)/logback-android-$version\1/g" \
  -e "s#(com/github/tony19/logback-android/)[0-9]+\.[0-9]+\.[0-9]+/#\1$version/#g" \
  -e "s/(slf4j-api:)[0-9]+\.[0-9]+\.[0-9]+/\1$slf4j_version/g"

# --- 5. Publish -------------------------------------------------------------

echo
echo "Building, signing and publishing to Maven Central ..."
run ./gradlew --no-configuration-cache clean \
  publishToSonatype closeAndReleaseSonatypeStagingRepository

# --- 6. Commit and tag ------------------------------------------------------

run git add "$GRADLE_PROPS" "$README"
run git commit -m "chore: release $tag"
run git tag -a "$tag" -m "logback-android-$version"
trap - ERR INT

echo
echo "Setting development version $next_version ..."
set_dev_version "$next_version"
run git add "$GRADLE_PROPS"
run git commit -m "chore: update SNAPSHOT version"

# --- 7. Push ----------------------------------------------------------------

echo
if confirm "Push main and $tag to origin?"; then
  run git push --atomic origin main "$tag"
else
  echo "Not pushed. When ready: git push --atomic origin main $tag"
fi

cat <<EOF

Released $tag. Remaining steps:
  - Check https://repo1.maven.org/maven2/com/github/tony19/logback-android/$version/
    (it can take up to an hour to appear).
  - Publish the GitHub release with notes:
    https://github.com/tony19/logback-android/releases/new?tag=$tag
  - Deploy the docs: scripts/deploydocs.sh $version
EOF
