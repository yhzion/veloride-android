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

export GIT_NO_REPLACE_OBJECTS=1
root=$PWD
checker=$root/scripts/check-publication.py
checked=$(git rev-parse --verify 'HEAD^{commit}')
repository=yhzion/veloride-android
version=$(sed -n 's/^ *versionName = "\([0-9.]*\)"$/\1/p' app/build.gradle.kts)
code=$(sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p' app/build.gradle.kts)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && -n $code ]] || fail "No version in app/build.gradle.kts"
tag=v$version
notes=$(awk -v v="$version" '/^## /{on = $2 == v; next} on' CHANGELOG.md)
[[ -n ${notes//[[:space:]]/} ]] || fail "CHANGELOG.md says nothing about $version"
python3 "$checker" "$checked"

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
tools=$(ls -d "$ANDROID_HOME"/build-tools/3[67].0.0 2>/dev/null | sort -V | tail -1)
[[ -x $tools/zipalign && -x $tools/apksigner ]] || fail "Install Android Build Tools 37.0.0 or 36.0.0"
keydir=${VELORIDE_KEY_DIR:-"$HOME/.local/share/veloride"}
[[ $keydir == /* ]] || keydir=$root/$keydir
export VELORIDE_STORE=$keydir/release.p12
[[ -r $keydir/password && -r $VELORIDE_STORE ]] || fail "Missing signing files in $keydir"
VELORIDE_PASSWORD=$(cat "$keydir/password")
[[ -n $VELORIDE_PASSWORD && $VELORIDE_PASSWORD != *$'\n'* ]] || fail "Expected a one-line signing password"

# Only the signing environment can do this additional check. Read the entire
# stream: a failed producer or search must not count as a clean result.
reject_password() {
    if grep -aF -f "$keydir/password" "$@" >/dev/null; then
        fail "The signing password is in the publication"
    else
        [[ $? == 1 ]] || fail "Could not check the signing password"
    fi
}
git log --format=raw --root -p -m --text --no-color --no-ext-diff --no-textconv "$checked" -- | reject_password

# The published app is what the tag names: nothing is changed, or lies where the build looks, before and after building.
same() {
    local tracked inputs head main
    tracked=$(git -C "$root" status --porcelain --untracked-files=no)
    inputs=$(git -C "$root" status --porcelain -- app kernel native gradle)
    [[ -z $tracked && -z $inputs ]] || fail "There are files that are not committed"
    head=$(git rev-parse --verify HEAD)
    main=$(git rev-parse --verify refs/remotes/origin/main)
    [[ $head == "$checked" && $main == "$checked" ]] || fail "The checked commit is not HEAD and the pushed main"
}
publish=
if [[ ${1:-} == --publish ]]; then
    publish=1
    git fetch -q origin refs/heads/main
    fetched=$(git rev-parse --verify 'FETCH_HEAD^{commit}')
    [[ $fetched == "$checked" ]] || fail "The fetched main differs from the checked commit"
    same
    existing=$(gh api --paginate "repos/$repository/releases" --jq ".[] | select(.tag_name == \"$tag\") | .tag_name")
    [[ -z $existing ]] || fail "$tag is published already, or a draft of it was left"
fi

export VELORIDE_PASSWORD
./gradlew testDebugUnitTest lintRelease assembleRelease
unset VELORIDE_PASSWORD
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
sha=$(cut -d' ' -f1 "$apk.sha256")
python3 - "$version" "$code" "$sha" "$plain" > veloride-update.json <<'EOF'
import json, sys
version, code, sha256, notes = sys.argv[1:]
print(json.dumps({"version": version, "code": int(code), "sha256": sha256, "notes": notes.strip()}, ensure_ascii=False, indent=1))
EOF
assets=("$apk" "$apk.sha256" veloride-update.json)
checksums=$(sha256sum "${assets[@]}")
# GitHub receives the original notes, not the plain text in the manifest.
python3 "$checker" --files /dev/stdin "${assets[@]}" <<< "$notes"
reject_password - "${assets[@]}" <<< "$notes"
# The raw APK check cannot see a password in a deflated member. With pipefail
# a failed extraction also stops publication, even if grep finds no match.
python3 - "$apk" <<'PY' | reject_password
import shutil, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as apk:
    for entry in apk.infolist():
        if entry.compress_type != zipfile.ZIP_STORED:
            with apk.open(entry) as member:
                shutil.copyfileobj(member, sys.stdout.buffer)
PY
[[ -n $publish ]] || exit 0

ref=refs/tags/$tag
git show-ref --verify --quiet "$ref" || {
    [[ $? == 1 ]] || fail "Could not inspect the release tag"
    git tag -a "$tag" -m "Veloride $version" "$checked"
}
object=$(git rev-parse --verify "$ref")
# Accept a lightweight tag or one annotation directly on the checked commit.
# An extra layer would be another message needing the private check.
if [[ $object != "$checked" ]]; then
    target=$(git cat-file tag "$object" | sed -n '1s/^object //p')
    [[ $target == "$checked" ]] || fail "$tag does not point directly to the checked commit"
    python3 "$checker" --since "$checked" "$object"
    git cat-file tag "$object" | reject_password
fi
same
current=$(git rev-parse --verify "$ref")
[[ $current == "$object" ]] || fail "The release tag moved during inspection"
sha256sum --check --status <<< "$checksums" || fail "Release files changed during inspection"
git push -q --no-follow-tags origin "$object:$ref"
remote=$(gh api "repos/$repository/git/ref/tags/$tag" --jq '.object.sha')
[[ $remote == "$object" ]] || fail "The published tag differs from the checked tag"
# A draft first: the update check must never see a release whose files are still on their way.
sha256sum --check --status <<< "$checksums" || fail "Release files changed during the push"
gh release create "$tag" "${assets[@]}" -R "$repository" --verify-tag --draft --title "Veloride $version" --notes "$notes"
gh release edit "$tag" -R "$repository" --draft=false --latest
