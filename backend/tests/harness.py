"""Child processes, loopback ports and a deliberately low-level HTTP client for the contracts.

The client works on raw sockets so that request targets, framing, early answers and truncated
streams stay exactly as they were on the wire. Every wait is bounded.
"""

import ipaddress
import json
import os
import select
import signal
import socket
import struct
import subprocess
import tempfile
import time

TIMEOUT = 10.0
BIG_TIMEOUT = 90.0
STARTUP_TIMEOUT = 30.0
EXIT_LIMIT = 31.0  # The contract's 30 s, plus one second of scheduling slack.
MIB = 1024 * 1024

# Filled in by contracts.py.
BINARIES = {}
_children = []


class NoResponse(Exception):
    """The connection ended before a whole response head."""


def wait_until(predicate, timeout=TIMEOUT, interval=0.02):
    """The first true value of the predicate, or its last false one after the timeout."""
    deadline = time.monotonic() + timeout
    while True:
        value = predicate()
        if value or time.monotonic() >= deadline:
            return value
        time.sleep(interval)


def free_port():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def dead_port():
    """A port that refuses connections for as long as the returned socket stays open."""
    held = socket.socket()
    held.bind(("127.0.0.1", 0))
    return held, held.getsockname()[1]


def port_is_free(port):
    with socket.socket() as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind(("127.0.0.1", port))
            probe.listen()
        except OSError:
            return False
    return True


def base_environment():
    """A small environment: nothing private of the runner reaches the binaries."""
    kept = ("PATH", "HOME", "TMPDIR", "TZ", "LD_LIBRARY_PATH", "PYTHONHOME")
    env = {name: os.environ[name] for name in kept if name in os.environ}
    # The most talkative settings, so that the privacy checks see debug output too.
    env.update(LANG="C.UTF-8", RUST_LOG="trace", RUST_BACKTRACE="1")
    return env


