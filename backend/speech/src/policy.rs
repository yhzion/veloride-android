//! Request parsing, device order, language fallback and audio limits.

use std::fmt;

use serde::de::{
    Deserialize, DeserializeSeed, Deserializer, Error, IgnoredAny, MapAccess, SeqAccess, Visitor,
};
use serde_json::value::RawValue;

pub const MAX_BODY: usize = 32 * 1024 * 1024;
pub const MAX_WORDS: usize = 300;
pub const SAMPLE_RATE: u32 = 16_000;
/// 0.25 s at 16 kHz.
pub const MIN_SAMPLES: u64 = 4_000;
/// 30 s at 16 kHz.
pub const MAX_SAMPLES: u64 = 480_000;
/// Bounds the resampling filter (20 taps per unit of the larger factor).
const MAX_FACTOR: u64 = 768_000;

/// The base64 audio as the request carried it.
pub enum Audio {
    Text(String),
    /// The incumbent stringified any value; lenient base64 accepts a list of strings.
    /// Kept as the JSON array, for [`list_base64`].
    List(Box<str>),
}

pub struct Transcription {
    pub audio: Audio,
    /// UTF-8, except that lone surrogate escapes stay as WTF-8. Never empty.
    pub words: Option<Vec<u8>>,
}

/// Parses a `/transcribe` body. `None` is every kind of rejection: no detail may leave.
pub fn parse_body(body: &[u8]) -> Option<Transcription> {
    let text = std::str::from_utf8(body).ok()?;
    // Strict syntax first: reading keys as bytes below would let raw control characters pass.
    serde_json::from_str::<IgnoredAny>(text).ok()?;
    let fields: Fields = serde_json::from_str(text).ok()?;

    let audio = fields.audio?.get();
    let audio = match audio.as_bytes().first()? {
        b'"' => Audio::Text(serde_json::from_str(audio).ok()?),
        b'[' => Audio::List(audio.into()),
        _ => return None,
    };
    let words = match fields.words.map(RawValue::get) {
        None | Some("null") => None,
        Some(raw) if raw.starts_with('"') => {
            let mut words = serde_json::from_str::<Bytes>(raw).ok()?.0;
            words.truncate(words_end(&words));
            (!words.is_empty()).then_some(words)
        }
        Some(_) => return None,
    };
    Some(Transcription { audio, words })
}

/// What lenient base64 reads of Python's `str()` of a JSON array of strings, in one
/// buffer of at most 1.5 times the array. `repr` is Python's, asked only about
/// non-ASCII items. `None` for anything but strings and for a non-ASCII `repr`.
pub fn list_base64(list: &str, repr: impl FnMut(&str) -> Option<String>) -> Option<Vec<u8>> {
    let mut flat = Flat {
        base64: Vec::new(),
        repr,
    };
    serde_json::Deserializer::from_str(list)
        .deserialize_seq(&mut flat)
        .ok()?;
    Some(flat.base64)
}

struct Flat<F> {
    base64: Vec<u8>,
    repr: F,
}

impl<F: FnMut(&str) -> Option<String>> Flat<F> {
    /// Brackets, quotes, separators and backslashes are not base64, so only the
    /// alphabet and the letters and digits of control escapes remain.
    fn push(&mut self, item: &str) -> Option<()> {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let repr;
        let text = if item.is_ascii() {
            item
        } else {
            repr = (self.repr)(item)?;
            repr.is_ascii().then_some(repr.as_str())?
        };
        for byte in text.bytes() {
            match byte {
                b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'+' | b'/' | b'=' => {
                    self.base64.push(byte);
                }
                b'\t' => self.base64.push(b't'),
                b'\n' => self.base64.push(b'n'),
                b'\r' => self.base64.push(b'r'),
                0..=0x1f | 0x7f => self.base64.extend([
                    b'x',
                    HEX[usize::from(byte >> 4)],
                    HEX[usize::from(byte & 15)],
                ]),
                _ => {}
            }
        }
        Some(())
    }
}

impl<'de, F: FnMut(&str) -> Option<String>> DeserializeSeed<'de> for &mut Flat<F> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_str(self)
    }
}

impl<'de, F: FnMut(&str) -> Option<String>> Visitor<'de> for &mut Flat<F> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
        f.write_str("a list of strings")
    }
    fn visit_str<E: Error>(self, item: &str) -> Result<(), E> {
        self.push(item).ok_or_else(|| E::custom("rejected"))
    }
    fn visit_seq<A: SeqAccess<'de>>(self, mut items: A) -> Result<(), A::Error> {
        while items.next_element_seed(&mut *self)?.is_some() {}
        Ok(())
    }
}

