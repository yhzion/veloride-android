"""Speech contracts (acceptance rows 4-10), with the fake recognizer in fakes/."""

import base64
import itertools
import json
import math
import os
import struct
import sys
import tempfile
import time
import unittest

import numpy as np
import scipy
from scipy.signal import resample_poly

import harness
from harness import BIG_TIMEOUT, MIB, TIMEOUT, NoResponse, request, wait_until

FAKES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fakes")
CAP = 32 * MIB
LIMIT_SAMPLES = 30 * 16000
MODEL = "faster-whisper-large-v3-turbo"
# The exact keys of a successful /transcribe answer, with their JSON types.
RESPONSE_FIELDS = {
    "ok": bool,
    "model": str,
    "text": str,
    "language": str,
    "language_tag": str,
    "language_probability": float,
    "detected_language": str,
    "fallback_language": bool,
    "passes": int,
    "wait_ms": int,
    "infer_ms": int,
    "latency_ms": int,
    "duration_s": float,
}
HEALTH_FIELDS = {"ok", "stt_model", "loaded_at", "whisper_runtime"}
# Names a host override might go by. Each must be refused or ignored.
HOST_OVERRIDES = (
    "HOST",
    "STT_HOST",
    "VELORIDE_SPEECH_HOST",
    "VELORIDE_STT_HOST",
    "VELODY_STT_HOST",
    "VELODY_WHISPER_HOST",
    "VELODY_SPEECH_HOST",
)


def pcm(samples):
    return np.asarray(samples, dtype="<i2").tobytes()


def wav(data, rate=16000, channels=1, width=2, tag=1, extra=b""):
    block = channels * width
    fmt = struct.pack("<HHIIHH", tag, channels, rate, rate * block, block, width * 8)
    chunks = b"fmt " + struct.pack("<I", len(fmt)) + fmt + extra
    chunks += b"data" + struct.pack("<I", len(data)) + data
    return b"RIFF" + struct.pack("<I", 4 + len(chunks)) + b"WAVE" + chunks


def encoded(data):
    return base64.b64encode(data).decode()


def noise(count, seed=1, peak=8000):
    return np.random.default_rng(seed).integers(-peak, peak, count, dtype=np.int16)


def clip(code=50, count=8000):
    """Base64 WAV whose first sample picks the fake's scenario."""
    samples = noise(count)
    samples[0] = code
    return encoded(wav(pcm(samples)))


def payload(code=50, **fields):
    return {"audio_wav_b64": clip(code), **fields}


def as_floats(samples):
    return np.asarray(samples, dtype=np.float32) / np.float32(32768)


def healthy(port):
    try:
        reply = request(port, "GET", "/health", timeout=2)
        return reply.status == 200 and reply.json.get("ok") is True
    except (OSError, NoResponse, ValueError):
        return False


class Speech:
    """A speech binary, its fake model directory and the fake recognizer's records."""

    def __init__(self, plan=None, device="cuda:1", env=None, ready=healthy):
        self._directory = tempfile.TemporaryDirectory()
        self.root = self._directory.name
        model = os.path.join(self.root, "model")
        for name in ("model", "gates", "audio"):
            os.mkdir(os.path.join(self.root, name))
        with open(os.path.join(model, "model.bin"), "wb") as dummy:
            dummy.write(b"not a model")
        self.plan = {"scenarios": {}, **(plan or {})}
        self._write_plan()
        self._codes = itertools.count(1000)
        packages = [os.path.dirname(os.path.dirname(module.__file__)) for module in (np, scipy)]
        inherited = [os.environ["PYTHONPATH"]] if os.environ.get("PYTHONPATH") else []

        def environment(port):
            values = harness.base_environment()
            values.update(
                VELORIDE_SPEECH_PORT=str(port),
                VELODY_WHISPER_DIR=model,
                PYTHONPATH=os.pathsep.join([FAKES, *inherited, *packages]),
                PYTHONDONTWRITEBYTECODE="1",
                VELO_FAKE_DIR=self.root,
            )
            if device:
                values["VELODY_WHISPER_DEVICE"] = device
            values.update(env or {})
            open(os.path.join(self.root, "events.jsonl"), "w").close()
            return values

        self.started = time.time()
        try:
            if ready:
                self.child = harness.start(harness.BINARIES["speech"], environment, ready)
            else:
                port = harness.free_port()
                self.child = harness.Child(harness.BINARIES["speech"], environment(port), port)
        except BaseException:
            self._directory.cleanup()
            raise
        self.port = self.child.port

    def close(self):
        self.child.close()
        self._directory.cleanup()

    def _write_plan(self):
        path = os.path.join(self.root, "plan.json")
        with open(path + ".new", "w", encoding="utf-8") as plan:
            json.dump(self.plan, plan)
        os.replace(path + ".new", path)

    def scenario(self, first=None, ko=None):
        code = next(self._codes)
        self.plan["scenarios"][str(code)] = {"first": first or {}, "ko": ko or {}}
        self._write_plan()
        return code

    def release(self, gate):
        open(os.path.join(self.root, "gates", gate), "w").close()

    def events(self, kind=None):
        with open(os.path.join(self.root, "events.jsonl"), encoding="utf-8") as events:
            rows = [json.loads(line) for line in events if line.endswith("\n")]
        return [row for row in rows if kind is None or row["event"] == kind]

    def calls(self, code=None):
        return [
            row
            for row in self.events("call")
            if not row["warmup"] and (code is None or row["code"] == code)
        ]

    def audio(self, call):
        return np.load(os.path.join(self.root, "audio", f"{call['number']}.npy"))

    def open(self, body, headers=()):
        if isinstance(body, dict):
            body = json.dumps(body).encode()
        return harness.open_request(
            self.port, "POST", "/transcribe", headers, body, timeout=BIG_TIMEOUT
        )

    def post(self, body, headers=()):
        sock, reply = self.open(body, headers)
        with sock:
            return reply.finish()


