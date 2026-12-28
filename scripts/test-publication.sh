#!/usr/bin/env bash
# Local Git and APK fixtures only. No installed hooks, SDK, signing files or network.
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
for name in "${!GIT_@}"; do unset "$name"; done
unset VELORIDE_KEY_DIR VELORIDE_STORE VELORIDE_PASSWORD
sandbox=$(mktemp -d)
trap 'rm -rf "$sandbox"' EXIT
export HOME=$sandbox GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_ALLOW_PROTOCOL=file
export GIT_AUTHOR_NAME=Test GIT_COMMITTER_NAME=Test
export GIT_AUTHOR_EMAIL=noreply@github.com GIT_COMMITTER_EMAIL=noreply@github.com

git init -q --bare -b main "$sandbox/peer"
git init -q -b main "$sandbox/work"
cd "$sandbox/work"
ln -s "$root/scripts" scripts
hook=$root/.githooks/pre-push
check=scripts/check-publication.py
push() { git -c core.hooksPath="$root/.githooks" push -q "$sandbox/peer" "$@"; }
reject() {
    local reason=$1
    shift
    if "$@" > "$sandbox/result" 2>&1 || ! grep -qF 'Publication refused:' "$sandbox/result"; then
        echo "Expected a publication refusal: $reason" >&2
        exit 1
    fi
}

printf '%s\n' '100.64.0.7' 'example.ts.net' > public
git add public
git commit -qm initial
base=$(git rev-parse HEAD)
zero=${base//?/0}
git tag -a safe -m safe
"$check"
"$check" --files public
"$check" --since "$base" refs/tags/safe
reject 'unreadable public artifact' "$check" --files absent
push main refs/tags/safe
push :refs/tags/safe
# Release pins the object rather than resolving a tag again at push time.
push --no-follow-tags "$(git rev-parse refs/tags/safe):refs/tags/safe"

# A non-HEAD new branch whose tip looks harmless, even to a text-only diff.
git switch -qc topic
printf '\0gh%s_%030d\n' p 1 > public
git commit -qam transient
printf 'clean\n' > public
git commit -qam restored
git switch -q main
reject 'earlier binary blob' "$check" topic
"$check" --since topic~1 topic
reject 'second ref on first push' push main:refs/heads/also topic
reject 'existing remote branch' push topic:refs/heads/main

other=other@example.invalid
author=$(GIT_AUTHOR_EMAIL=$other git commit-tree 'HEAD^{tree}' -p HEAD -m test)
committer=$(GIT_COMMITTER_EMAIL=$other git commit-tree 'HEAD^{tree}' -p HEAD -m test)
# Local replacements must not conceal the identity sent over the wire.
git replace "$author" "$base"
reject 'foreign author' "$check" "$author"
reject 'foreign committer' push "$committer:refs/heads/main"
GIT_COMMITTER_EMAIL=$other git tag -a foreign -m public
reject 'foreign tagger' push refs/tags/foreign
# Only the fixed import's commit identities can differ, never later authors or content.
sed -E "s/^UPSTREAM = .*/UPSTREAM = \"$author\"/" "$check" > "$sandbox/import.py"
python3 "$sandbox/import.py" "$author"
reject 'non-imported committer' python3 "$sandbox/import.py" "$committer"
sed -E "s/^UPSTREAM = .*/UPSTREAM = \"$(git rev-parse topic)\"/" "$check" > "$sandbox/import.py"
reject 'inherited private content' python3 "$sandbox/import.py" topic
private=$(printf '100.64.%d.%d' 2 3)
git tag -a unsafe -m "$private"
reject 'annotated tag' "$check" --since "$base" refs/tags/unsafe
reject 'tag push' push refs/tags/unsafe
printf '%s\n' "$private" > asset
reject 'public artifact' "$check" --files asset

git commit --allow-empty -qm next
tip=$(git rev-parse HEAD)
reject 'wrong local ID' "$hook" <<<"refs/heads/main $base refs/heads/new $zero"
reject 'unavailable peer base' "$hook" <<<"HEAD $tip refs/heads/main ${zero//0/1}"
reject 'malformed input' "$hook" <<<"HEAD $tip refs/heads/main"
reject 'commit message' push "$(git commit-tree 'HEAD^{tree}' -p HEAD -m "$private"):refs/heads/main"
push main

# Ordinary ZIPs exercise both direct and deflated APK payloads. Assemble
# rejected strings only in the disposable fixtures, not in this Git blob.
python3 - <<'PY'
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

arm = "lib/arm64-v8a/libtailnet.so"
x86 = "lib/x86_64/libtailnet.so"
disk = b"apply-di" + b"sk-" + b"configip-forward"
client = b"tskey-" + b"client-"
table = b"/proc/self/fd" + client + b"tailscale-clipre"
network = b"100.64." + b"0.0"
ipv6 = b"fd7a:115c:" + b"a1e0::"
suffix = b"ts.net"
library = b"\0".join((disk + b"ingfalse", table + b"fix", network, ipv6 + b"53", b"mullvad." + suffix))
with ZipFile("public.apk", "w") as apk:
    apk.writestr(arm, library)
    apk.writestr(x86, library, compress_type=ZIP_DEFLATED)
    apk.writestr("resources.arsc", b"100.64.0.1\0")


def bad(name, data, member=arm, method=ZIP_DEFLATED, comment=b""):
    with ZipFile(f"bad-{name}.apk", "w", method) as apk:
        apk.writestr(member, data)
        apk.comment = comment


bad("compressed-secret", b"gh" + b"p_" + b"a" * 32, "classes.dex")
bad("overlapping-key", disk + b"sk-" + b"x" * 32)
bad("adjacent-client", table + client + b"x" * 32, method=ZIP_STORED)
bad("wrong-prefix", client + b"tailscale-clipre")
bad("wrong-suffix", b"/proc/self/fd" + client + b"tailscale-clisecret")
bad("wrong-member", library, "assets/" + arm)
bad("resource", network, "resources.arsc")
bad("comment", library, method=ZIP_STORED, comment=table)
bad("wrong-disk-prefix", b"other-" + disk[6:] + b"ingfalse")
bad("wrong-disk-suffix", disk[:-1] + b"x" * 20)
bad("compressed-resource-address", b"100.64." + b"2.3", "resources.arsc")
bad("longer-ipv6", ipv6 + b"530", x86)
bad("ipv4", library + b"\0" + b"100.64." + b"2.3")
bad("ipv6", ipv6 + b"1234", x86)
bad("hostname", b"private." + suffix)
bad("stored-address", b"100.64." + b"2.3", method=ZIP_STORED)
bad("crc", b"harmless", method=ZIP_STORED)
crc = Path("bad-crc.apk")
crc.write_bytes(crc.read_bytes().replace(b"harmless", b"modified"))
Path("bad-malformed.apk").write_bytes(b"not an archive")
PY
"$check" --files public public.apk
for file in bad-*.apk; do
    reject "$file" "$check" --files "$file"
done
cp public.apk public.zip
reject 'APK exceptions in ordinary files' "$check" --files public.zip
git add public.apk
git commit -qm packaged
reject 'APK exceptions in Git history' "$check" --since "$tip" HEAD