/// Byte length of the first `MAX_WORDS` code points.
fn words_end(words: &[u8]) -> usize {
    words
        .iter()
        .enumerate()
        .filter(|(_, byte)| (**byte & 0xC0) != 0x80)
        .nth(MAX_WORDS)
        .map_or(words.len(), |(index, _)| index)
}

struct Bytes(Vec<u8>);

impl<'de> Deserialize<'de> for Bytes {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct BytesVisitor;
        impl Visitor<'_> for BytesVisitor {
            type Value = Bytes;
            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("a string")
            }
            fn visit_bytes<E>(self, value: &[u8]) -> Result<Bytes, E> {
                Ok(Bytes(value.to_vec()))
            }
        }
        deserializer.deserialize_bytes(BytesVisitor)
    }
}

#[derive(Default)]
struct Fields<'a> {
    audio: Option<&'a RawValue>,
    words: Option<&'a RawValue>,
}

impl<'de> Deserialize<'de> for Fields<'de> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct FieldsVisitor;
        impl<'de> Visitor<'de> for FieldsVisitor {
            type Value = Fields<'de>;
            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("an object")
            }
            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
                // Hand-written so that the last of duplicate keys wins.
                let mut fields = Fields::default();
                while let Some(Bytes(key)) = map.next_key()? {
                    match key.as_slice() {
                        b"audio_wav_b64" => fields.audio = Some(map.next_value()?),
                        b"words" => fields.words = Some(map.next_value()?),
                        _ => {
                            map.next_value::<IgnoredAny>()?;
                        }
                    }
                }
                Ok(fields)
            }
        }
        deserializer.deserialize_map(FieldsVisitor)
    }
}

/// One place to try the model.
#[derive(Debug, PartialEq, Eq)]
pub struct Place {
    pub device: &'static str,
    pub index: Option<i64>,
    pub compute: String,
}

impl Place {
    pub fn label(&self) -> String {
        match self.index {
            Some(index) => format!("GPU {index}"),
            None => "the CPU".to_owned(),
        }
    }

    /// The `whisper_runtime` of `/health`.
    pub fn runtime(&self) -> String {
        let index = self.index.map(|i| i.to_string()).unwrap_or_default();
        format!("{}:{index}:{}", self.device, self.compute).replace("::", ":")
    }
}

/// Configured GPU, other GPU, CPU; a non-CUDA setting uses only the CPU.
/// `None` for a CUDA setting with a malformed index.
pub fn places(device: &str, compute: &str) -> Option<Vec<Place>> {
    let cpu = Place {
        device: "cpu",
        index: None,
        compute: "int8".to_owned(),
    };
    if !device.starts_with("cuda") {
        return Some(vec![cpu]);
    }
    let index: i64 = match device.split(':').nth(1) {
        Some(index) => index.trim().parse().ok()?,
        None => 0,
    };
    let gpu = |index| Place {
        device: "cuda",
        index: Some(index),
        compute: compute.to_owned(),
    };
    Some(vec![gpu(index), gpu(1_i64.checked_sub(index)?), cpu])
}

/// Whether the first pass is to be repeated in Korean.
pub fn needs_korean(detected: &str, probability: f64, text: &str) -> bool {
    !(detected == "ko" && probability >= 0.5)
        && (!matches!(detected, "ko" | "en") || probability < 0.5 || text.is_empty())
}

pub fn language_tag(language: &str) -> &'static str {
    if language == "ko" { "ko-KR" } else { "en-US" }
}

/// Factors and limits for bringing one source rate to 16 kHz.
#[derive(Debug, PartialEq, Eq)]
pub struct Resampling {
    pub up: u64,
    pub down: u64,
    /// Source frames that can influence the first 30 s of output.
    pub input_limit: u64,
}

impl Resampling {
    /// `None` for rate zero and for rates that would need an excessive filter.
    pub fn new(rate: u32) -> Option<Self> {
        if rate == 0 {
            return None;
        }
        let (mut a, mut b) = (u64::from(rate), u64::from(SAMPLE_RATE));
        while b != 0 {
            (a, b) = (b, a % b);
        }
        let up = u64::from(SAMPLE_RATE) / a;
        let down = u64::from(rate) / a;
        if down > MAX_FACTOR {
            return None;
        }
        // scipy's resample_poly filter reaches 10 * max(up, down) upsampled samples each way.
        let margin = (10 * up.max(down)).div_ceil(up) + 1;
        Some(Self {
            up,
            down,
            input_limit: 30 * u64::from(rate) + margin,
        })
    }

    pub fn output_len(&self, frames: u64) -> u64 {
        frames.saturating_mul(self.up).div_ceil(self.down)
    }
}

/// Three decimals, rounded like Python's `round(x, 3)`.
pub fn round3(value: f64) -> f64 {
    format!("{value:.3}").parse().unwrap_or(value)
}