class SpeechCase(unittest.TestCase):
    """One healthy service for the tests of a class."""

    @classmethod
    def setUpClass(cls):
        cls.speech = Speech()
        cls.addClassCleanup(cls.speech.close)

    def setUp(self):
        self._seen = len(self.speech.calls())

    def tearDown(self):
        self.assertIsNone(self.speech.child.process.poll(), "the speech service died")

    def new_calls(self):
        return self.speech.calls()[self._seen :]

    def ok(self, reply):
        self.assertEqual(reply.status, 200, reply.body[:300])
        data = reply.json
        self.assertEqual(set(data), set(RESPONSE_FIELDS))
        self.assertIs(data["ok"], True)
        self.assertEqual(data["model"], MODEL)
        return data

    def generic_error(self, reply):
        self.assertEqual(reply.status, 500, reply.body[:300])
        data = reply.json
        self.assertEqual(set(data), {"ok", "error"})
        self.assertIs(data["ok"], False)
        self.assertIsInstance(data["error"], str)
        self.assertNotIn("Traceback", data["error"])
        return data["error"]

    def heard(self, body):
        """The audio the model received for this request body, and the response."""
        before = len(self.speech.calls())
        data = self.ok(self.speech.post(body))
        calls = self.speech.calls()[before:]
        self.assertEqual(len(calls), 1)
        return self.speech.audio(calls[0]), data


class Startup(SpeechCase):
    """Row 7: the configured runtime, its warmup and health."""

    def test_configured_runtime_is_loaded_once_with_default_settings(self):
        loads = self.speech.events("load")
        self.assertEqual(len(loads), 1, loads)
        self.assertEqual((loads[0]["device"], loads[0]["compute_type"]), ("cuda:1", "float16"))
        self.assertEqual(loads[0]["cpu_threads"], 16)

    def test_warmup_transcribes_a_second_of_silence_and_consumes_it(self):
        warmups = [row for row in self.speech.events("call") if row["warmup"]]
        self.assertEqual(len(warmups), 1)
        call = warmups[0]
        expected = {
            "samples": 16000,
            "language": "ko",
            "hotwords": None,
            "beam_size": 1,
            "vad_filter": False,
            "condition_on_previous_text": False,
            "without_timestamps": True,
        }
        self.assertEqual({key: call[key] for key in expected}, expected)
        done = [row for row in self.speech.events("done") if row["number"] == call["number"]]
        self.assertEqual([row["consumed"] for row in done], [True])

    def test_health_reports_the_runtime_and_when_it_was_loaded(self):
        first = request(self.speech.port, "GET", "/health")
        self.assertEqual(first.status, 200)
        data = first.json
        self.assertEqual(set(data), HEALTH_FIELDS)
        self.assertIs(data["ok"], True)
        self.assertIsInstance(data["stt_model"], str)
        self.assertTrue(data["stt_model"])
        self.assertIn("cuda", data["whisper_runtime"])
        self.assertIn("float16", data["whisper_runtime"])
        loaded = data["loaded_at"]
        self.assertIs(type(loaded), float)
        self.assertGreaterEqual(loaded, self.speech.started - 1)
        self.assertLessEqual(loaded, time.time() + 1)
        self.ok(self.speech.post(payload()))
        self.assertEqual(request(self.speech.port, "GET", "/health").json, data)


