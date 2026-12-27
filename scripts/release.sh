#!/usr/bin/env bash
# Tests, signs and verifies the version in app/build.gradle.kts, and writes the manifest that the app's update check reads.
#
#   scripts/release.sh              build only
#   scripts/release.sh --publish    also tag it and create its GitHub Release; from a clean main that is pushed
#
# The signing key stays outside the repository: release.p12 (alias veloride) and a one-line password file.
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "$*" >&2; exit 1; }

owner=gplusit@gmail.com
repository=yhzion/veloride-android
version=$(sed -n 's/^ *versionName = "\([0-9.]*\)"$/\1/p' app/build.gradle.kts)
code=$(sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p' app/build.gradle.kts)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && -n $code ]] || fail "No version in app/build.gradle.kts"
tag=v$version
notes=$(awk -v v="$version" '/^## /{on = $2 == v; next} on' CHANGELOG.md)
[[ -n ${notes//[[:space:]]/} ]] || fail "CHANGELOG.md says nothing about $version"

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
tools=$(ls -d "$ANDROID_HOME"/build-tools/3[67].0.0 2>/dev/null | sort -V | tail -1)
[[ -x $tools/zipalign && -x $tools/apksigner ]] || fail "Install Android Build Tools 37.0.0 or 36.0.0"
keydir=${VELORIDE_KEY_DIR:-"$HOME/.local/share/veloride"}
export VELORIDE_STORE=$keydir/release.p12
[[ -r $keydir/password && -r $VELORIDE_STORE ]] || fail "Missing signing files in $keydir"
VELORIDE_PASSWORD=$(cat "$keydir/password")
export VELORIDE_PASSWORD

# Everything since the last release becomes public with this one: who wrote it, and what was ever in it.
last=$(git describe --tags --abbrev=0 --match 'v*' --exclude "$tag" 2>/dev/null || true)
range=${last:+$last..}HEAD
others=$(git log --format='%ae%n%ce' "$range" | sort -u | grep -vxF -e "$owner" -e noreply@github.com || true)
[[ -z $others ]] || fail "Commits in $range with another address than $owner"
secrets='BEGIN [A-Z ]*PRIVATE KEY|tskey-[a-z]+-|gh[pousr]_[A-Za-z0-9]{30}|github_pat_[A-Za-z0-9]{10}|sk-[A-Za-z0-9_-]{20}|AIza[0-9A-Za-z_-]{30}|ocx_[A-Za-z0-9_-]{20}|login\.tailscale\.com/a/[0-9a-z]{10}'
tailnet='\b100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]+\.[0-9]+\b|\bfd7a:115c:a1e0:[0-9a-f:]+|[a-z0-9-]+\.ts\.net\b'
invented='^(100\.64\.0\.[17]|fd7a:115c:a1e0::1|example\.ts\.net)$'
changes=$(mktemp)
trap 'rm -f "$changes"' EXIT
# With -m also what was added while merging.
git log -p -m --no-color "$range" > "$changes"
# Finding nothing is fine, a search that fails is not. -a: one odd byte would hide the rest of a file.
search() { grep -a "$@" || [[ $? == 1 ]]; }
found=$(search -oE "$secrets" "$changes")
[[ -z $found ]] || fail "Something in $range looks like a secret"
found=$(search -F -f "$keydir/password" "$changes")
[[ -z $found ]] || fail "The signing password is in $range"
found=$(search -oiE "$tailnet" "$changes" | search -viE "$invented")
[[ -z $found ]] || fail "A tailnet address or name is in $range"

# The published app is what the tag names: nothing is changed, or lies where the build looks, before and after building.
same() {
    [[ -z $(git status --porcelain --untracked-files=no) && -z $(git status --porcelain -- app kernel native gradle) ]] ||
        fail "There are files that are not committed"
    [[ $(git rev-parse HEAD) == $(git rev-parse origin/main) ]] || fail "HEAD is not the pushed main"
}
publish=
if [[ ${1:-} == --publish ]]; then
    publish=1
    git fetch -q origin main
    same
    ! gh release view "$tag" -R "$repository" >/dev/null 2>&1 || fail "$tag is published already, or a draft of it was left"
fi

./gradlew testDebugUnitTest lintRelease assembleRelease
[[ -z $publish ]] || same
out=app/build/outputs/apk/release
apk=veloride-$version.apk
"$tools/zipalign" -c -P 16 4 "$out/app-release.apk"
"$tools/apksigner" verify --verbose --print-certs "$out/app-release.apk"
cp "$out/app-release.apk" "$out/$apk"
cd "$out"
sha256sum "$apk" > "$apk.sha256"
sha256sum -c "$apk.sha256"
# The app shows the notes as plain text.
plain=$(sed -E 's/\*\*|`//g; s/\[([^]]*)\]\([^)]*\)/\1/g; s/^- /• /' <<< "$notes")
python3 - "$version" "$code" "$(cut -d' ' -f1 "$apk.sha256")" "$plain" > veloride-update.json <<'EOF'
import json, sys
version, code, sha256, notes = sys.argv[1:]
print(json.dumps({"version": version, "code": int(code), "sha256": sha256, "notes": notes.strip()}, ensure_ascii=False, indent=1))
EOF
[[ -n $publish ]] || exit 0

git tag -a "$tag" -m "Veloride $version" 2>/dev/null || [[ $(git rev-parse "$tag^{commit}") == $(git rev-parse HEAD) ]] || fail "$tag names another commit"
git push -q origin "$tag"
# A draft first: the update check must never see a release whose files are still on their way.
gh release create "$tag" "$apk" "$apk.sha256" veloride-update.json -R "$repository" --verify-tag --draft --title "Veloride $version" --notes "$notes"
gh release edit "$tag" -R "$repository" --draft=false --latest
