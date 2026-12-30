//! Picks a route from the top-level `model` without materializing the document.
//!
//! `IgnoredAny` and `RawValue` skip values iteratively, so deep nesting, huge
//! numbers and lone-surrogate escapes stay valid. Strings that must be compared
//! are decoded as bytes, which also tolerates lone surrogates.

use std::fmt;

use serde::de::{DeserializeSeed, Deserializer, IgnoredAny, MapAccess, Visitor};
use serde_json::value::RawValue;

#[derive(Debug, PartialEq)]
pub enum Model {
    Flash,
    Nano,
}

#[derive(Debug, PartialEq)]
pub enum Reject {
    Invalid,
    Unknown,
}

pub fn classify(body: &[u8]) -> Result<Model, Reject> {
    let text = std::str::from_utf8(body).map_err(|_| Reject::Invalid)?;
    // Full syntax check first: byte decoding below is deliberately lenient.
    serde_json::from_str::<IgnoredAny>(text).map_err(|_| Reject::Invalid)?;
    let document = text.trim_matches([' ', '\t', '\r', '\n']);
    if document == "null" {
        return Err(Reject::Invalid);
    }
    if !document.starts_with('{') {
        return Err(Reject::Unknown);
    }
    let value = serde_json::Deserializer::from_str(document)
        .deserialize_map(TopLevel)
        .map_err(|_| Reject::Invalid)?
        .ok_or(Reject::Unknown)?
        .get();
    if is_string(value, b"dmvm-flash") {
        Ok(Model::Flash)
    } else if is_string(value, b"dmvm-nano") {
        Ok(Model::Nano)
    } else {
        Err(Reject::Unknown)
    }
}

fn is_string(json: &str, expected: &'static [u8]) -> bool {
    json.starts_with('"')
        && Is(expected)
            .deserialize(&mut serde_json::Deserializer::from_str(json))
            .unwrap_or(false)
}

/// Returns the last `model` value of an object.
struct TopLevel;

impl<'de> Visitor<'de> for TopLevel {
    type Value = Option<&'de RawValue>;

    fn expecting(&self, formatter: &mut fmt::Formatter) -> fmt::Result {
        formatter.write_str("an object")
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        let mut model = None;
        while let Some(is_model) = map.next_key_seed(Is(b"model"))? {
            if is_model {
                model = Some(map.next_value::<&RawValue>()?);
            } else {
                map.next_value::<IgnoredAny>()?;
            }
        }
        Ok(model)
    }
}

/// Compares one decoded JSON string with the expected bytes.
struct Is(&'static [u8]);

impl<'de> DeserializeSeed<'de> for Is {
    type Value = bool;

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<bool, D::Error> {
        deserializer.deserialize_bytes(self)
    }
}

impl Visitor<'_> for Is {
    type Value = bool;

    fn expecting(&self, formatter: &mut fmt::Formatter) -> fmt::Result {
        formatter.write_str("a string")
    }

    fn visit_bytes<E>(self, value: &[u8]) -> Result<bool, E> {
        Ok(value == self.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn routes_top_level_model_and_last_duplicate_wins() {
        assert_eq!(classify(br#"{"model":"dmvm-flash"}"#), Ok(Model::Flash));
        assert_eq!(
            classify(br#" {"model":"x","mod\u0065l":"dmvm-n\u0061no"} "#),
            Ok(Model::Nano)
        );
        assert_eq!(
            classify(br#"{"model":"dmvm-nano","model":1}"#),
            Err(Reject::Unknown)
        );
    }

    #[test]
    fn accepts_values_that_strict_parsers_refuse() {
        let deep = format!("{}{}", "[".repeat(100_000), "]".repeat(100_000));
        let big = "9".repeat(1000);
        let body =
            format!(r#"{{"\ud800":"\udc00","a":1e400,"b":{big},"c":{deep},"model":"dmvm-nano"}}"#);
        assert_eq!(classify(body.as_bytes()), Ok(Model::Nano));
        assert_eq!(classify(br#"{"model":"\ud800"}"#), Err(Reject::Unknown));
        assert_eq!(classify(b"1e400"), Err(Reject::Unknown));
        assert_eq!(classify(deep.as_bytes()), Err(Reject::Unknown));
    }

    #[test]
    fn refuses_invalid_documents() {
        for body in [
            &b""[..],
            b"null",
            b" null\n",
            b"{",
            b"{} {}",
            b"\xef\xbb\xbf{}",
            b"{\"a\":\"\xff\"}",
            b"{\"a\":\"\x01\"}",
            b"{\"\x01\":1}",
            br#"{"a":"\x"}"#,
        ] {
            assert_eq!(classify(body), Err(Reject::Invalid));
        }
    }
}
