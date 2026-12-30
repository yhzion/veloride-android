#!/usr/bin/env python3
"""Copy Veloride's replay recordings, look into them and send their model calls again.

The recordings are private: they hold pictures of the screen and what was said.
"""

import argparse
import base64
import hashlib
import http.client
import json
import os
import re
import subprocess
import sys
import time
import zipfile
import zlib
from pathlib import Path
from urllib.parse import urlsplit

PACKAGE = "io.github.yhzion.veloride"
# Read from the environment only, so that it stays out of the command line.
KEY = "VELORIDE_REPLAY_KEY"
ROW = re.compile(r"Row: \d+ name=(\d+-\d+), json=(\{.*\})")
KINDS = {"/v1/chat/completions": "chat", "/transcribe": "speech", "/v1/systemone": "decision"}
VIDEO = ("video.json", "video.mp4")
COLUMNS = "{:<18} {:>4} {:>4} {:<14} {:>9} {:>13} {:>13} {:>11} {:>15} {}"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def load(path):
    """The events of a recording, with every hash checked and bodies and answers put together."""
    try:
        with zipfile.ZipFile(path) as recording:
            parts = {}
            for name in recording.namelist():
                if name.startswith("parts/"):
                    parts[name[6:]] = data = recording.read(name)
                    if digest(data) != name[6:]:
                        raise ValueError
            events = [json.loads(line) for line in recording.read("events.jsonl").splitlines()]
        for event in events:
            if "body" in event:
                event["body"] = b"".join(parts[name] for name in event["body"])
                if digest(event["body"]) != event["sha256"]:
                    raise ValueError
                event["answer"] = parts[event["answer"]]
        return events
    except (OSError, zipfile.BadZipFile, zlib.error, LookupError, TypeError, ValueError):
        sys.exit(f"{path}: not a whole, unchanged recording")


def parsed(data):
    try:
        value = json.loads(data)
    except ValueError:
        return {}
    return value if isinstance(value, dict) else {}


def usage(answer):
    """Prompt tokens, completion tokens and finish reason, where the answer tells them."""
    data = parsed(answer)
    tokens = data.get("usage") or {}
    choice = (data.get("choices") or [{}])[0]
    return tokens.get("prompt_tokens"), tokens.get("completion_tokens"), choice.get("finish_reason")


def meaning(kind, answer):
    """What two answers are compared by: not their ids, times or scores."""
    data = parsed(answer)
    try:
        if kind == "chat":
            return data["choices"][0]["message"].get("content")
        if kind == "speech":
            return data["text"].strip()
        if kind == "decision":
            return {name: value.get("choice") for name, value in data["answers"].items()}
    except (LookupError, TypeError, AttributeError):
        pass
    return answer


def altered(body, kind, args):
    """The body with the named fields changed; the very same bytes if none differs."""
    changes = {"model": args.model, "temperature": args.temperature, "max_tokens": args.max_tokens}
    # A decision model is another model: it changes only when those calls are asked for.
    if kind == "decision" and args.kind == "decision":
        changes = {"model": args.model}
    elif kind != "chat":
        return body
    changes = {name: value for name, value in changes.items() if value is not None}
    if not changes:
        return body
    data = json.loads(body)
    if all(name in data and data[name] == value for name, value in changes.items()):
        return body
    data.update(changes)
    return json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode()


def send(server, path, body, key):
    """One POST, to this server only: redirects and proxies would hand the key to another."""
    connection_type = http.client.HTTPSConnection if server.scheme == "https" else http.client.HTTPConnection
    connection = connection_type(server.hostname, server.port, timeout=120)
    headers = {"Content-Type": "application/json"}
    if key:
        headers["Authorization"] = "Bearer " + key
    began = time.monotonic()
    try:
        connection.request("POST", server.path + path, body, headers)
        response = connection.getresponse()
        status, answer = response.status, response.read()
    except TimeoutError:
        status, answer = 0, b"timeout"
    except (OSError, http.client.HTTPException):
        status, answer = 0, b"unreachable"
    finally:
        connection.close()
    return status, answer, round((time.monotonic() - began) * 1000)


def address(text):
    text = text.rstrip("/").removesuffix("/v1")
    url = urlsplit(text if "://" in text else "http://" + text)
    if url.scheme not in ("http", "https") or not url.hostname or url.username is not None:
        raise argparse.ArgumentTypeError("expected http(s)://host[:port]")
    url.port  # Raises ValueError for a bad one.
    return url


def run(args):
    key = os.environ.get(KEY, "")
    # http.client would quote a key it refuses in its error.
    if not all("!" <= c <= "~" for c in key):
        sys.exit(KEY + " holds characters that a key cannot have")
    # All of them are checked before the first one is sent.
    recordings = [(path.stem, load(path)) for path in args.files]
    print(COLUMNS.format("recording", "call", "step", "body", "status", "time ms", "prompt tok",
                         "compl tok", "finish", "answer"))
    for name, events in recordings:
        calls = (event for event in events if event["type"] == "call")
        for number, call in enumerate(calls, 1):
            kind = KINDS.get(call["path"])
            if args.kind and kind != args.kind:
                continue
            then = [call["status"], call["ms"], *usage(call.get("answer", b""))]
            now = [None] * 5
            same = None
            if "body" not in call:
                state = "not replayable"
            else:
                body = altered(call["body"], kind, args)
                state = "identical" if body == call["body"] else "overridden"
                if args.server:
                    # The phone sends no key to the speech service.
                    status, answer, ms = send(args.server, call["path"], body, "" if kind == "speech" else key)
                    now = [status, ms, *usage(answer)]
                    same = "same" if meaning(kind, answer) == meaning(kind, call["answer"]) else "differs"
            shown = ("/".join("-" if v is None else str(v) for v in pair) for pair in zip(then, now))
            print(COLUMNS.format(name, number, call["step"], state, *shown, same or "-"), flush=True)


