# Backend contracts

Black-box tests of the router and speech binaries. All data is synthetic, everything stays on
loopback, and no GPU, model, token or account is needed.

```sh
python3 backend/tests/contracts.py /absolute/path/router /absolute/path/speech
```

The exit status is nonzero if any contract fails.

## Prerequisites

- Linux (the listener checks read `/proc`).
- Python 3.11 or later with `numpy` and `scipy`.
- The same Python minor version for the tests and for the interpreter embedded in the speech
  binary. The tests put their fake recognizer and the folders of `numpy` and `scipy` on the
  binary's `PYTHONPATH`.
- About 1 GiB of free memory for the 128 MiB cap tests.

## Files

|File|Holds|
|---|---|
|`contracts.py`|Entry point and overall time limit|
|`harness.py`|Child processes, ports and a raw HTTP client|
|`router_contracts.py`|Router tests and scripted upstreams|
|`speech_contracts.py`|Speech tests|
|`fakes/faster_whisper/`|Strict fake of `faster_whisper.WhisperModel`|

## Assumptions

These are not fixed by the acceptance matrix. If one is wrong, change the test, not the product.

- Samples are `int16 / 32768`. Channels are averaged before resampling, and resampling equals
  `scipy.signal.resample_poly` with the reduced rate ratio and its default window.
- Only PCM16 is accepted; 4000 samples at 16 kHz are enough and 3999 are not.
- `VELODY_WHISPER_DEVICE` is `cuda`, `cuda:N` or `cpu`. The model gets `device="cuda"` with
  `device_index=N`; the other GPU is number `1 - N`. Unset means `cuda`, taken as index 0.
- A successful `/transcribe` answer has exactly the keys in `RESPONSE_FIELDS`
  (`speech_contracts.py`), with `model` equal to `faster-whisper-large-v3-turbo`.
- `/health` has exactly `ok`, `stt_model`, `loaded_at` (a float, Unix seconds) and
  `whisper_runtime`. The CPU fallback label is exactly `cpu:int8`; other labels need only
  name the device kind and compute type. The value of `stt_model` is only checked to be a
  non-empty string.
- The default thread count is 16, passed to GPU and CPU loads alike.
- `duration_s` of audio over 30 s is 30.0, the length after the cut.
- A segment of blanks still takes part in the space join, as in the previous service.
- A graceful SIGTERM exit has status 0; a forced one after stalled work has any status but not
  a crash. The limit is 30 s plus 1 s of slack.
- The name of the old host override is unknown, so several likely names are tried at once.

## Not covered

- Acceptance rows 11 (real probes) and 12 (switch and rollback).
- A side-by-side run with the previous programs; expectations come from the matrix and the
  excerpts reviewed with it.
- The bound on total in-flight router buffers, for which no number is given.
- That there is no total forwarding timeout (it would need an unbounded wait).
- Rust panic paths, which cannot be provoked from outside, and the logs of real native
  libraries.
- Real CUDA, `faster_whisper` and model behaviour. Native output is only imitated, by the fake
  writing to descriptors 1 and 2 during recognition.
- Speech input with a UTF-8 BOM, `1e400`, lone surrogates in `words` or an extensible-format
  WAV, whose old behaviour depends on the parser or Python version.
- The exact text of generic errors and of the router's 400 and 404 bodies.
