"""Router contracts (acceptance rows 1-3, 8-10), against two scripted loopback upstreams."""

import json
import os
import select
import socket
import sys
import threading
import unittest

import harness
from harness import BIG_TIMEOUT, MIB, TIMEOUT, NoResponse, request, wait_until

CAP = 128 * MIB
CHAT = "/v1/chat/completions"
MODELS = {
    "object": "list",
    "data": [
        {"id": "dmvm-flash", "object": "model", "owned_by": "local"},
        {"id": "dmvm-nano", "object": "model", "owned_by": "local"},
    ],
}
HOP_BY_HOP = (
    "keep-alive",
    "proxy-authenticate",
    "proxy-authorization",
    "proxy-connection",
    "te",
    "trailer",
    "upgrade",
)


def body_for(model, **fields):
    return json.dumps({"model": model, **fields}).encode()


class Exchange:
    """One request as an upstream received it, and the means to answer it."""

    def __init__(self, sock, method, target, headers, body):
        self.sock = sock
        self.method = method
        self.target = target
        self.headers = headers
        self.body = body

    def values(self, name):
        return [value for key, value in self.headers if key == name.lower()]

    def send(self, data):
        self.sock.sendall(data)

    def head(self, status="200 OK", headers=()):
        lines = [f"HTTP/1.1 {status}"] + [f"{name}: {value}" for name, value in headers]
        self.send(("\r\n".join(lines) + "\r\n\r\n").encode("latin-1"))

    def reply(self, status="200 OK", headers=(), body=b""):
        self.head(status, [*headers, ("Content-Length", len(body))])
        if self.method != "HEAD":
            self.send(body)

    def stream(self, headers=(("Content-Type", "text/event-stream"),)):
        self.head(headers=[*headers, ("Transfer-Encoding", "chunked")])

    def chunk(self, data):
        self.send(b"%x\r\n%s\r\n" % (len(data), data))

    def end_stream(self):
        self.send(b"0\r\n\r\n")

    def peer_closed(self, timeout=8):
        self.sock.settimeout(timeout)
        try:
            while self.sock.recv(65536):
                pass
        except socket.timeout:
            return False
        except OSError:
            pass
        return True


class Upstream:
    """A scripted HTTP server. A handler returns False to close its connection."""

    def __init__(self, name):
        self.name = name
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(64)
        self.port = self.listener.getsockname()[1]
        self.sockets = set()
        self.reset()
        threading.Thread(target=self._accept, daemon=True).start()

    def reset(self):
        self.received = []
        self.failures = []
        self.handler = None

    def _accept(self):
        while True:
            try:
                sock, _ = self.listener.accept()
            except OSError:
                return
            self.sockets.add(sock)
            threading.Thread(target=self._serve, args=(sock,), daemon=True).start()

    def _serve(self, sock):
        buffer = bytearray()
        try:
            while exchange := self._read(sock, buffer):
                self.received.append(exchange)
                if (self.handler or self._default)(exchange) is False:
                    return
        except OSError:
            pass  # The router or a finished test closed the connection.
        except Exception as error:  # A fault of the test itself must not pass silently.
            self.failures.append(repr(error))
        finally:
            self.sockets.discard(sock)
            sock.close()

    def _default(self, exchange):
        exchange.reply(
            headers=[("Content-Type", "application/json")],
            body=json.dumps({"upstream": self.name}).encode(),
        )

    def _read(self, sock, buffer):
        sock.settimeout(None)  # A pooled connection may idle; close() wakes it.

        def fill():
            data = sock.recv(MIB)
            buffer.extend(data)
            sock.settimeout(BIG_TIMEOUT)
            return bool(data)

        def line(delimiter=b"\r\n"):
            while (found := buffer.find(delimiter)) < 0:
                if not fill():
                    raise ConnectionError("request cut short")
            data = bytes(buffer[:found])
            del buffer[: found + len(delimiter)]
            return data

        def exactly(count):
            while len(buffer) < count:
                if not fill():
                    raise ConnectionError("request cut short")
            data = bytes(buffer[:count])
            del buffer[:count]
            return data

        if not buffer and not fill():
            return None
        first, *rest = line(b"\r\n\r\n").decode("latin-1").split("\r\n")
        method, target, _ = first.split(" ", 2)
        headers = [
            (name.lower(), value.strip())
            for name, _, value in (item.partition(":") for item in rest)
        ]
        exchange = Exchange(sock, method, target, headers, b"")
        if exchange.values("expect"):
            sock.sendall(b"HTTP/1.1 100 Continue\r\n\r\n")
        if "chunked" in ",".join(exchange.values("transfer-encoding")):
            body = bytearray()
            while size := int(line().split(b";")[0], 16):
                body += exactly(size)
                exactly(2)
            while line():
                pass
            exchange.body = bytes(body)
        elif exchange.values("content-length"):
            exchange.body = exactly(int(exchange.values("content-length")[0]))
        sock.settimeout(BIG_TIMEOUT)
        return exchange

    def close(self):
        for sock in [self.listener, *self.sockets]:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        self.listener.close()