class Http(SpeechCase):
    """Row 4."""

    def test_content_type_is_optional_and_a_forwarded_host_is_accepted(self):
        for headers in (
            [],
            [("Content-Type", "text/plain")],
            [("Host", "speech.example.test:8130")],
        ):
            for private in (True, False):
                with self.subTest(headers=headers, private=private):
                    self.ok(self.speech.post(payload(private=private), headers))

    def test_response_fields_and_types(self):
        data = self.ok(self.speech.post(payload()))
        for name, kind in RESPONSE_FIELDS.items():
            self.assertIs(type(data[name]), kind, name)
        self.assertEqual(data["duration_s"], 0.5)
        self.assertGreaterEqual(data["latency_ms"], 0)

    def test_other_paths_and_query_variants_are_json_404(self):
        for method, target in (
            ("GET", "/"),
            ("GET", "/transcribe"),
            ("GET", "/health?x=1"),
            ("GET", "/health/"),
            ("POST", "/health"),
            ("POST", "/transcribe?x=1"),
            ("POST", "/transcribe/"),
            ("POST", "/v1/models"),
        ):
            with self.subTest(method=method, target=target):
                body = b"{}" if method == "POST" else None
                reply = request(self.speech.port, method, target, body=body)
                self.assertEqual(reply.status, 404)
                self.assertEqual(reply.json, {"ok": False, "error": "not found"})
        self.assertEqual(self.new_calls(), [])

    def test_unsupported_methods_are_refused(self):
        for method in ("PUT", "DELETE", "PATCH", "OPTIONS", "HEAD", "BREW"):
            for target in ("/transcribe", "/health"):
                with self.subTest(method=method, target=target):
                    status = request(self.speech.port, method, target).status
                    self.assertTrue(400 <= status < 500 or status == 501, status)
        self.assertEqual(self.new_calls(), [])

    def test_bad_bodies_are_generic_500(self):
        audio = json.dumps(clip()).encode()
        valid = b'{"audio_wav_b64":' + audio
        for name, body in {
            "invalid UTF-8": b'{"words":"\xff",' + valid[1:] + b"}",
            "invalid JSON": valid,
            "array": b"[]",
            "null": b"null",
            "number": b"1",
            "string": audio,
            "empty object": b"{}",
            "empty audio": b'{"audio_wav_b64":""}',
            "null audio": b'{"audio_wav_b64":null}',
            "numeric audio": b'{"audio_wav_b64":5}',
            "non-ASCII audio": '{"audio_wav_b64":"é"}'.encode(),
            "not a WAV": json.dumps({"audio_wav_b64": encoded(b"synthetic " * 100)}).encode(),
            "NaN": valid + b',"x":NaN}',
            "Infinity": valid + b',"x":Infinity}',
            "-Infinity": valid + b',"x":-Infinity}',
        }.items():
            with self.subTest(name):
                self.generic_error(self.speech.post(body))
        self.assertEqual(self.new_calls(), [])

    def test_missing_chunked_and_zero_length_are_generic_500(self):
        port = self.speech.port
        self.generic_error(request(port, "POST", "/transcribe"))
        self.generic_error(request(port, "POST", "/transcribe", body=b""))
        head = harness.head_bytes(port, "POST", "/transcribe", [("Transfer-Encoding", "chunked")])
        body = json.dumps(payload()).encode()
        chunked = b"%x\r\n%s\r\n0\r\n\r\n" % (len(body), body)
        self.generic_error(harness.offer(port, head, [chunked]))
        self.assertEqual(self.new_calls(), [])

    def sized(self, size):
        prefix = b'{"audio_wav_b64":' + json.dumps(clip()).encode() + b',"pad":"'
        return prefix + b"a" * (size - len(prefix) - 2) + b'"}'

    def test_length_cap_is_32_mib(self):
        self.ok(self.speech.post(self.sized(CAP)))
        head = harness.head_bytes(self.speech.port, "POST", "/transcribe", length=CAP + 1)
        self.generic_error(harness.offer(self.speech.port, head, [self.sized(CAP + 1)]))
        self.assertEqual(len(self.new_calls()), 1)

    def test_a_3_mib_wav_is_within_every_limit(self):
        data = wav(pcm(noise(100 * 16000)))
        self.assertGreater(len(data), 3 * MIB)
        heard, _ = self.heard({"audio_wav_b64": encoded(data)})
        self.assertEqual(len(heard), LIMIT_SAMPLES)

    def test_malformed_framing_is_refused_and_survived(self):
        port = self.speech.port
        for headers in (
            [("Content-Length", "abc")],
            [("Content-Length", "-1")],
            [("Content-Length", "10"), ("Content-Length", "20")],
        ):
            with self.subTest(headers=headers):
                data = harness.head_bytes(port, "POST", "/transcribe", headers)
                try:
                    status = harness.raw_request(port, data).status
                    self.assertTrue(400 <= status <= 500, status)
                except (NoResponse, ConnectionError):
                    pass
        self.assertTrue(healthy(port))
        self.assertEqual(self.new_calls(), [])