class Child:
    """One binary under test, in its own process group, with its output kept in a file."""

    def __init__(self, binary, env, port):
        self.port = port
        self._directory = tempfile.TemporaryDirectory()
        self._log = os.path.join(self._directory.name, "output")
        # Append mode: reading through another handle never moves where the child writes.
        with open(self._log, "ab") as log:
            self.process = subprocess.Popen(
                [binary],
                env=env,
                stdin=subprocess.DEVNULL,
                stdout=log,
                stderr=log,
                start_new_session=True,
            )
        _children.append(self)

    def output(self):
        with open(self._log, "rb") as log:
            return log.read()

    def terminate(self):
        self.process.send_signal(signal.SIGTERM)

    def wait_exit(self, limit=EXIT_LIMIT):
        try:
            return self.process.wait(timeout=limit)
        except subprocess.TimeoutExpired:
            raise AssertionError(f"still running {limit} s after it should have exited") from None

    def close(self):
        if self not in _children:
            return
        if self.process.poll() is None:
            try:
                os.killpg(self.process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            self.process.wait(timeout=TIMEOUT)
        _children.remove(self)
        self._directory.cleanup()


def kill_all():
    for child in list(_children):
        child.close()


def start(binary, make_env, ready, attempts=3):
    """Run the binary on a fresh port until ready(port); retry in case the port was taken."""
    for _ in range(attempts):
        port = free_port()
        child = Child(binary, make_env(port), port)
        answered = wait_until(
            lambda: child.process.poll() is not None or ready(port), STARTUP_TIMEOUT
        )
        status = child.process.poll()
        if answered and status is None:
            return child
        tail = child.output()[-3000:].decode(errors="replace")
        child.close()
        if status is None:
            break  # It hangs, which another port would not cure.
    raise AssertionError(f"not ready (exit status {status}); output ends:\n{tail}")


class Reply:
    """An HTTP/1.1 response read piece by piece.

    `complete` is true only if the framing says that the whole body arrived.
    """

    def __init__(self, sock, method="GET"):
        self.sock = sock
        self.method = method
        self.status = None
        self.headers = []
        self.body = b""
        self.complete = False
        self._buffer = bytearray()
        self._done = False
        self._reset = False
        self._framing = "close"
        self._remaining = 0

    def _fill(self):
        try:
            data = self.sock.recv(65536)
        except ConnectionError:
            self._reset = True
            return False
        self._buffer += data
        return bool(data)

    def _until(self, delimiter):
        while (found := self._buffer.find(delimiter)) < 0:
            if not self._fill():
                return None
        line = bytes(self._buffer[:found])
        del self._buffer[: found + len(delimiter)]
        return line

    def _take(self, count):
        piece = bytes(self._buffer[:count])
        del self._buffer[:count]
        return piece

    def values(self, name):
        return [value for key, value in self.headers if key == name.lower()]

    def read_head(self):
        while True:
            head = self._until(b"\r\n\r\n")
            if head is None:
                raise NoResponse("connection ended without a response")
            lines = head.decode("latin-1").split("\r\n")
            self.status = int(lines[0].split()[1])
            self.headers = [
                (name.lower(), value.strip())
                for name, _, value in (line.partition(":") for line in lines[1:])
            ]
            if self.status >= 200:  # Skips 100 Continue.
                break
        if self.method == "HEAD" or self.status in (204, 304):
            self._framing = "none"
        elif "chunked" in ",".join(self.values("transfer-encoding")).lower():
            self._framing = "chunked"
        elif self.values("content-length"):
            self._framing = "length"
            self._remaining = int(self.values("content-length")[0])
        return self

    def _end(self, complete):
        self._done = True
        self.complete = complete
        return b""

    def next_piece(self):
        """The next bytes of the body, or b"" at its end, whether whole or cut short."""
        if self._done:
            return b""
        if self._framing == "none":
            return self._end(True)
        if self._framing == "length":
            if not self._remaining:
                return self._end(True)
            if not self._buffer and not self._fill():
                return self._end(False)
            piece = self._take(self._remaining)
            self._remaining -= len(piece)
            return piece
        if self._framing == "close":
            if not self._buffer and not self._fill():
                return self._end(not self._reset)
            return self._take(len(self._buffer))
        line = self._until(b"\r\n")
        if line is None:
            return self._end(False)
        size = int(line.split(b";")[0], 16)
        if not size:
            while trailer := self._until(b"\r\n"):
                pass
            return self._end(trailer is not None)
        while len(self._buffer) < size + 2:
            if not self._fill():
                piece = self._take(size)
                self._end(False)
                return piece
        piece = self._take(size)
        self._take(2)
        return piece

    def read_at_least(self, count):
        data = b""
        while len(data) < count and (piece := self.next_piece()):
            data += piece
        return data

    def read_body(self):
        return b"".join(iter(self.next_piece, b""))

    def finish(self):
        self.read_head()
        self.body = self.read_body()
        return self

    @property
    def json(self):
        return json.loads(self.body)


def connect(port, timeout=TIMEOUT):
    return socket.create_connection(("127.0.0.1", port), timeout=timeout)


def reset(sock):
    """Close with a TCP reset, as a vanished client would."""
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
    sock.close()


def head_bytes(port, method, target, headers=(), length=None, close=True):
    names = {name.lower() for name, _ in headers}
    lines = [f"{method} {target} HTTP/1.1"]
    if "host" not in names:
        lines.append(f"Host: 127.0.0.1:{port}")
    lines += [f"{name}: {value}" for name, value in headers]
    if length is not None:
        lines.append(f"Content-Length: {length}")
    if close and "connection" not in names:
        lines.append("Connection: close")
    return ("\r\n".join(lines) + "\r\n\r\n").encode("latin-1")


def _send(sock, head, body):
    try:
        if len(body) < MIB:
            sock.sendall(head + body)
        else:
            sock.sendall(head)
            sock.sendall(body)
    except ConnectionError:
        pass  # An early answer may close the upload side; the response tells.


def open_request(port, method, target, headers=(), body=None, timeout=TIMEOUT, close=True):
    """Send a request; return the socket and the not yet read reply."""
    sock = connect(port, timeout)
    length = None if body is None else len(body)
    _send(sock, head_bytes(port, method, target, headers, length, close), body or b"")
    return sock, Reply(sock, method)


def request(port, method, target, headers=(), body=None, timeout=TIMEOUT):
    sock, reply = open_request(port, method, target, headers, body, timeout)
    with sock:
        return reply.finish()


def raw_request(port, data, method="POST", timeout=TIMEOUT):
    with connect(port, timeout) as sock:
        _send(sock, data, b"")
        return Reply(sock, method).finish()


def _push(sock, data):
    """Send data until the server begins to answer. False means: stop sending."""
    view = memoryview(data)
    while view:
        readable, writable, _ = select.select([sock], [sock], [], BIG_TIMEOUT)
        if readable:
            return False
        if not writable:
            raise TimeoutError("upload stalled")
        try:
            view = view[sock.send(view) :]
        except ConnectionError:
            return False
    return True


def offer(port, head, parts, patience=0.5):
    """Send a head, allow an answer before any body, else send the parts until one comes."""
    with connect(port, BIG_TIMEOUT) as sock:
        sock.sendall(head)
        if not select.select([sock], [], [], patience)[0]:
            for part in parts:
                if not _push(sock, part):
                    break
        return Reply(sock, "POST").finish()


def still_admits(port, target):
    try:
        return request(port, "GET", target, timeout=2).status == 200
    except (OSError, NoResponse):
        return False


def listeners(pid):
    """(address, port) of every listening TCP socket that the process holds (Linux)."""
    inodes = set()
    for descriptor in os.listdir(f"/proc/{pid}/fd"):
        try:
            target = os.readlink(f"/proc/{pid}/fd/{descriptor}")
        except OSError:
            continue
        if target.startswith("socket:["):
            inodes.add(target[8:-1])
    found = set()
    for table in ("tcp", "tcp6"):
        try:
            with open(f"/proc/net/{table}") as rows:
                lines = rows.readlines()[1:]
        except FileNotFoundError:
            continue
        for fields in map(str.split, lines):
            if fields[3] == "0A" and fields[9] in inodes:
                address, port = fields[1].split(":")
                # The kernel prints each 32-bit word of the address little-endian here.
                raw = b"".join(
                    bytes.fromhex(address[i : i + 8])[::-1] for i in range(0, len(address), 8)
                )
                found.add((ipaddress.ip_address(raw), int(port, 16)))
    return found


def is_loopback(address):
    return (getattr(address, "ipv4_mapped", None) or address).is_loopback


def subprocesses(pid):
    found = []
    for task in os.listdir(f"/proc/{pid}/task"):
        try:
            with open(f"/proc/{pid}/task/{task}/children") as children:
                found += children.read().split()
        except OSError:
            pass
    return found