def start_router(flash_port, nano_port):
    def environment(port):
        env = harness.base_environment()
        env.update(
            VELORIDE_ROUTER_PORT=str(port),
            VELORIDE_FLASH_PORT=str(flash_port),
            VELORIDE_NANO_PORT=str(nano_port),
        )
        # Loopback upstreams are reached directly, whatever the environment says of proxies.
        for name in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY"):
            env[name] = env[name.lower()] = "http://127.0.0.1:9"
        return env

    def ready(port):
        try:
            return request(port, "GET", "/v1/models", timeout=2).status == 200
        except (OSError, NoResponse):
            return False

    return harness.start(harness.BINARIES["router"], environment, ready)


class RouterCase(unittest.TestCase):
    """One router and its two upstreams for the tests of a class."""

    @classmethod
    def setUpClass(cls):
        cls.flash, cls.nano = Upstream("flash"), Upstream("nano")
        cls.addClassCleanup(cls.flash.close)
        cls.addClassCleanup(cls.nano.close)
        cls.router = start_router(cls.flash.port, cls.nano.port)
        cls.addClassCleanup(cls.router.close)
        cls.port = cls.router.port

    def setUp(self):
        self.flash.reset()
        self.nano.reset()

    def tearDown(self):
        self.assertIsNone(self.router.process.poll(), "the router died")
        self.assertEqual(self.flash.failures + self.nano.failures, [])

    def gate(self):
        event = threading.Event()
        self.addCleanup(event.set)
        return event

    def open(self, *args, **kwargs):
        sock, reply = harness.open_request(self.port, *args, **kwargs)
        self.addCleanup(sock.close)
        return sock, reply

    def post(self, body, target=CHAT, **kwargs):
        return request(self.port, "POST", target, body=body, **kwargs)

    def only(self, upstream):
        """The single request that reached this upstream, with none at the other one."""
        other = self.nano if upstream is self.flash else self.flash
        self.assertEqual((len(upstream.received), len(other.received)), (1, 0), upstream.name)
        return upstream.received.pop()

    def assert_nothing_forwarded(self):
        self.assertEqual((len(self.flash.received), len(self.nano.received)), (0, 0))


