#!/usr/bin/env python3
"""Check the objects being made public, without a build or signing environment."""

import argparse
import io
import os
import re
import struct
import subprocess
import sys
import zipfile
import zlib


ALLOWED = {b"gplusit@gmail.com", b"noreply@github.com"}
# The immutable Joyride import predates Veloride's commit identity policy.
UPSTREAM = "a4afc71f01ec98d5f09ac5f3c7927a62e9ee77b6"
SECRET = re.compile(
    rb"BEGIN [A-Z ]*PRIVATE KEY|tskey-[a-z]+-|gh[pousr]_[A-Za-z0-9]{30}|"
    rb"github_pat_[A-Za-z0-9]{10}|sk-[A-Za-z0-9_-]{20}|AIza[0-9A-Za-z_-]{30}|"
    rb"ocx_[A-Za-z0-9_-]{20}|login\.tailscale\.com/a/[0-9a-z]{10}"
)
TAILNET = re.compile(
    rb"\b100\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]+\.[0-9]+\b|"
    rb"\bfd7a:115c:a1e0:[0-9a-f:]+|(?<![a-z0-9-])[a-z0-9-]+\.ts\.net\b",
    re.I,
)
EXAMPLES = {b"100.64.0.1", b"100.64.0.7", b"fd7a:115c:a1e0::1", b"example.ts.net"}

# Only these native APK members contain the public Go string table. Keep
# the literals split here: source blobs get no APK exceptions.
TAILNET_LIBRARY = re.compile(r"lib/(?:arm64-v8a|armeabi-v7a|x86_64|x86)/libtailnet\.so")
GO_CONTEXTS = (
    (b"apply-di", b"sk-" + b"configip-forward"),
    (b"/proc/self/fd", b"tskey-" + b"client-tailscale-clipre"),
)
GO_ADDRESSES = {
    b"100.64." + b"0.0",
    b"fd7a:115c:" + b"a1e0::53",
    b"mullvad." + b"ts.net",
}
# The last two fields of a local ZIP header are the name and extra lengths.
LOCAL_HEADER = struct.Struct("<26xHH")


def fail(reason):
    sys.exit("Publication refused: " + reason)


def check_bytes(data, where, *, go_ranges=()):
    offset = 0
    while match := SECRET.search(data, offset):
        start = match.start()
        if not any(
            lo <= start
            and match.end() <= hi
            and data.endswith(before, lo, start)
            and data.startswith(after, start, hi)
            for lo, hi in go_ranges
            for before, after in GO_CONTEXTS
        ):
            fail("possible secret in " + where)
        # A real key can start inside the broad match on the end of 'disk'.
        offset = start + 1
    for match in TAILNET.finditer(data):
        if match[0].lower() in EXAMPLES:
            continue
        if match[0] in GO_ADDRESSES and any(
            lo <= match.start() and match.end() <= hi for lo, hi in go_ranges
        ):
            continue
        fail("tailnet address or name in " + where)


def check_apk(data):
    stored_libraries = []
    seen = set()
    with zipfile.ZipFile(io.BytesIO(data)) as apk:
        for entry in apk.infolist():
            if entry.filename in seen or entry.filename != entry.orig_filename:
                fail("ambiguous APK member")
            seen.add(entry.filename)
            if entry.flag_bits & 1 or entry.compress_type not in (
                zipfile.ZIP_STORED,
                zipfile.ZIP_DEFLATED,
            ):
                fail("encrypted or unsupported APK member")
            stored = entry.compress_type == zipfile.ZIP_STORED
            if stored and entry.compress_size != entry.file_size:
                fail("invalid stored APK member")
            # Read by entry, including stored members, for CRC and local header
            # validation and to check matches at the very edges of each member.
            member = apk.read(entry)
            if len(member) != entry.file_size:
                fail("incomplete APK member")
            go_ranges = ()
            if TAILNET_LIBRARY.fullmatch(entry.filename):
                go_ranges = ((0, len(member)),)
                if stored:
                    # ZIP alignment padding can differ from the central directory.
                    name, extra = LOCAL_HEADER.unpack_from(data, entry.header_offset)
                    start = entry.header_offset + LOCAL_HEADER.size + name + extra
                    stored_libraries.append((start, start + len(member)))
            check_bytes(member, "APK member", go_ranges=go_ranges)
            del member
    if not seen:
        fail("empty APK archive")
    # Include filenames, comments, signing blocks and compressed bytes. Only
    # literal copies in stored library payloads get the same narrow exceptions.
    check_bytes(data, "APK", go_ranges=stored_libraries)


def check_identity(data, kind, where):
    # Raw, not mailmapped. Only headers count, never text in the message.
    headers = data.partition(b"\n\n")[0].split(b"\n")
    for role in (b"author", b"committer") if kind == b"commit" else (b"tagger",):
        lines = [line for line in headers if line.startswith(role + b" ")]
        match = len(lines) == 1 and re.fullmatch(
            rb"[^<>]*<([^<>]+)> -?\d+ [+-]\d{4}", lines[0]
        )
        if not match or match[1] not in ALLOWED:
            fail("unexpected " + role.decode() + " address in " + where)