def media(value, key=""):
    """The pictures and sounds that a request body carries, as extension and base64 text."""
    if isinstance(value, dict):
        for name, item in value.items():
            yield from media(item, name)
    elif isinstance(value, list):
        for item in value:
            yield from media(item, key)
    elif isinstance(value, str):
        if key == "audio_wav_b64":
            yield "wav", value
        elif found := re.match(r"data:(?:image|audio)/([a-z0-9.+-]+);base64,", value):
            yield {"jpeg": "jpg"}.get(found[1], found[1]), value[found.end():]


def video(recording):
    """The two entries of the video, both or neither, and what is wrong if one cannot be had."""
    names = set(recording.namelist())
    if names.isdisjoint(VIDEO):
        return {}, None
    entries = {}
    for name in VIDEO:
        if name not in names:
            return {}, f"{name} is missing"
        try:
            entries[name] = recording.read(name)
        # The video is optional: whatever is wrong with it, the rest is still good.
        # The error is not shown, as it may quote bytes of the recording.
        except Exception:
            return {}, f"{name} cannot be read"
    return entries, None


def unpack(args):
    events = load(args.file)
    out = args.dir / args.file.stem
    out.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.file) as recording:
        (out / "events.jsonl").write_bytes(recording.read("events.jsonl"))
        # A recording of a shared screen: the model never got it.
        entries, fault = video(recording)
    for name, data in entries.items():
        (out / name).write_bytes(data)
    if fault:
        print(f"{args.file}: video left out: {fault}", file=sys.stderr)
        for name in VIDEO:
            if (out / name).exists():
                print(f"{out / name}: was there before this unpack; left as it is", file=sys.stderr)
    calls = (event for event in events if event["type"] == "call")
    for number, call in enumerate(calls, 1):
        if "body" not in call:
            continue
        (out / f"call-{number}.request.json").write_bytes(call["body"])
        suffix = "json" if parsed(call["answer"]) else "txt"
        (out / f"call-{number}.answer.{suffix}").write_bytes(call["answer"])
        for extension, text in media(parsed(call["body"])):
            data = base64.b64decode(text)
            (out / f"media-{digest(data)[:16]}.{extension}").write_bytes(data)
    print(out)


def content(command, uri):
    result = subprocess.run(["adb", "exec-out", "content", command, "--uri", uri],
                            stdin=subprocess.DEVNULL, capture_output=True)
    if result.returncode:
        sys.exit("adb: " + result.stderr.decode(errors="replace").strip())
    return result.stdout


def pull(args):
    uri = f"content://{args.package}.replay"
    listed = content("query", uri).decode()
    rows = [] if listed.startswith("No result found") else [ROW.fullmatch(line) for line in listed.splitlines()]
    if not all(rows):
        sys.exit("The phone gave no list of recordings: " + listed[:200])
    args.dir.mkdir(parents=True, exist_ok=True)
    copied = 0
    for row in rows:
        name, about = row[1], row[2]
        (args.dir / f"{name}.json").write_text(about + "\n")
        target = args.dir / f"{name}.zip"
        if parsed(about).get("kept") is not True:
            if target.exists():
                print(f"{target}: the phone no longer keeps this recording; delete this copy", file=sys.stderr)
        elif not target.exists():
            part = args.dir / f"{name}.zip.part"
            try:
                part.write_bytes(content("read", f"{uri}/{name}"))
                # The content tool reports errors as output and still succeeds.
                load(part)
                part.rename(target)
                copied += 1
            finally:
                part.unlink(missing_ok=True)
    print(f"{len(rows)} listed, {copied} copied")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True)

    command = commands.add_parser("pull", help="copy the recordings over adb (ANDROID_SERIAL picks the phone)")
    command.add_argument("dir", type=Path)
    command.add_argument("--package", default=PACKAGE, help="application id (default: %(default)s)")
    command.set_defaults(action=pull)

    command = commands.add_parser("unpack", help="write bodies, answers, pictures and sounds to look at")
    command.add_argument("file", type=Path)
    command.add_argument("dir", type=Path)
    command.set_defaults(action=unpack)

    command = commands.add_parser("run", help="check the hashes and, with --server, send the calls again",
                                  epilog=f"The key for the server is read from {KEY}.")
    command.add_argument("files", type=Path, nargs="+")
    command.add_argument("--server", type=address)
    command.add_argument("--kind", choices=sorted(KINDS.values()))
    command.add_argument("--model")
    command.add_argument("--temperature", type=float)
    command.add_argument("--max-tokens", type=int)
    command.set_defaults(action=run)

    args = parser.parse_args()
    # Whatever is written here is as private as on the phone.
    os.umask(0o077)
    if hasattr(args, "package") and not re.fullmatch(r"[\w.]+", args.package):
        parser.error("not an application id")
    args.action(args)


if __name__ == "__main__":
    main()