class Routing(RouterCase):
    """Row 1."""

    def test_model_list_is_answered_locally(self):
        reply = request(self.port, "GET", "/v1/models")
        self.assertEqual(reply.status, 200)
        self.assertTrue(reply.values("content-type")[0].startswith("application/json"))
        self.assertEqual(reply.json, MODELS)
        self.assert_nothing_forwarded()

    def test_query_variants_and_other_methods_go_to_flash(self):
        nano = body_for("dmvm-nano")
        for method, target, body in (
            ("GET", "/v1/models?limit=1", None),
            ("GET", "/v1/models?", None),
            ("GET", "/v1/models/", None),
            ("HEAD", "/v1/models", None),
            ("PUT", "/v1/models", nano),
            ("DELETE", "/v1/chat/completions?x=%2F", nano),
            ("PATCH", "/anything", b"\x00\xff not JSON"),
            ("OPTIONS", CHAT, None),
        ):
            with self.subTest(method=method, target=target):
                self.flash.reset()
                self.assertEqual(request(self.port, method, target, body=body).status, 200)
                got = self.only(self.flash)
                self.assertEqual((got.method, got.target, got.body), (method, target, body or b""))

    def test_post_follows_the_model_and_keeps_bytes_path_and_query(self):
        template = (
            '{ "tools":[{"type":"function","function":{"name":"f","parameters":{}}}],\n'
            '\t"model" : "%s", "stream":false,"messages":[{"role":"user","content":[\n'
            '{"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}},\n'
            '{"type":"text","text":"안녕 \\u00e9 \\/"}]}] }  \n'
        )
        targets = (
            CHAT + "?a=1&a=2&b=%2F%20+c&d=",
            "/v1/models",
            "/v1//x/./y/../z%2e?q=?",
        )
        for model, upstream in (("dmvm-flash", self.flash), ("dmvm-nano", self.nano)):
            for target in targets:
                with self.subTest(model=model, target=target):
                    body = (template % model).encode()
                    reply = self.post(body, target)
                    self.assertEqual((reply.status, reply.json), (200, {"upstream": upstream.name}))
                    got = self.only(upstream)
                    self.assertEqual((got.method, got.target, got.body), ("POST", target, body))

    def test_the_last_duplicate_model_wins(self):
        for body, upstream in (
            (b'{"model":"dmvm-flash","model":"dmvm-nano"}', self.nano),
            (b'{"model":"dmvm-nano","model":"dmvm-flash"}', self.flash),
            (b'{"model":"unknown","model":"dmvm-nano"}', self.nano),
            (b'{"model":5,"x":{"model":"dmvm-flash"},"model":"dmvm-nano"}', self.nano),
            (b'{"model":"dmvm-flash","x":{"model":"dmvm-nano"}}', self.flash),
            (b'{"model":"dmvm-flash","mod\\u0065l":"dmvm\\u002dnano"}', self.nano),
        ):
            with self.subTest(body=body):
                self.assertEqual(self.post(body).status, 200)
                self.assertEqual(self.only(upstream).body, body)
        for body in (b'{"model":"dmvm-nano","model":"unknown"}', b'{"model":"dmvm-nano","model":null}'):
            with self.subTest(body=body):
                self.assertEqual(self.post(body).status, 404)
                self.assert_nothing_forwarded()

    def test_unusual_but_valid_json_is_accepted(self):
        deep = 100_000
        for name, extra in {
            "exponent": b'"n":1e400,"m":-1e400',
            "integer": b'"n":' + b"9" * 5000,
            "surrogate value": b'"s":"\\ud800"',
            "surrogate key": b'"\\udc00":1',
            "deep arrays": b'"d":' + b"[" * deep + b"]" * deep,
            "deep objects": b'"d":' + b'{"a":' * deep + b"1" + b"}" * deep,
        }.items():
            with self.subTest(name):
                body = b' \r\n\t{"model":"dmvm-nano",' + extra + b"} \n"
                self.assertEqual(self.post(body).status, 200)
                self.assertTrue(self.only(self.nano).body == body, "body changed")

    def test_malformed_utf8_or_json_bom_and_null_are_400(self):
        valid = body_for("dmvm-nano")
        for name, body in {
            "empty": b"",
            "open": b"{",
            "unclosed": valid[:-1],
            "trailing data": valid + b"x",
            "trailing comma": b'{"model":"dmvm-nano",}',
            "NaN": b'{"model":"dmvm-nano","n":NaN}',
            "Infinity": b'{"model":"dmvm-nano","n":Infinity}',
            "bad escape": b'{"s":"\\x41","model":"dmvm-nano"}',
            "control character": b'{"model":"dmvm-nano","s":"\x01"}',
            "unbalanced deep": b"[" * 100_000,
            "BOM": b"\xef\xbb\xbf" + valid,
            "invalid byte": b'{"model":"dmvm-nano","s":"\xff"}',
            "overlong": b'{"model":"dmvm-nano","s":"\xc0\xaf"}',
            "encoded surrogate": b'{"model":"dmvm-nano","s":"\xed\xa0\x80"}',
            "UTF-16": valid.decode().encode("utf-16"),
            "null": b"null",
            "spaced null": b" null\n",
        }.items():
            with self.subTest(name):
                self.assertEqual(self.post(body).status, 400)
                self.assert_nothing_forwarded()

    def test_missing_or_unknown_model_is_404(self):
        for body in (
            b"{}",
            b"[]",
            b"1",
            b"true",
            b'"dmvm-nano"',
            b'[{"model":"dmvm-nano"}]',
            b'{"Model":"dmvm-nano"}',
            b'{"x":{"model":"dmvm-nano"}}',
            b'{"model":1}',
            b'{"model":["dmvm-nano"]}',
            b'{"model":"DMVM-NANO"}',
            b'{"model":"dmvm-nano "}',
            b'{"model":"PRIVATE-MODEL-MARKER"}',
        ):
            with self.subTest(body=body):
                reply = self.post(body)
                self.assertEqual(reply.status, 404)
                self.assertNotIn(b"PRIVATE-MODEL-MARKER", reply.body)
                self.assert_nothing_forwarded()