class Audio(SpeechCase):
    """Row 5."""

    def assert_samples(self, heard, expected, tolerance=0.0):
        self.assertEqual(len(heard), len(expected))
        error = float(np.max(np.abs(heard.astype(np.float64) - expected.astype(np.float64))))
        self.assertLessEqual(error, tolerance)

    def test_pcm16_mono_samples_are_exact(self):
        samples = noise(8000, peak=32767)
        samples[:4] = [-32768, 32767, 1, -1]
        heard, data = self.heard({"audio_wav_b64": encoded(wav(pcm(samples)))})
        self.assert_samples(heard, as_floats(samples))
        self.assertEqual(data["duration_s"], 0.5)

    def test_channels_are_averaged(self):
        for channels, tolerance in ((2, 0.0), (3, 1e-7)):
            with self.subTest(channels=channels):
                frames = noise(8000 * channels, seed=channels, peak=32767).reshape(-1, channels)
                data = wav(pcm(frames), channels=channels)
                heard, _ = self.heard({"audio_wav_b64": encoded(data)})
                self.assert_samples(heard, as_floats(frames).mean(axis=1), tolerance)

    def test_other_rates_are_resampled_to_16_khz(self):
        for rate, channels, count in (
            (48000, 2, 48000),
            (44100, 1, 44100),
            (32000, 1, 12345),
            (22050, 2, 22050),
            (11025, 1, 11025),
            (8000, 1, 8000),
        ):
            with self.subTest(rate=rate, channels=channels):
                frames = noise(count * channels, seed=rate).reshape(-1, channels)
                mono = as_floats(frames).mean(axis=1)
                divisor = math.gcd(rate, 16000)
                expected = resample_poly(mono, 16000 // divisor, rate // divisor)
                data = wav(pcm(frames), rate=rate, channels=channels)
                heard, response = self.heard({"audio_wav_b64": encoded(data)})
                self.assert_samples(heard, expected, 1e-5)
                self.assertEqual(response["duration_s"], round(len(expected) / 16000, 3))

    def test_a_quarter_second_is_the_minimum(self):
        for rate, count, accepted in (
            (16000, 3999, False),
            (16000, 4000, True),
            (8000, 1999, False),
            (8000, 2000, True),
            (48000, 11997, False),
            (48000, 12000, True),
        ):
            with self.subTest(rate=rate, count=count):
                data = wav(pcm(noise(count)), rate=rate)
                reply = self.speech.post({"audio_wav_b64": encoded(data)})
                self.ok(reply) if accepted else self.generic_error(reply)
        self.assertEqual(len(self.new_calls()), 3)

    def test_audio_is_cut_to_30_seconds(self):
        for count in (LIMIT_SAMPLES, LIMIT_SAMPLES + 1, 31 * 16000):
            with self.subTest(count=count):
                samples = noise(count)
                heard, data = self.heard({"audio_wav_b64": encoded(wav(pcm(samples)))})
                self.assert_samples(heard, as_floats(samples[:LIMIT_SAMPLES]))
                self.assertEqual(data["duration_s"], 30.0)

    def test_silence_is_recognized_like_any_audio(self):
        heard, _ = self.heard({"audio_wav_b64": encoded(wav(bytes(16000)))})
        self.assertEqual(len(heard), 8000)
        self.assertFalse(heard.any())

    def test_base64_is_lenient_about_foreign_characters(self):
        samples = noise(8000)
        text = encoded(wav(pcm(samples)))
        text = " \n".join(text[start : start + 76] for start in range(0, len(text), 76))
        heard, _ = self.heard({"audio_wav_b64": "\t!*" + text + "\r\n"})
        self.assert_samples(heard, as_floats(samples))

    def test_unknown_chunks_are_skipped(self):
        samples = noise(8000)
        extra = b"LIST" + struct.pack("<I", 5) + b"INFOx\x00"
        heard, _ = self.heard({"audio_wav_b64": encoded(wav(pcm(samples), extra=extra))})
        self.assert_samples(heard, as_floats(samples))

    def test_what_is_not_pcm16_wav_is_refused(self):
        data = pcm(noise(8000))
        good = wav(data)
        unpadded = encoded(wav(data[:-2] if len(good) % 3 == 0 else data)).rstrip("=")
        for name, text in {
            "missing padding": unpadded,
            "8 bit": encoded(wav(bytes(8000), width=1)),
            "24 bit": encoded(wav(bytes(24000), width=3)),
            "float": encoded(wav(bytes(32000), width=4, tag=3)),
            "no channels": encoded(wav(data, channels=0)),
            "no rate": encoded(wav(data, rate=0)),
            "cut header": encoded(good[:30]),
            "no data chunk": encoded(good[:36]),
            "not WAVE": encoded(good[:8] + b"AVI " + good[12:]),
        }.items():
            with self.subTest(name):
                self.generic_error(self.speech.post({"audio_wav_b64": text}))
        self.assertEqual(self.new_calls(), [])


class Recognition(SpeechCase):
    """Row 6."""

    def assert_settings(self, calls, hotwords):
        self.assertEqual([call["language"] for call in calls], [None, "ko"][: len(calls)])
        for call in calls:
            expected = {
                "hotwords": hotwords,
                "beam_size": 1,
                "temperature": 0.0,
                "vad_filter": False,
                "condition_on_previous_text": False,
                "without_timestamps": True,
            }
            self.assertEqual({key: call[key] for key in expected}, expected)

    def test_language_decides_whether_a_korean_pass_follows(self):
        for detected, probability, segments, passes in (
            ("ko", 0.5, ["안녕"], 1),
            ("ko", 0.5, [], 1),
            ("ko", 0.99, [], 1),
            ("ko", 0.49, ["안녕"], 2),
            ("ko", 0.49, [], 2),
            ("en", 0.5, ["hello"], 1),
            ("en", 0.99, ["hello"], 1),
            ("en", 0.49, ["hello"], 2),
            ("en", 0.5, [], 2),
            ("en", 0.9, ["  ", ""], 2),
            ("ja", 0.99, ["やあ"], 2),
            ("ja", 0.5, ["x"], 2),
            ("fr", 0.2, [], 2),
            ("", 0.0, ["x"], 2),
        ):
            with self.subTest(detected=detected, probability=probability, segments=segments):
                code = self.speech.scenario(
                    first={"lang": detected, "p": probability, "segments": segments},
                    ko={"lang": "zz", "p": 0.01, "segments": [" 다시 "]},
                )
                data = self.ok(self.speech.post(payload(code, words="hint")))
                calls = self.speech.calls(code)
                self.assertEqual(len(calls), passes)
                self.assert_settings(calls, "hint")
                if passes == 2:
                    np.testing.assert_array_equal(*map(self.speech.audio, calls))
                language = detected if passes == 1 else "ko"
                expected = {
                    "text": " ".join(segments).strip() if passes == 1 else "다시",
                    "language": language,
                    "language_tag": "ko-KR" if language == "ko" else "en-US",
                    "language_probability": probability,
                    "detected_language": detected,
                    "fallback_language": passes == 2,
                    "passes": passes,
                }
                self.assertEqual({key: data[key] for key in expected}, expected)

    def test_an_empty_korean_pass_is_not_retried_again(self):
        code = self.speech.scenario(first={"lang": "de", "segments": ["x"]}, ko={"segments": []})
        data = self.ok(self.speech.post(payload(code)))
        self.assertEqual((data["text"], data["passes"]), ("", 2))
        self.assertEqual(len(self.speech.calls(code)), 2)

    def test_segments_are_stripped_and_space_joined(self):
        for segments, text in (
            (["  first ", "", "\u3000second\u00a0\n", "third  "], "first second third"),
            # As before: only a segment with no text at all is left out of the join.
            (["a", "   ", "b"], "a  b"),
        ):
            with self.subTest(segments=segments):
                code = self.speech.scenario(first={"segments": segments})
                self.assertEqual(self.ok(self.speech.post(payload(code)))["text"], text)

    def test_words_become_hotwords_cut_to_300_characters(self):
        long = "가" * 299 + "\U0001f600" + "나" * 50
        for fields, hotwords in (
            ({}, None),
            ({"words": None}, None),
            ({"words": ""}, None),
            ({"words": "벨로 Joy, synthetic"}, "벨로 Joy, synthetic"),
            ({"words": long}, long[:300]),
        ):
            with self.subTest(length=len(fields.get("words") or "")):
                code = self.speech.scenario(first={"lang": "de"})
                self.ok(self.speech.post(payload(code, **fields)))
                calls = self.speech.calls(code)
                self.assertEqual(len(calls), 2)
                self.assert_settings(calls, hotwords)

    def test_words_of_another_type_are_refused(self):
        for words in (0, 1, 1.5, False, True, [], ["a"], {}):
            with self.subTest(words=words):
                self.generic_error(self.speech.post(payload(words=words)))
        self.assertEqual(self.new_calls(), [])

    def test_the_last_duplicate_key_wins(self):
        audio = json.dumps(clip()).encode()
        body = b'{"audio_wav_b64":"junk","words":"first","audio_wav_b64":%s,"words":"last"}' % audio
        self.ok(self.speech.post(body))
        self.assertEqual(self.new_calls()[-1]["hotwords"], "last")
        self.ok(self.speech.post(b'{"words":5,"audio_wav_b64":%s,"words":"y"}' % audio))
        self.assertEqual(self.new_calls()[-1]["hotwords"], "y")
        self.generic_error(self.speech.post(b'{"words":"x","audio_wav_b64":%s,"words":5}' % audio))


class Jobs(SpeechCase):
    """Row 7: one recognition at a time, whatever happens to a job."""

    def setUp(self):
        super().setUp()
        self.gate = f"gate-{self.id()}"
        self.addCleanup(self.speech.release, self.gate)

    def held(self, **first):
        return self.speech.scenario(first={"gate": self.gate, **first})

    def open(self, code):
        sock, reply = self.speech.open(payload(code))
        self.addCleanup(sock.close)
        return sock, reply

    def wait_for_call(self, code):
        self.assertTrue(wait_until(lambda: self.speech.calls(code)), "recognition never began")

    def test_errors_release_the_recognizer(self):
        for name, scenario in {
            "at the call": {"first": {"raise_at": "call"}},
            "while consuming": {"first": {"raise_at": "iter"}},
            "in the Korean pass": {"first": {"lang": "de"}, "ko": {"raise_at": "iter"}},
        }.items():
            with self.subTest(name):
                code = self.speech.scenario(**scenario)
                reply = self.speech.post(payload(code, words="PRIVATE-HINT"))
                self.generic_error(reply)
                self.assertNotIn(b"PRIVATE-HINT", reply.body)
                self.ok(self.speech.post(payload()))

    def test_jobs_run_one_at_a_time_and_health_still_answers(self):
        first = self.speech.scenario(first={"lang": "de", "gate": self.gate})
        second = self.speech.scenario()
        _, reply_one = self.open(first)
        self.wait_for_call(first)
        _, reply_two = self.open(second)
        for _ in range(3):
            self.assertEqual(request(self.speech.port, "GET", "/health", timeout=2).status, 200)
        time.sleep(1)
        self.assertEqual(self.speech.calls(second), [], "two recognitions at once")
        self.speech.release(self.gate)
        self.assertEqual(self.ok(reply_one.finish())["passes"], 2)
        self.assertGreaterEqual(self.ok(reply_two.finish())["wait_ms"], 200)
        calls = self.new_calls()
        # Both passes of the first job come before the second job.
        self.assertEqual([call["code"] for call in calls], [first, first, second])
        self.assertEqual([call["active"] for call in calls], [1, 1, 1])

    def test_a_disconnected_queued_job_is_not_processed_twice(self):
        running, abandoned, waiting = self.held(), self.speech.scenario(), self.speech.scenario()
        _, reply_one = self.open(running)
        self.wait_for_call(running)
        sock, _ = self.open(abandoned)
        time.sleep(0.5)
        sock.close()
        _, reply_three = self.open(waiting)
        time.sleep(0.2)
        self.speech.release(self.gate)
        self.ok(reply_one.finish())
        self.ok(reply_three.finish())
        self.ok(self.speech.post(payload()))
        self.assertEqual(len(self.speech.calls(running)), 1)
        self.assertLessEqual(len(self.speech.calls(abandoned)), 1)
        self.assertEqual(len(self.speech.calls(waiting)), 1)
        self.assertTrue(all(call["active"] == 1 for call in self.new_calls()))

    def test_disconnect_during_inference_leaves_the_service_usable(self):
        code = self.held()
        sock, _ = self.open(code)
        self.wait_for_call(code)
        sock.close()
        self.speech.release(self.gate)
        self.ok(self.speech.post(payload()))
        self.assertEqual(len(self.speech.calls(code)), 1)
        self.assertTrue(all(call["active"] == 1 for call in self.new_calls()))


class Safety(SpeechCase):
    """Rows 7 and 9."""

    @unittest.skipUnless(sys.platform == "linux", "needs /proc")
    def test_listens_only_on_its_loopback_port_and_starts_no_processes(self):
        pid = self.speech.child.process.pid
        found = harness.listeners(pid)
        self.assertEqual({port for _, port in found}, {self.speech.port})
        self.assertTrue(all(harness.is_loopback(address) for address, _ in found), found)
        self.assertEqual(harness.subprocesses(pid), [])

    def test_repeated_disconnects_are_survived(self):
        port = self.speech.port
        body = json.dumps(payload()).encode()
        head = harness.head_bytes(port, "POST", "/transcribe", length=len(body))
        inputs = (b"", head[:20], head, head + body[: len(body) // 2], head + body)
        for attempt in range(4):
            for data in inputs:
                sock = harness.connect(port)
                sock.sendall(data)
                if attempt % 2:
                    harness.reset(sock)
                else:
                    sock.close()
        self.ok(self.speech.post(payload()))
        self.assertTrue(healthy(port))

    @unittest.skipUnless(sys.platform == "linux", "needs /proc")
    def test_a_wildcard_host_override_opens_no_wildcard_listener(self):
        speech = Speech(env=dict.fromkeys(HOST_OVERRIDES, "0.0.0.0"), ready=None)
        self.addCleanup(speech.close)
        process = speech.child.process
        settled = wait_until(
            lambda: process.poll() is not None or healthy(speech.port), harness.STARTUP_TIMEOUT
        )
        self.assertTrue(settled, "neither refused nor serving")
        if process.poll() is None:
            found = harness.listeners(process.pid)
            self.assertTrue(found)
            self.assertTrue(all(harness.is_loopback(address) for address, _ in found), found)
        else:
            self.assertNotEqual(process.poll(), 0, "a refused override should be an error")


class Fallback(unittest.TestCase):
    """Row 7: which runtimes are tried, in which order, and what counts as working."""

    def speech(self, **kwargs):
        service = Speech(**kwargs)
        self.addCleanup(service.close)
        return service

    def assert_serves_on(self, speech, device, compute, tried):
        self.assertEqual([load["device"] for load in speech.events("load")], tried)
        last = speech.events("load")[-1]
        self.assertEqual(last["compute_type"], compute)
        runtime = request(speech.port, "GET", "/health").json["whisper_runtime"]
        self.assertIn(device.split(":")[0], runtime)
        self.assertIn(compute, runtime)
        self.assertEqual(speech.post(payload()).status, 200)
        self.assertEqual(speech.calls()[-1]["device"], device)

    def test_load_or_warmup_failure_moves_to_the_other_gpu(self):
        for key in ("load_fail", "warmup_fail"):
            for configured, other in (("cuda:1", "cuda:0"), ("cuda:0", "cuda:1")):
                with self.subTest(failure=key, configured=configured):
                    speech = self.speech(plan={key: [configured]}, device=configured)
                    self.assert_serves_on(speech, other, "float16", [configured, other])

    def test_after_both_gpus_the_cpu_runs_int8(self):
        for key in ("load_fail", "warmup_fail"):
            with self.subTest(failure=key):
                speech = self.speech(plan={key: ["cuda:1", "cuda:0"]})
                self.assert_serves_on(speech, "cpu", "int8", ["cuda:1", "cuda:0", "cpu"])
                self.assertEqual(speech.events("load")[-1]["cpu_threads"], 16)
                health = request(speech.port, "GET", "/health").json
                self.assertEqual(health["whisper_runtime"], "cpu:int8")

    def test_an_unset_device_means_cuda_with_16_threads(self):
        speech = self.speech(device=None)
        loads = [
            (load["device"], load["compute_type"], load["cpu_threads"])
            for load in speech.events("load")
        ]
        # The fake records device="cuda" without another index as cuda:0.
        self.assertEqual(loads, [("cuda:0", "float16", 16)])

    def test_compute_and_thread_settings_are_kept(self):
        settings = {"VELODY_WHISPER_COMPUTE": "int8_float16", "VELODY_WHISPER_THREADS": "3"}
        gpu = self.speech(env=settings).events("load")[0]
        self.assertEqual(gpu["compute_type"], "int8_float16")
        self.assertEqual(gpu["cpu_threads"], 3)
        cpu = self.speech(device="cpu", env=settings).events("load")[0]
        self.assertEqual(cpu["cpu_threads"], 3)

    def test_the_cpu_setting_never_tries_a_gpu(self):
        speech = self.speech(device="cpu")
        loads = speech.events("load")
        self.assertEqual([load["device"] for load in loads], ["cpu"])
        self.assertEqual(loads[0]["cpu_threads"], 16)
        self.assertIn("cpu", request(speech.port, "GET", "/health").json["whisper_runtime"])
        self.assertEqual(speech.post(payload()).status, 200)

    def test_without_a_working_runtime_it_never_reports_healthy(self):
        for device, failing, expected in (
            ("cuda:1", ["cuda:1", "cuda:0", "cpu"], ["cuda:1", "cuda:0", "cpu"]),
            ("cpu", ["cpu"], ["cpu"]),
        ):
            with self.subTest(device=device):
                speech = self.speech(plan={"load_fail": failing}, device=device, ready=None)
                process = speech.child.process
                wait_until(
                    lambda: process.poll() is not None
                    or len(speech.events("load")) >= len(expected),
                    harness.STARTUP_TIMEOUT,
                )
                became_healthy = wait_until(lambda: healthy(speech.port), 2)
                self.assertFalse(became_healthy)
                tried = [load["device"] for load in speech.events("load")]
                self.assertTrue(tried, "no runtime was tried")
                self.assertEqual(sorted(set(tried), key=tried.index), expected)
                if process.poll() is not None:
                    self.assertNotEqual(process.poll(), 0)

    def test_health_is_not_ok_before_the_warmup_has_finished(self):
        speech = self.speech(plan={"warmup_gate": "warm"}, ready=None)
        self.addCleanup(speech.release, "warm")
        began = wait_until(lambda: speech.events("call"), harness.STARTUP_TIMEOUT)
        self.assertTrue(began, "no warmup")
        self.assertFalse(wait_until(lambda: healthy(speech.port), 1.5))
        speech.release("warm")
        self.assertTrue(wait_until(lambda: healthy(speech.port), TIMEOUT))


class Privacy(unittest.TestCase):
    """Row 8."""

    def test_nothing_private_is_logged_or_echoed(self):
        speech = Speech()
        self.addCleanup(speech.close)
        marker = "PRIVMARK" + os.urandom(8).hex()
        heard = f"비공개 {marker}"
        headers = [("Authorization", f"Bearer {marker}"), ("Cookie", f"c={marker}")]
        # "native" makes the fake write to descriptors 1 and 2, as a C++ library would.
        said = {"segments": [heard], "native": marker}
        fine = speech.scenario(first=said)
        retried = speech.scenario(first={"lang": "de", **said}, ko=said)
        failing = speech.scenario(first={"raise_at": "iter", "secret": marker, "native": marker})
        refused = speech.scenario(first={"raise_at": "call", "secret": marker, "native": marker})
        audio = []
        for code in (fine, retried):
            for private in (True, False):
                body = payload(code, words=marker, private=private)
                audio.append(body["audio_wav_b64"])
                reply = speech.post(body, headers)
                self.assertEqual(reply.status, 200)

        errors = [
            speech.post(payload(failing, words=marker), headers),
            speech.post(payload(refused), headers),
            speech.post(payload(words=[marker]), headers),
            speech.post(f'{{"words":"{marker}'.encode(), headers),
            speech.post({"audio_wav_b64": marker}, headers),
            speech.post({"audio_wav_b64": encoded(marker.encode() * 4)}, headers),
        ]
        for reply in errors:
            self.assertEqual(reply.status, 500)
            self.assertNotIn(marker.encode(), reply.body)
        for method in ("GET", "PUT"):
            reply = request(speech.port, method, f"/{marker}?q={marker}", headers=headers)
            self.assertNotIn(marker.encode(), reply.body)
        broken = harness.head_bytes(speech.port, "POST", "/transcribe", [("Content-Length", marker)])
        try:
            self.assertNotIn(marker.encode(), harness.raw_request(speech.port, broken).body)
        except (NoResponse, ConnectionError):
            pass

        # The absence check below means something only if the native writes happened.
        written = {(row["code"], row["stage"]) for row in speech.events("native")}
        expected = {(code, stage) for code in (fine, retried, failing) for stage in ("call", "iter")}
        self.assertEqual(written, expected | {(refused, "call")})

        speech.child.terminate()  # Buffered log lines are written out before the check.
        speech.child.wait_exit()
        output = speech.child.output()
        self.assertNotIn(marker.encode(), output)
        self.assertNotIn(marker.encode().hex().encode(), output)
        self.assertNotIn(encoded(marker.encode()).rstrip("=")[:20].encode(), output)
        for text in audio:
            self.assertNotIn(text[200:240].encode(), output)


class Shutdown(unittest.TestCase):
    """Row 10."""

    def setUp(self):
        self.speech = Speech()
        self.addCleanup(self.speech.close)

    def open(self, code):
        sock, reply = self.speech.open(payload(code))
        self.addCleanup(sock.close)
        return reply

    def held(self):
        code = self.speech.scenario(first={"gate": "stop"})
        self.addCleanup(self.speech.release, "stop")
        reply = self.open(code)
        self.assertTrue(wait_until(lambda: self.speech.calls(code)), "recognition never began")
        return reply

    def test_idle(self):
        self.speech.child.terminate()
        self.assertEqual(self.speech.child.wait_exit(), 0)
        self.assertTrue(harness.port_is_free(self.speech.port))

    def test_running_and_queued_jobs_are_drained(self):
        running = self.held()
        queued = self.open(self.speech.scenario())
        time.sleep(0.5)
        self.speech.child.terminate()
        stopped = wait_until(lambda: not harness.still_admits(self.speech.port, "/health"), 5)
        self.assertTrue(stopped, "new requests are still served after SIGTERM")
        self.assertIsNone(self.speech.child.process.poll(), "exited while inferring")
        self.speech.release("stop")
        for reply in (running, queued):
            reply.finish()
            self.assertEqual((reply.status, reply.complete), (200, True))
        self.assertEqual(self.speech.child.wait_exit(), 0)
        self.assertTrue(harness.port_is_free(self.speech.port))

    def test_stalled_inference_does_not_block_the_exit(self):
        self.held()
        self.speech.child.terminate()
        self.assertGreaterEqual(self.speech.child.wait_exit(), 0, "crashed while shutting down")
        self.assertTrue(harness.port_is_free(self.speech.port))
