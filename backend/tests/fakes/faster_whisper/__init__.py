"""Strict test double of the one faster_whisper API that the speech binary may use.

It is imported by the embedded interpreter only through the PYTHONPATH that the contracts set.
It reads what to answer from VELO_FAKE_DIR/plan.json, picking a scenario by the first audio
sample, and records what it was asked in events.jsonl. Its defaults are those of the real
library, so that a setting the service leaves out shows. Nothing here ships.
"""

import json
import logging
import os
import threading
import time
from types import SimpleNamespace

import numpy as np

__all__ = ["WhisperModel"]

_ROOT = os.environ["VELO_FAKE_DIR"]
_LOCK = threading.Lock()
_LOG = logging.getLogger("faster_whisper")
_GATE_LIMIT = 60.0  # Longer than the shutdown limit, yet finite.
_DEFAULT = {"lang": "ko", "p": 0.9, "segments": ["synthetic"]}
_active = 0
_calls = 0


def _plan():
    with open(os.path.join(_ROOT, "plan.json"), encoding="utf-8") as plan:
        return json.load(plan)


def _record(**event):
    with _LOCK:
        with open(os.path.join(_ROOT, "events.jsonl"), "a", encoding="utf-8") as events:
            events.write(json.dumps(event) + "\n")


def _wait(gate):
    deadline = time.monotonic() + _GATE_LIMIT
    while gate and not os.path.exists(os.path.join(_ROOT, "gates", gate)):
        if time.monotonic() > deadline:
            raise TimeoutError("synthetic gate was never opened")
        time.sleep(0.01)  # Releases the GIL, as native inference does.


def _native(step, code, stage, hotwords):
    """Write private text straight to descriptors 1 and 2, past Python's streams and logging."""
    secret = step.get("native")
    if not secret:
        return
    text = f"native {stage} {secret} {hotwords} {step.get('segments')}\n".encode()
    for descriptor in (1, 2):
        os.write(descriptor, text)
    _record(event="native", code=code, stage=stage)


def _finish(number, consumed):
    global _active
    with _LOCK:
        _active -= 1
    _record(event="done", number=number, consumed=consumed)


class WhisperModel:
    def __init__(
        self,
        model_size_or_path,
        device="auto",
        device_index=0,
        compute_type="default",
        cpu_threads=0,
        num_workers=1,
        download_root=None,
        local_files_only=False,
    ):
        if os.fspath(model_size_or_path) != os.environ["VELODY_WHISPER_DIR"]:
            raise ValueError("only the local model directory may be loaded")
        if device not in ("cuda", "cpu") or not isinstance(device_index, int):
            # As CTranslate2: the GPU number goes in device_index, not in the device name.
            raise ValueError("unsupported device")
        self.device = f"cuda:{device_index}" if device == "cuda" else "cpu"
        _record(event="load", device=self.device, compute_type=compute_type, cpu_threads=cpu_threads)
        if self.device in _plan().get("load_fail", []):
            raise RuntimeError("synthetic load failure")

    def transcribe(
        self,
        audio,
        language=None,
        *,
        hotwords=None,
        beam_size=5,
        vad_filter=False,
        condition_on_previous_text=True,
        without_timestamps=False,
        temperature=(0.0, 0.2, 0.4, 0.6, 0.8, 1.0),
    ):
        global _active, _calls
        if not isinstance(audio, np.ndarray) or audio.ndim != 1 or audio.dtype.kind != "f":
            raise TypeError("audio must be a one-dimensional float array")
        plan = _plan()
        warmup = audio.size == 16000 and not audio.any()
        code = int(round(float(audio[0]) * 32768)) if audio.size else 0
        with _LOCK:
            _calls += 1
            _active += 1
            number, active = _calls, _active
        np.save(os.path.join(_ROOT, "audio", f"{number}.npy"), audio)
        if warmup:
            step = dict(_DEFAULT, gate=plan.get("warmup_gate"))
            if self.device in plan.get("warmup_fail", []):
                step["raise_at"] = "iter"
        else:
            scenario = plan["scenarios"].get(str(code), {})
            step = dict(_DEFAULT, **scenario.get("first" if language is None else "ko", {}))
        _record(
            event="call",
            number=number,
            code=code,
            warmup=warmup,
            samples=int(audio.size),
            active=active,
            device=self.device,
            language=language,
            hotwords=hotwords,
            beam_size=beam_size,
            vad_filter=vad_filter,
            condition_on_previous_text=condition_on_previous_text,
            without_timestamps=without_timestamps,
            temperature=temperature,
        )
        # The message carries private text, which must go no further than here.
        failure = f"synthetic failure {step.get('secret', '')} {hotwords}"
        _native(step, code, "call", hotwords)
        if step.get("raise_at") == "call":
            _finish(number, False)
            raise RuntimeError(failure)

        def segments():
            consumed = False
            try:
                _wait(step.get("gate"))
                _native(step, code, "iter", hotwords)
                if step.get("raise_at") == "iter":
                    raise RuntimeError(failure)
                for text in step["segments"]:
                    _LOG.debug("segment %s, hotwords %s", text, hotwords)
                    _LOG.info("segment %s", text)
                    yield SimpleNamespace(text=text)
                consumed = True
            finally:
                _finish(number, consumed)

        return segments(), SimpleNamespace(language=step["lang"], language_probability=step["p"])
