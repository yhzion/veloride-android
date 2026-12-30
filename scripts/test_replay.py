#!/usr/bin/env python3
"""replay.py against made-up recordings, a local server and a stand-in for adb."""

import base64
import hashlib
import json
import os
import struct
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SCRIPT = Path(__file__).with_name("replay.py")
KEY = "made-up-replay-key"
PICTURE = bytes(range(256)) * 8
SOUND = b"RIFF" + bytes(range(256)) * 8


def as_android(data):
    return base64.b64encode(data).decode().replace("/", "\\/").encode()


CHAT = (b'{"model":"made-up","max_tokens":3000,"messages":[{"role":"user","content":"\xed\x95\x9c",'
        b'"image_url":{"url":"data:image\\/jpeg;base64,', as_android(PICTURE), b'"}}],"temperature":1.0}')
SPEECH = (b'{"audio_wav_b64":"', as_android(SOUND), b'","private":true}')
DECISION = (b'{"model":"clef-2","questions":{}}',)


def chat_answer(content, prompt, completion):
    return json.dumps({"choices": [{"message": {"content": content}, "finish_reason": "stop"}],
                       "usage": {"prompt_tokens": prompt, "completion_tokens": completion}}).encode()


CALLS = (
    ("/v1/chat/completions", CHAT, chat_answer("tap", 111, 22)),
    ("/transcribe", SPEECH, '{"text":"노래 꺼 줘."}'.encode()),
    ("/v1/systemone", DECISION, b'{"answers":{"count":{"choice":"ALL","confidence":0.99}}}'),
    ("/v1/chat/completions", None, b""),
)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def recording(path, change=None):
    """A recording as the app writes it; [change] may spoil one of its entries."""
    entries, events = {}, []
    for number, (url, pieces, answer) in enumerate(CALLS, 1):
        event = {"type": "call", "at": number, "ms": 40, "path": url, "status": 200, "step": number, "look": 0,
                 "replayable": pieces is not None}
        if pieces:
            for piece in (*pieces, answer):
                entries["parts/" + digest(piece)] = piece
            event.update(sha256=digest(b"".join(pieces)), body=[digest(p) for p in pieces], answer=digest(answer))
        events.append(event)
    events.append({"type": "taken", "at": 9, "words": "노래 꺼 줘.", "taken": "NEW"})
    entries["events.jsonl"] = "".join(json.dumps(e, ensure_ascii=False) + "\n" for e in events).encode()
    if change:
        change(entries)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return path


def overwrite(path, member, data):
    """Spoils the first bytes of a member as it lies in the archive; the directory stays whole."""
    with zipfile.ZipFile(path) as archive:
        offset = archive.getinfo(member).header_offset
    raw = bytearray(path.read_bytes())
    start = offset + 30 + sum(struct.unpack_from("<HH", raw, offset + 26))
    raw[start:start + len(data)] = data
    path.write_bytes(raw)


def files(directory):
    return {path.name: path.read_bytes() for path in directory.iterdir()}


class Server:
    def __init__(self, respond):
        received = self.received = []

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                received.append((self.path, digest(body), self.headers["Authorization"], body))
                status, headers, answer = respond(self.path, self.headers["Authorization"])
                self.send_response(status)
                for name, value in headers:
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(answer)))
                self.end_headers()
                self.wfile.write(answer)

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def ok(path, authorization):
    return 200, [], chat_answer("tap", 112, 23)


class ReplayTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.dir = Path(temporary.name)
        self.file = recording(self.dir / "100-1.zip")

    def serve(self, respond=ok):
        server = Server(respond)
        self.addCleanup(server.close)
        return server

    def replay(self, *args, key=KEY, env=()):
        return subprocess.run([sys.executable, SCRIPT, *map(str, args)], capture_output=True, text=True,
                              env={**os.environ, "VELORIDE_REPLAY_KEY": key, **dict(env)}, timeout=60)

    def rows(self, result):
        self.assertEqual(result.returncode, 0, result.stderr)
        return [line.split() for line in result.stdout.splitlines()[1:]]

    def test_identical(self):
        server = self.serve()
        rows = self.rows(self.replay("run", self.file, "--server", server.url + "/v1/"))
        self.assertEqual([path for path, *_ in server.received], [url for url, pieces, _ in CALLS if pieces])
        self.assertEqual([sha for _, sha, *_ in server.received],
                         [digest(b"".join(pieces)) for _, pieces, _ in CALLS if pieces])
        self.assertEqual([row[3] for row in rows], ["identical"] * 3 + ["not"])

        server.received.clear()
        self.assertEqual([row[3] for row in self.rows(self.replay("run", self.file))],
                         ["identical"] * 3 + ["not"])
        self.assertEqual(server.received, [])

        def flip(entries):
            name = "parts/" + digest(CHAT[1])
            entries[name] = bytes([entries[name][0] ^ 1]) + entries[name][1:]

        def reorder(entries):
            lines = entries["events.jsonl"].decode().splitlines()
            first = json.loads(lines[0])
            first["body"].reverse()
            entries["events.jsonl"] = "\n".join([json.dumps(first), *lines[1:]]).encode()

        for change in (flip, reorder):
            broken = recording(self.dir / "100-2.zip", change)
            result = self.replay("run", self.file, broken, "--server", server.url)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(server.received, [])

    def test_overrides(self):
        server = self.serve()
        rows = self.rows(self.replay("run", self.file, "--server", server.url, "--model", "other",
                                     "--temperature", "0", "--max-tokens", "5"))
        sent = json.loads(server.received[0][3])
        original = json.loads(b"".join(CHAT))
        self.assertEqual(sent, {**original, "model": "other", "temperature": 0, "max_tokens": 5})
        self.assertEqual(list(sent), list(original))
        self.assertEqual(server.received[1][3], b"".join(SPEECH))
        self.assertEqual(server.received[2][3], b"".join(DECISION))
        self.assertEqual([row[3] for row in rows], ["overridden", "identical", "identical", "not"])

        server.received.clear()
        rows = self.rows(self.replay("run", self.file, "--server", server.url, "--kind", "decision", "--model", "other"))
        self.assertEqual(json.loads(server.received[0][3]), {"model": "other", "questions": {}})
        self.assertEqual([row[3] for row in rows], ["overridden"])

        server.received.clear()
        rows = self.rows(self.replay("run", self.file, "--server", server.url, "--kind", "chat", "--max-tokens", "3000"))
        self.assertEqual(server.received[0][3], b"".join(CHAT))
        self.assertEqual(rows[0][3], "identical")

    def test_report(self):
        def respond(path, authorization):
            if path == "/transcribe":
                return 200, [], '{"text":"노래 꺼 줘."}'.encode()
            if path == "/v1/systemone":
                return 401, [], f"bad key {authorization}".encode()
            return 200, [], chat_answer("tap", 112, 23)

        server = self.serve(respond)
        result = self.replay("run", self.file, "--server", server.url)
        chat, speech, decision, unrecorded = self.rows(result)
        self.assertEqual(chat[:5], ["100-1", "1", "1", "identical", "200/200"])
        self.assertRegex(chat[5], r"^40/\d+$")
        self.assertEqual(chat[6:], ["111/112", "22/23", "stop/stop", "same"])
        self.assertEqual(speech[-1], "same")
        self.assertEqual((decision[4], decision[-1]), ("200/401", "differs"))
        self.assertEqual(unrecorded[3:], ["not", "replayable", "200/-", "40/-", "-/-", "-/-", "-/-", "-"])
        self.assertEqual([authorization for _, _, authorization, _ in server.received],
                         ["Bearer " + KEY, None, "Bearer " + KEY])
        self.assertNotIn(KEY, result.stdout + result.stderr)

        elsewhere = self.serve()
        moved = self.serve(lambda path, authorization: (307, [("Location", elsewhere.url + path)], b""))
        rows = self.rows(self.replay("run", self.file, "--server", moved.url, "--kind", "chat"))
        self.assertEqual((rows[0][4], elsewhere.received), ("200/307", []))

        closed = Server(ok)
        closed.close()
        rows = self.rows(self.replay("run", self.file, "--server", closed.url, "--kind", "chat"))
        self.assertEqual(rows[0][4], "200/0")

        result = self.replay("run", self.file, "--server", server.url, key=KEY + "\nmore")
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn(KEY, result.stdout + result.stderr)

    def test_unpack(self):
        result = self.replay("unpack", self.file, self.dir / "out")
        self.assertEqual(result.returncode, 0, result.stderr)
        out = self.dir / "out" / "100-1"
        self.assertEqual((out / "call-1.request.json").read_bytes(), b"".join(CHAT))
        self.assertEqual((out / f"media-{digest(PICTURE)[:16]}.jpg").read_bytes(), PICTURE)
        self.assertEqual((out / f"media-{digest(SOUND)[:16]}.wav").read_bytes(), SOUND)
        self.assertFalse((out / "call-4.request.json").exists())
        # As 0.6.0 wrote it, without a video.
        self.assertFalse((out / "video.json").exists())
        self.assertFalse((out / "video.mp4").exists())
        self.assertEqual(result.stderr, "")

    def test_video(self):
        film = b"made-up mp4" * 100
        video = {"video.json": b'{"at":7,"ms":1000,"frames":2}', "video.mp4": film}
        result = self.replay("unpack", self.file, self.dir / "out")
        self.assertEqual(result.returncode, 0, result.stderr)
        without = files(self.dir / "out" / "100-1")
        server = self.serve()

        def add(name, members, method):
            file = recording(self.dir / f"{name}.zip")
            with zipfile.ZipFile(file, "a") as archive:
                for member, data in members.items():
                    archive.writestr(member, data, compress_type=method)
            return file

        def check(file, expected):
            result = self.replay("unpack", file, self.dir / "out")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(files(self.dir / "out" / file.stem), expected)
            server.received.clear()
            rows = self.rows(self.replay("run", file, "--server", server.url))
            self.assertEqual([row[3] for row in rows], ["identical"] * 3 + ["not"])
            self.assertEqual([body for *_, body in server.received],
                             [b"".join(pieces) for _, pieces, _ in CALLS if pieces])
            for *_, body in server.received:
                self.assertNotIn(b"made-up mp4", body)
                self.assertNotIn(base64.b64encode(film)[:40], body)
            return result.stderr

        self.assertEqual(check(add("200-0", video, zipfile.ZIP_STORED), {**without, **video}), "")

        number = 0
        for member in video:
            for fault in ("crc", "deflate", "missing"):
                with self.subTest(member=member, fault=fault):
                    number += 1
                    members = {name: data for name, data in video.items() if fault != "missing" or name != member}
                    method = zipfile.ZIP_DEFLATED if fault == "deflate" else zipfile.ZIP_STORED
                    file = add(f"200-{number}", members, method)
                    if fault != "missing":
                        # For deflate: a last, stored block whose two lengths do not match.
                        overwrite(file, member, b"X" if fault == "crc" else b"\x01\0\0\0\0")
                        error, text = ((zipfile.BadZipFile, "Bad CRC-32") if fault == "crc"
                                       else (zlib.error, "invalid stored block lengths"))
                        with zipfile.ZipFile(file) as archive, self.assertRaisesRegex(error, text):
                            archive.read(member)
                    problem = "is missing" if fault == "missing" else "cannot be read"
                    self.assertEqual(check(file, without), f"{file}: video left out: {member} {problem}\n")

        # What was in the directory before is not removed, but it is pointed out.
        out = self.dir / "out" / file.stem
        (out / "video.json").write_bytes(b"old")
        (out / "notes.txt").write_bytes(b"mine")
        self.assertIn(f"{out / 'video.json'}: was there before",
                      check(file, {**without, "video.json": b"old", "notes.txt": b"mine"}))

    def test_pull(self):
        adb = self.dir / "bin" / "adb"
        adb.parent.mkdir()
        adb.write_text(f"""#!{sys.executable}
import sys
from pathlib import Path
with open({str(self.dir / "adb.log")!r}, "a") as log:
    print(*sys.argv[1:], file=log)
if sys.argv[3] == "query":
    print('Row: 0 name=100-1, json={{"kept":true,"model":"a, b"}}')
    print('Row: 1 name=100-2, json={{"kept":false,"reason":"password"}}')
    print('Row: 2 name=100-3, json={{"kept":true}}')
elif sys.argv[5].endswith("/100-1"):
    sys.stdout.buffer.write(Path({str(self.file)!r}).read_bytes())
else:
    print("Error while accessing provider")
""")
        adb.chmod(0o700)
        out = self.dir / "pulled"
        env = {"PATH": f"{adb.parent}{os.pathsep}{os.environ['PATH']}"}
        result = self.replay("pull", out, env=env)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((out / "100-1.zip").read_bytes(), self.file.read_bytes())
        self.assertEqual(sorted(p.name for p in out.iterdir()),
                         ["100-1.json", "100-1.zip", "100-2.json", "100-3.json"])
        uri = "content://io.github.yhzion.veloride.replay"
        self.assertEqual((self.dir / "adb.log").read_text().splitlines(), [
            f"exec-out content query --uri {uri}",
            f"exec-out content read --uri {uri}/100-1",
            f"exec-out content read --uri {uri}/100-3",
        ])


if __name__ == "__main__":
    unittest.main()