class LargeBodies(RouterCase):
    """Row 1: the cap and large payloads in both directions."""

    PREFIX = b'{"model":"dmvm-nano","pad":"'

    def sized(self, size):
        return self.PREFIX + b"a" * (size - len(self.PREFIX) - 2) + b'"}'

    def test_16_mib_passes_intact_both_ways(self):
        body = self.sized(16 * MIB)
        answer = os.urandom(MIB) * 16
        self.nano.handler = lambda got: got.reply(body=answer)
        reply = self.post(body, timeout=BIG_TIMEOUT)
        self.assertEqual(reply.status, 200)
        self.assertTrue(self.only(self.nano).body == body, "request body changed")
        self.assertTrue(reply.complete and reply.body == answer, "response body changed")

    def test_exactly_128_mib_is_accepted(self):
        body = self.sized(CAP)
        self.assertEqual(self.post(body, timeout=BIG_TIMEOUT).status, 200)
        self.assertTrue(self.only(self.nano).body == body, "request body changed")

    def parts(self):
        """CAP + 1 bytes of a JSON body."""
        yield self.PREFIX
        block = b"a" * MIB
        remaining = CAP + 1 - len(self.PREFIX)
        while remaining:
            yield block[:remaining]
            remaining -= min(remaining, MIB)

    def assert_rejected_as_too_large(self, reply):
        self.assertEqual(reply.status, 413)
        self.assert_nothing_forwarded()
        self.assertEqual(self.post(body_for("dmvm-nano")).status, 200)

    def test_declared_length_above_the_cap_is_413(self):
        head = harness.head_bytes(self.port, "POST", CHAT, length=CAP + 1)
        self.assert_rejected_as_too_large(harness.offer(self.port, head, self.parts()))

    def test_chunked_body_above_the_cap_is_413(self):
        def chunks():
            for part in self.parts():
                yield b"%x\r\n%s\r\n" % (len(part), part)
            yield b"0\r\n\r\n"

        head = harness.head_bytes(self.port, "POST", CHAT, [("Transfer-Encoding", "chunked")])
        self.assert_rejected_as_too_large(harness.offer(self.port, head, chunks()))


