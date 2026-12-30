//! In-process bindings to faster_whisper, numpy, scipy and the stdlib audio decoders.
//! Python errors are dropped, never printed: they can quote inputs.

use std::time::Instant;

use pyo3::exceptions::{PyAttributeError, PyValueError};
use pyo3::prelude::*;
use pyo3::types::{PyBytes, PyBytesMethods, PyDict, PyList, PyListMethods, PySlice, PyString};
use serde_json::{Value, json};
use veloride_speech::policy::{self, Audio, MAX_SAMPLES, MIN_SAMPLES, Place, Resampling};

pub struct Settings {
    pub model_dir: String,
    pub places: Vec<Place>,
    pub threads: u32,
}

/// A loaded and warmed-up model.
pub struct Model(Py<PyAny>);

/// 16 kHz mono float32 samples held by numpy.
pub struct Samples {
    array: Py<PyAny>,
    pub duration: f64,
}

/// Loads at the first place where both loading and a first inference work.
/// Also returns that place as the `whisper_runtime` of `/health`.
pub fn load(settings: &Settings) -> Option<(Model, String)> {
    Python::attach(|py| {
        isolate(py).ok()?;
        let class = py
            .import("faster_whisper")
            .and_then(|module| module.getattr("WhisperModel"))
            .ok()?;
        for place in &settings.places {
            crate::log(&format!("loading Whisper on {}", place.label()));
            match warmed_up(py, &class, settings, place) {
                Ok(model) => return Some((Model(model.unbind()), place.runtime())),
                Err(_) => crate::log(&format!("Whisper on {} unavailable", place.label())),
            }
        }
        None
    })
}

/// Keeps model loading offline and Python's and native code's output out of the logs.
fn isolate(py: Python<'_>) -> PyResult<()> {
    let os = py.import("os")?;
    os.getattr("environ")?.set_item("HF_HUB_OFFLINE", "1")?;
    let sink = py
        .import("builtins")?
        .call_method1("open", (os.getattr("devnull")?, "w"))?;
    let sys = py.import("sys")?;
    sys.setattr("stdout", &sink)?;
    sys.setattr("stderr", &sink)?;
    // Native code writes past those, to the descriptors. Only `log` keeps stderr.
    crate::keep_log()?;
    let null = sink.call_method0("fileno")?;
    os.call_method1("dup2", (&null, 1))?;
    os.call_method1("dup2", (&null, 2))?;
    // 50 is logging.CRITICAL: nothing at or below it is emitted.
    py.import("logging")?.call_method1("disable", (50,))?;
    Ok(())
}

fn warmed_up<'py>(
    py: Python<'py>,
    class: &Bound<'py, PyAny>,
    settings: &Settings,
    place: &Place,
) -> PyResult<Bound<'py, PyAny>> {
    let options = PyDict::new(py);
    options.set_item("device", place.device)?;
    if let Some(index) = place.index {
        options.set_item("device_index", index)?;
    }
    options.set_item("compute_type", &place.compute)?;
    options.set_item("cpu_threads", settings.threads)?;
    let model = class.call((&settings.model_dir,), Some(&options))?;

    let numpy = py.import("numpy")?;
    let dtype = PyDict::new(py);
    dtype.set_item("dtype", numpy.getattr("float32")?)?;
    let silence = numpy.call_method("zeros", (policy::SAMPLE_RATE,), Some(&dtype))?;
    let options = common_options(py)?;
    options.set_item("language", "ko")?;
    let result = model.call_method("transcribe", (silence,), Some(&options))?;
    for segment in result.get_item(0)?.try_iter()? {
        segment?;
    }
    Ok(model)
}