def git(*args):
    result = subprocess.run(
        ["git", *args],
        check=True,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    )
    return result.stdout.decode("ascii").rstrip("\n")


def resolve(ref):
    return git("rev-parse", "--verify", "--end-of-options", ref + "^{object}")


def push_updates():
    algorithm = git("rev-parse", "--show-object-format")
    if algorithm not in ("sha1", "sha256"):
        fail("unknown object format")
    zero = "0" * (40 if algorithm == "sha1" else 64)
    for line in sys.stdin.buffer:
        row = re.fullmatch(rb"(\S+) ([0-9a-f]+) (refs/\S+) ([0-9a-f]+)\n", line)
        if not row:
            fail("malformed pre-push input")
        local, new, remote, old = map(os.fsdecode, row.groups())
        if len(new) != len(zero) or len(old) != len(zero):
            fail("invalid push object ID")
        git("check-ref-format", remote)
        if local == "(delete)" and new == zero and old != zero:
            continue
        if local == "(delete)" or new == zero:
            fail("invalid deletion")
        check_bytes(row[3], "destination ref")
        yield local, new, None if old == zero else old


def outgoing(updates):
    seen = set()
    for local, new, old in updates:
        if resolve(local) != new:
            fail("push source does not match its object ID")
        # A tag must lead to a commit. Never substitute HEAD, a local tag or a
        # tracking branch for the peer's advertised base. New refs have no base.
        commit = git("rev-parse", "--verify", new + "^{commit}")
        revisions = [new]
        if old:
            git("rev-parse", "--verify", old + "^{commit}")
            revisions.append("^" + old)
        ids = git(
            "rev-list", "--objects", "--no-object-names", *revisions, "--"
        ).splitlines()
        if new not in ids:
            # A rewind can legitimately send no commits. An empty traversal
            # alone is not evidence that we checked the right tip.
            if not old:
                fail("incomplete history")
            git("merge-base", "--is-ancestor", commit, old)
            if new != commit:
                ids.append(new)  # Check annotations even on old commits.
        for oid in ids:
            if oid not in seen:
                seen.add(oid)
                yield oid


def check_history(updates):
    if not updates:
        return
    if git("rev-parse", "--is-shallow-repository") != "false":
        fail("full history required")
    inherited = set()
    if (
        subprocess.run(
            ["git", "cat-file", "-e", UPSTREAM + "^{commit}"], stderr=subprocess.DEVNULL
        ).returncode
        == 0
    ):
        inherited = set(git("rev-list", UPSTREAM, "--").splitlines())
    # Raw objects include messages, tag annotations, filenames and binary blobs.
    # Diffs can omit merge resolutions or hide data via attributes/textconv.
    with subprocess.Popen(
        ["git", "cat-file", "--batch"],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    ) as batch:
        for oid in outgoing(updates):
            batch.stdin.write(oid.encode() + b"\n")
            batch.stdin.flush()
            header = batch.stdout.readline().split()
            if len(header) != 3 or header[0] != oid.encode():
                fail("missing or mismatched object")
            _, kind, size = header
            if kind not in (b"blob", b"tree", b"commit", b"tag") or not size.isdigit():
                fail("invalid object header")
            size = int(size)
            data = batch.stdout.read(size)
            if len(data) != size or batch.stdout.read(1) != b"\n":
                fail("incomplete object")
            if kind == b"tag" or (kind == b"commit" and oid not in inherited):
                check_identity(data, kind, oid[:12])
            check_bytes(data, oid[:12])
        batch.stdin.close()
        if batch.wait():
            fail("cannot read history")
    for local, new, _ in updates:
        if resolve(local) != new:
            fail("push source moved during inspection")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument(
        "--pre-push", action="store_true", help="read Git's ref updates on stdin"
    )
    mode.add_argument("--files", nargs="+", help="check public release files")
    parser.add_argument("--since", help="exclude history reachable from this commit")
    parser.add_argument("ref", nargs="?", help="commit or tag (default: HEAD)")
    args = parser.parse_args()
    if (args.pre_push or args.files) and (args.ref or args.since):
        parser.error("use a revision, --pre-push or --files")
    if args.files:
        for path in args.files:
            with open(path, "rb") as asset:
                if path.lower().endswith(".apk"):
                    check_apk(asset.read())
                else:
                    check_bytes(asset.read(), "public release file")
    elif args.pre_push:
        check_history(list(push_updates()))
    else:
        ref = args.ref or "HEAD"
        check_history(
            [(ref, resolve(ref), resolve(args.since) if args.since else None)]
        )


if __name__ == "__main__":
    os.environ["GIT_NO_REPLACE_OBJECTS"] = "1"
    os.environ["GIT_NO_LAZY_FETCH"] = "1"
    os.environ["GIT_GRAFT_FILE"] = os.devnull
    try:
        main()
    except subprocess.CalledProcessError as error:
        fail("git " + error.cmd[1] + " failed")
    except (
        zipfile.BadZipFile,
        EOFError,
        NotImplementedError,
        struct.error,
        zlib.error,
    ):
        fail("cannot read APK archive")
    except (OSError, ValueError):
        fail("cannot read publication data")