class Forwarding(RouterCase):
    """Row 2."""

    def assert_one_framing(self, got):
        lengths = got.values("content-length")
        codings = got.values("transfer-encoding")
        self.assertFalse(lengths and codings, "both framings reached the upstream")
        self.assertLessEqual(len(lengths), 1)
        if lengths:
            self.assertEqual(int(lengths[0]), len(got.body))

    def test_request_keeps_end_to_end_headers_and_consumes_hop_headers(self):
        kept = [
            ("Authorization", "Bearer synthetic-credential"),
            ("Cookie", "a=b; c=d"),
            ("User-Agent", "contract/1"),
            ("Accept", "text/event-stream"),
            ("Content-Type", "application/json; charset=utf-8"),
            ("X-Private-End", "kept value"),
        ]
        sent = [
            ("Host", "gateway.example.test:10100"),
            *kept,
            ("X-Multi", "one"),
            ("X-Multi", "two"),
            ("Connection", "close, X-Hop-One"),
            ("Connection", "x-hop-two, Upgrade"),
            ("X-Hop-One", "1"),
            ("X-HOP-TWO", "2"),
            ("Keep-Alive", "timeout=5"),
            ("Proxy-Authenticate", "Basic"),
            ("Proxy-Authorization", "Basic c3ludGhldGlj"),
            ("Proxy-Connection", "keep-alive"),
            ("TE", "trailers"),
            ("Trailer", "X-Checksum"),
            ("Upgrade", "synthetic/1"),
        ]
        for method, body in (("POST", body_for("dmvm-flash", tools=[{}])), ("GET", None)):
            with self.subTest(method):
                reply = request(self.port, method, "/v1/h", headers=sent, body=body)
                self.assertEqual(reply.status, 200)
                got = self.only(self.flash)
                self.assertEqual(got.values("host"), [f"127.0.0.1:{self.flash.port}"])
                for name, value in kept:
                    self.assertEqual(got.values(name), [value], name)
                multi = ",".join(got.values("x-multi")).split(",")
                self.assertEqual([value.strip() for value in multi], ["one", "two"])
                for name in (*HOP_BY_HOP, "x-hop-one", "x-hop-two"):
                    self.assertEqual(got.values(name), [], name)
                tokens = ",".join(got.values("connection")).lower().split(",")
                self.assertLessEqual({t.strip() for t in tokens}, {"", "close", "keep-alive"})
                self.assert_one_framing(got)
                self.assertEqual(got.body, body or b"")

    def test_chunked_upload_arrives_as_the_same_bytes(self):
        body = body_for("dmvm-nano", messages=["x" * 5000])
        data = harness.head_bytes(self.port, "POST", CHAT, [("Transfer-Encoding", "chunked")])
        for start in range(0, len(body), 997):
            part = body[start : start + 997]
            data += b"%x;ext=1\r\n%s\r\n" % (len(part), part)
        data += b"0\r\nX-Request-Trailer: dropped\r\n\r\n"
        self.assertEqual(harness.raw_request(self.port, data).status, 200)
        got = self.only(self.nano)
        self.assertEqual(got.body, body)
        self.assert_one_framing(got)
        self.assertEqual(got.values("x-request-trailer"), [])

    def test_expect_continue_upload_completes(self):
        body = body_for("dmvm-nano")
        with harness.connect(self.port) as sock:
            headers = [("Expect", "100-continue")]
            sock.sendall(harness.head_bytes(self.port, "POST", CHAT, headers, len(body)))
            select.select([sock], [], [], 1)
            sock.sendall(body)
            self.assertEqual(harness.Reply(sock, "POST").finish().status, 200)
        self.assertEqual(self.only(self.nano).body, body)

    def test_ambiguous_framing_never_reaches_an_upstream(self):
        body = body_for("dmvm-nano")
        conflicting = harness.head_bytes(
            self.port, "POST", CHAT, [("Content-Length", 5), ("Content-Length", len(body))]
        )
        try:
            status = harness.raw_request(self.port, conflicting + body).status
            self.assertIn(status // 100, (4,))
        except (NoResponse, ConnectionError):
            pass
        self.assert_nothing_forwarded()
        both = harness.head_bytes(
            self.port, "POST", CHAT, [("Content-Length", 3), ("Transfer-Encoding", "chunked")]
        )
        both += b"%x\r\n%s\r\n0\r\n\r\n" % (len(body), body)
        try:
            harness.raw_request(self.port, both)
        except (NoResponse, ConnectionError):
            pass
        for got in self.nano.received:
            self.assert_one_framing(got)
            self.assertEqual(got.body, body)
        self.assertEqual(self.flash.received, [])

    def test_response_keeps_status_and_headers_and_consumes_hop_headers(self):
        payload = b"\x1f\x8b" + os.urandom(2000)  # Passed on, never decoded.
        kept = {
            "content-type": ["application/json"],
            "content-encoding": ["gzip"],
            "retry-after": ["7"],
            "set-cookie": ["a=1; Path=/", "b=2"],
            "x-private-end": ["kept value"],
        }
        headers = [(name, value) for name, values in kept.items() for value in values]
        headers += [
            ("Connection", "X-Up-Hop, keep-alive"),
            ("X-Up-Hop", "1"),
            ("Keep-Alive", "timeout=9"),
            ("Proxy-Authenticate", "Basic"),
            ("Proxy-Authorization", "Basic eA=="),
            ("Proxy-Connection", "keep-alive"),
            ("TE", "trailers"),
            ("Trailer", "X-Sum"),
            ("Upgrade", "synthetic/1"),
        ]
        self.flash.handler = lambda got: got.reply("429 Too Many Requests", headers, payload)
        reply = self.post(body_for("dmvm-flash"))
        self.assertEqual(reply.status, 429)
        for name, values in kept.items():
            self.assertEqual(reply.values(name), values, name)
        for name in (*HOP_BY_HOP, "x-up-hop"):
            self.assertEqual(reply.values(name), [], name)
        tokens = ",".join(reply.values("connection")).lower().split(",")
        self.assertLessEqual({t.strip() for t in tokens}, {"", "close", "keep-alive"})
        self.assertTrue(reply.complete)
        self.assertEqual(reply.body, payload)
        self.only(self.flash)  # No retry.

    def test_every_status_passes_through_and_redirects_are_not_followed(self):
        for status, headers, body in (
            (201, [], b"created"),
            (302, [("Location", "/elsewhere")], b""),
            (401, [("WWW-Authenticate", "Bearer")], b"no"),
            (500, [], b"upstream error text"),
            (503, [], b"busy"),
        ):
            with self.subTest(status):
                self.nano.handler = lambda got: got.reply(f"{status} Synthetic", headers, body)
                reply = self.post(body_for("dmvm-nano"))
                self.assertEqual((reply.status, reply.body), (status, body))
                for name, value in headers:
                    self.assertEqual(reply.values(name), [value])
                self.only(self.nano)
        for status in (204, 304):
            with self.subTest(status):
                self.flash.handler = lambda got: got.head(f"{status} Synthetic", [("ETag", '"e"')])
                reply = request(self.port, "GET", "/v1/empty")
                self.assertEqual((reply.status, reply.values("etag")), (status, ['"e"']))

    def test_head_keeps_the_declared_length(self):
        self.flash.handler = lambda got: got.reply(body=b"12345")
        reply = request(self.port, "HEAD", "/v1/models")
        self.assertEqual((reply.status, reply.values("content-length")), (200, ["5"]))

    def test_close_delimited_response_arrives_whole(self):
        def handler(got):
            got.head(headers=[("Connection", "close")])
            got.send(b"all of it" * 10000)
            return False

        self.flash.handler = handler
        reply = request(self.port, "GET", "/v1/close")
        self.assertTrue(reply.complete)
        self.assertEqual(reply.body, b"all of it" * 10000)


class Streaming(RouterCase):
    """Rows 2 and 3."""

    FIRST = b'data: {"n":1}\n\n'
    REST = b': comment\r\nevent: tool\r\ndata: {"n":2}\r\n\r\ndata: [DONE]\n\n'

    def held_stream(self, gate):
        def handler(got):
            got.stream([("Content-Type", "text/event-stream"), ("Cache-Control", "no-cache")])
            got.chunk(self.FIRST)
            gate.wait(8)
            got.chunk(self.REST)
            got.end_stream()

        return handler

    def test_first_event_arrives_while_the_upstream_is_still_streaming(self):
        for method, body in (("POST", body_for("dmvm-flash", stream=True)), ("GET", None)):
            with self.subTest(method):
                gate = self.gate()
                self.flash.handler = self.held_stream(gate)
                sock, reply = self.open(method, "/v1/s", body=body, timeout=5)
                reply.read_head()
                self.assertEqual(reply.values("content-type"), ["text/event-stream"])
                self.assertEqual(reply.values("cache-control"), ["no-cache"])
                self.assertEqual(reply.read_at_least(len(self.FIRST)), self.FIRST)
                gate.set()
                self.assertEqual(reply.read_body(), self.REST)
                self.assertTrue(reply.complete)

    def test_a_held_stream_does_not_delay_other_requests(self):
        gate = self.gate()
        self.flash.handler = self.held_stream(gate)
        sock, reply = self.open("POST", CHAT, body=body_for("dmvm-flash"))
        reply.read_head()
        reply.read_at_least(len(self.FIRST))
        self.assertEqual(self.post(body_for("dmvm-nano"), timeout=5).status, 200)
        gate.set()
        self.assertEqual(reply.read_body(), self.REST)

    def test_client_disconnect_cancels_upstream_work(self):
        for streaming in (False, True):
            for method, body in (("POST", body_for("dmvm-flash")), ("GET", None)):
                with self.subTest(method=method, streaming=streaming):
                    started, closed = threading.Event(), []

                    def handler(got):
                        if streaming:
                            got.stream()
                            got.chunk(self.FIRST)
                        started.set()
                        closed.append(got.peer_closed())
                        return False

                    self.flash.handler = handler
                    # Kept alive, as the real clients do.
                    sock, reply = self.open(method, "/v1/c", body=body, close=False)
                    self.assertTrue(started.wait(TIMEOUT))
                    if streaming:
                        reply.read_head()
                        reply.read_at_least(len(self.FIRST))
                    sock.close()
                    self.assertTrue(wait_until(lambda: closed, 10))
                    self.assertEqual(closed, [True], "upstream connection stayed open")

    def test_a_stream_that_fails_midway_stays_visibly_incomplete(self):
        def closes(got):
            pass

        def cut_inside_a_chunk(got):
            got.send(b"100\r\ndata: partial")

        def resets(got):
            harness.reset(got.sock)

        def short_of_its_length(got):
            pass

        for failure in (closes, cut_inside_a_chunk, resets, short_of_its_length):
            with self.subTest(failure.__name__):
                gate = self.gate()

                def handler(got):
                    if failure is short_of_its_length:
                        got.head(headers=[("Content-Length", 1000)])
                        got.send(self.FIRST)
                    else:
                        got.stream()
                        got.chunk(self.FIRST)
                    gate.wait(8)
                    failure(got)
                    return False

                self.flash.handler = handler
                sock, reply = self.open("POST", CHAT, body=body_for("dmvm-flash"))
                reply.read_head()
                self.assertEqual(reply.read_at_least(len(self.FIRST)), self.FIRST)
                gate.set()
                reply.read_body()
                self.assertFalse(reply.complete, "a truncated stream looked whole")


class Failures(RouterCase):
    """Row 3."""

    def test_unavailable_upstream_is_an_empty_502(self):
        held, port = harness.dead_port()
        self.addCleanup(held.close)
        router = start_router(port, port)
        self.addCleanup(router.close)
        for method, body in (
            ("POST", body_for("dmvm-flash")),
            ("POST", body_for("dmvm-nano", pad="x" * MIB)),
            ("GET", None),
        ):
            with self.subTest(method=method, size=len(body or b"")):
                reply = request(router.port, method, "/v1/x", body=body)
                self.assertEqual((reply.status, reply.body, reply.complete), (502, b"", True))
        self.assertEqual(request(router.port, "GET", "/v1/models").json, MODELS)

    def test_upstream_that_closes_without_answering_is_an_empty_502(self):
        self.nano.handler = lambda got: False
        reply = self.post(body_for("dmvm-nano"))
        self.assertEqual((reply.status, reply.body), (502, b""))


class SafetyAndPrivacy(RouterCase):
    """Rows 8 and 9."""

    @unittest.skipUnless(sys.platform == "linux", "needs /proc")
    def test_listens_only_on_its_loopback_port_and_starts_no_processes(self):
        found = harness.listeners(self.router.process.pid)
        self.assertEqual({port for _, port in found}, {self.port})
        self.assertTrue(all(harness.is_loopback(address) for address, _ in found), found)
        self.assertEqual(harness.subprocesses(self.router.process.pid), [])

    def test_malformed_input_and_repeated_disconnects_are_survived(self):
        partial_upload = harness.head_bytes(self.port, "POST", CHAT, length=10000) + b'{"model":'
        inputs = (
            b"",
            b"POST /v1/chat/completions HT",
            b"\x16\x03\x01\x00garbage\r\n\r\n",
            b"GET /v1/models HTTP/9.9\r\n\r\n",
            partial_upload,
            harness.head_bytes(self.port, "POST", CHAT, [("Transfer-Encoding", "chunked")])
            + b"zz\r\n",
            harness.head_bytes(self.port, "POST", CHAT, [("Content-Length", "-1")]),
            harness.head_bytes(self.port, "GET", "/", [("X-Big", "a" * MIB)]),
        )
        for attempt in range(5):
            for data in inputs:
                sock = harness.connect(self.port)
                try:
                    sock.sendall(data)
                except OSError:
                    pass  # Refusing an oversized head early is fine.
                if attempt % 2:
                    harness.reset(sock)
                else:
                    sock.close()
        self.assertEqual(request(self.port, "GET", "/v1/models").json, MODELS)
        self.flash.reset()
        self.nano.reset()
        self.assertEqual(self.post(body_for("dmvm-nano")).status, 200)

    def test_nothing_private_is_logged_or_echoed(self):
        marker = "PRIVMARK" + os.urandom(8).hex()
        flash = Upstream("flash")
        self.addCleanup(flash.close)
        held, dead = harness.dead_port()
        self.addCleanup(held.close)
        router = start_router(flash.port, dead)
        self.addCleanup(router.close)
        flash.handler = lambda got: got.reply(headers=[("X-Secret", marker)], body=marker.encode())
        headers = [("Authorization", f"Bearer {marker}"), ("Cookie", f"c={marker}")]
        target = f"/v1/{marker}?key={marker}"

        def send(body):
            return request(router.port, "POST", target, headers=headers, body=body)

        self.assertEqual(send(body_for("dmvm-flash", text=marker)).status, 200)
        for status, body in (
            (400, f'{{"model":"{marker}'.encode()),
            (404, body_for(marker)),
            (502, body_for("dmvm-nano", text=marker)),
        ):
            reply = send(body)
            self.assertEqual(reply.status, status)
            self.assertNotIn(marker.encode(), reply.body)
        broken = harness.head_bytes(router.port, "POST", "/", [("Content-Length", marker)])
        try:
            harness.raw_request(router.port, broken)
        except (NoResponse, ConnectionError):
            pass
        router.terminate()  # Buffered log lines are written out before the check.
        router.wait_exit()
        self.assertNotIn(marker.encode(), router.output())


class Shutdown(unittest.TestCase):
    """Row 10."""

    def setUp(self):
        self.flash = Upstream("flash")
        self.addCleanup(self.flash.close)
        self.router = start_router(self.flash.port, self.flash.port)
        self.addCleanup(self.router.close)
        self.port = self.router.port

    def open(self):
        # Kept alive, so that draining also has to close the connection.
        sock, reply = harness.open_request(
            self.port, "POST", CHAT, body=body_for("dmvm-flash"), close=False
        )
        self.addCleanup(sock.close)
        return reply

    def assert_admission_stops(self):
        stopped = wait_until(lambda: not harness.still_admits(self.port, "/v1/models"), 5)
        self.assertTrue(stopped, "new requests are still served after SIGTERM")

    def assert_exited_cleanly(self):
        self.assertEqual(self.router.wait_exit(), 0)
        self.assertTrue(harness.port_is_free(self.port))

    def test_idle_with_a_kept_alive_connection(self):
        sock, reply = harness.open_request(self.port, "GET", "/v1/models", close=False)
        self.addCleanup(sock.close)
        self.assertEqual(reply.finish().status, 200)
        self.router.terminate()
        self.assert_exited_cleanly()

    def test_an_open_stream_is_drained(self):
        gate = threading.Event()
        self.addCleanup(gate.set)

        def handler(got):
            got.stream()
            got.chunk(b"data: one\n\n")
            gate.wait(15)
            got.chunk(b"data: two\n\n")
            got.end_stream()

        self.flash.handler = handler
        reply = self.open()
        reply.read_head()
        reply.read_at_least(11)
        self.router.terminate()
        self.assert_admission_stops()
        self.assertIsNone(self.router.process.poll(), "exited with a stream still open")
        gate.set()
        self.assertEqual(reply.read_body(), b"data: two\n\n")
        self.assertTrue(reply.complete)
        self.assert_exited_cleanly()

    def test_a_request_awaiting_its_answer_is_drained(self):
        started, gate = threading.Event(), threading.Event()
        self.addCleanup(gate.set)

        def handler(got):
            started.set()
            gate.wait(15)
            got.reply(body=b"late answer")

        self.flash.handler = handler
        reply = self.open()
        self.assertTrue(started.wait(TIMEOUT))
        self.router.terminate()
        self.assert_admission_stops()
        gate.set()
        reply.finish()
        self.assertEqual((reply.status, reply.body, reply.complete), (200, b"late answer", True))
        self.assert_exited_cleanly()

    def test_a_stalled_stream_does_not_block_the_exit(self):
        gate = threading.Event()
        self.addCleanup(gate.set)

        def handler(got):
            got.stream()
            got.chunk(b"data: one\n\n")
            gate.wait(60)
            return False

        self.flash.handler = handler
        reply = self.open()
        reply.read_head()
        reply.read_at_least(11)
        self.router.terminate()
        self.assertGreaterEqual(self.router.wait_exit(), 0, "crashed while shutting down")
        self.assertTrue(harness.port_is_free(self.port))
        reply.read_body()
        self.assertFalse(reply.complete, "a cut stream looked whole")