fn common_options(py: Python<'_>) -> PyResult<Bound<'_, PyDict>> {
    let options = PyDict::new(py);
    options.set_item("beam_size", 1)?;
    options.set_item("vad_filter", false)?;
    options.set_item("condition_on_previous_text", false)?;
    options.set_item("without_timestamps", true)?;
    Ok(options)
}

fn rejected() -> PyErr {
    PyValueError::new_err("rejected")
}

/// Base64 WAV to samples, with the incumbent's accept and reject rules.
pub fn decode(audio: &Audio) -> Option<Samples> {
    match audio {
        Audio::Text(text) => {
            Python::attach(|py| decode_attached(py, PyString::new(py, text).as_any()).ok())
        }
        Audio::List(list) => {
            // Outside the interpreter lock, which `repr` takes only when needed.
            let base64 = policy::list_base64(list, repr)?;
            Python::attach(|py| decode_attached(py, PyBytes::new(py, &base64).as_any()).ok())
        }
    }
}

fn repr(text: &str) -> Option<String> {
    Python::attach(|py| {
        let repr = PyString::new(py, text).repr().ok()?;
        repr.extract().ok()
    })
}

fn decode_attached(py: Python<'_>, encoded: &Bound<'_, PyAny>) -> PyResult<Samples> {
    let raw = py.import("base64")?.call_method1("b64decode", (encoded,))?;
    let file = py.import("io")?.call_method1("BytesIO", (raw,))?;
    let reader = py.import("wave")?.call_method1("open", (file, "rb"))?;
    let rate: u32 = reader.call_method0("getframerate")?.extract()?;
    let channels: usize = reader.call_method0("getnchannels")?.extract()?;
    let width: u32 = reader.call_method0("getsampwidth")?.extract()?;
    let declared: u64 = reader.call_method0("getnframes")?.extract()?;
    if width != 2 || channels == 0 {
        return Err(rejected());
    }
    let resampling = Resampling::new(rate).ok_or_else(rejected)?;

    // Never more than the bytes actually present, whatever the header declares.
    let frames = reader.call_method1("readframes", (declared,))?;
    let bytes = frames.cast::<PyBytes>()?.as_bytes();
    if bytes.len() % 2 != 0 || (bytes.len() / 2) % channels != 0 {
        return Err(rejected());
    }
    let total = bytes.len() / 2 / channels;
    let kept = total.min(usize::try_from(resampling.input_limit).unwrap_or(usize::MAX));
    if resampling.output_len(kept as u64) < MIN_SAMPLES {
        return Err(rejected());
    }
    let pcm = if kept < total {
        PyBytes::new(py, &bytes[..kept * channels * 2]).into_any()
    } else {
        frames.clone()
    };

    let numpy = py.import("numpy")?;
    let float32 = numpy.getattr("float32")?;
    let dtype = PyDict::new(py);
    dtype.set_item("dtype", "<i2")?;
    let mut data = numpy
        .call_method("frombuffer", (pcm,), Some(&dtype))?
        .call_method1("astype", (&float32,))?
        .div(32768.0)?;
    if channels > 1 {
        let axis = PyDict::new(py);
        axis.set_item("axis", 1)?;
        data =
            data.call_method1("reshape", (-1, channels))?
                .call_method("mean", (), Some(&axis))?;
    }
    if rate != policy::SAMPLE_RATE {
        data = py
            .import("scipy.signal")?
            .call_method1("resample_poly", (data, resampling.up, resampling.down))?
            .call_method1("astype", (&float32,))?;
    }
    let mut length = data.len()? as u64;
    if length < MIN_SAMPLES {
        return Err(rejected());
    }
    if length > MAX_SAMPLES {
        data = data.get_item(PySlice::new(py, 0, MAX_SAMPLES as isize, 1))?;
        length = MAX_SAMPLES;
    }
    Ok(Samples {
        array: data.unbind(),
        duration: length as f64 / f64::from(policy::SAMPLE_RATE),
    })
}

struct Pass {
    text: String,
    language: String,
    probability: f64,
}

impl Model {
    /// One pass, and a Korean one when the first does not stand. `since` is when
    /// the request started to wait for the model.
    pub fn transcribe(
        &self,
        samples: &Samples,
        words: Option<&[u8]>,
        since: Instant,
    ) -> Option<Value> {
        let waited = since.elapsed();
        Python::attach(|py| self.passes(py, samples, words).ok()).map(|(first, retry)| {
            let fallback = retry.is_some();
            let language = if fallback { "ko" } else { &first.language };
            json!({
                "text": retry.as_ref().unwrap_or(&first.text),
                "language": language,
                "language_tag": policy::language_tag(language),
                "language_probability": first.probability,
                "detected_language": first.language,
                "fallback_language": fallback,
                "passes": if fallback { 2 } else { 1 },
                "wait_ms": waited.as_millis() as u64,
                "infer_ms": since.elapsed().saturating_sub(waited).as_millis() as u64,
                "latency_ms": since.elapsed().as_millis() as u64,
            })
        })
    }

    /// The first pass and, if it was needed, the text of the second.
    fn passes(
        &self,
        py: Python<'_>,
        samples: &Samples,
        words: Option<&[u8]>,
    ) -> PyResult<(Pass, Option<String>)> {
        let hotwords = match words {
            Some(words) => {
                PyBytes::new(py, words).call_method1("decode", ("utf-8", "surrogatepass"))?
            }
            None => py.None().into_bound(py).into_any(),
        };
        let first = self.pass(py, samples, None, &hotwords)?;
        let retry = if policy::needs_korean(&first.language, first.probability, &first.text) {
            Some(self.pass(py, samples, Some("ko"), &hotwords)?.text)
        } else {
            None
        };
        Ok((first, retry))
    }

    fn pass(
        &self,
        py: Python<'_>,
        samples: &Samples,
        language: Option<&str>,
        hotwords: &Bound<'_, PyAny>,
    ) -> PyResult<Pass> {
        let options = common_options(py)?;
        options.set_item("language", language)?;
        options.set_item("hotwords", hotwords)?;
        options.set_item("temperature", 0.0)?;
        let result =
            self.0
                .bind(py)
                .call_method("transcribe", (samples.array.bind(py),), Some(&options))?;
        let pieces = PyList::empty(py);
        for segment in result.get_item(0)?.try_iter()? {
            let text = segment?.getattr("text")?;
            if text.is_truthy()? {
                pieces.append(text.call_method0("strip")?)?;
            }
        }
        let text: String = PyString::new(py, " ")
            .call_method1("join", (pieces,))?
            .call_method0("strip")?
            .extract()?;

        let info = result.get_item(1)?;
        let detected: String = match attribute(&info, "language")? {
            Some(value) => value.str()?.extract()?,
            None => String::new(),
        };
        let probability: f64 = match attribute(&info, "language_probability")? {
            Some(value) => value.extract()?,
            None => 0.0,
        };
        Ok(Pass {
            text,
            language: detected,
            probability,
        })
    }
}

/// A present and truthy attribute.
fn attribute<'py>(object: &Bound<'py, PyAny>, name: &str) -> PyResult<Option<Bound<'py, PyAny>>> {
    match object.getattr(name) {
        Ok(value) => Ok(value.is_truthy()?.then_some(value)),
        Err(error) if error.is_instance_of::<PyAttributeError>(object.py()) => Ok(None),
        Err(error) => Err(error),
    }
}

/// Ends the process without running native destructors, which can hang or crash
/// while another thread is still inside inference.
pub fn exit(code: u8) -> ! {
    std::thread::spawn(move || {
        Python::attach(|py| {
            // Does not return on success.
            let _ = py
                .import("os")
                .and_then(|os| os.call_method1("_exit", (code,)));
        });
    });
    // Reached only if stuck native code keeps the interpreter lock.
    std::thread::sleep(std::time::Duration::from_secs(1));
    std::process::exit(code.into())
}
