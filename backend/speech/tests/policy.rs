//! Edge tests of the policy; all data is synthetic.

use veloride_speech::policy::{
    Audio, MAX_SAMPLES, Resampling, language_tag, list_base64, needs_korean, parse_body, places,
    round3,
};

fn words(body: &str) -> Option<Vec<u8>> {
    parse_body(body.as_bytes()).expect("accepted").words
}

/// The list as the request carried it, flattened with a stand-in for Python's `repr`.
fn flat(list: &str, repr: &str) -> Option<Vec<u8>> {
    let body = format!(r#"{{"audio_wav_b64":{list}}}"#);
    match parse_body(body.as_bytes()).expect("accepted").audio {
        Audio::List(list) => list_base64(&list, |_| Some(repr.to_owned())),
        Audio::Text(_) => panic!("not a list"),
    }
}

#[test]
fn lists_read_as_their_python_str() {
    assert_eq!(flat(r#"["UklG", "", "Rg=="]"#, "").unwrap(), b"UklGRg==");
    let escapes = r#"["a\tb\n\r\u0001\u007f \\'\"-_+/="]"#;
    assert_eq!(flat(escapes, "").unwrap(), b"atbnrx01x7f+/=");
    // Unprintable non-ASCII is escaped by `repr`; printable stays and is refused.
    assert_eq!(flat(r#"["\u0080"]"#, r"'\x80'").unwrap(), b"x80");
    assert!(flat(r#"["é"]"#, "'é'").is_none());
}

#[test]
fn lists_hold_only_strings() {
    for list in [
        "[1]",
        "[null]",
        r#"[["a"]]"#,
        r#"["a",{}]"#,
        r#"["\ud800"]"#,
    ] {
        assert!(flat(list, "").is_none(), "{list}");
    }
}

#[test]
fn millions_of_empty_items_keep_nothing() {
    let list = format!(r#"[{}""]"#, r#""","#.repeat(4_000_000));
    let flattened = flat(&list, "").unwrap();
    assert_eq!(flattened.capacity(), 0);
}

#[test]
fn korean_retry_covers_every_branch() {
    assert!(!needs_korean("ko", 0.5, ""));
    assert!(!needs_korean("ko", 0.9, "x"));
    assert!(needs_korean("ko", 0.49, "x"));
    assert!(!needs_korean("en", 0.5, "x"));
    assert!(needs_korean("en", 0.5, ""));
    assert!(needs_korean("en", 0.49, "x"));
    assert!(needs_korean("ja", 0.99, "x"));
    assert!(needs_korean("", 0.0, ""));
    assert_eq!(language_tag("ko"), "ko-KR");
    assert_eq!(language_tag("ja"), "en-US");
}

#[test]
fn devices_fall_back_in_order() {
    let runtimes = |device| {
        places(device, "float16")
            .unwrap()
            .iter()
            .map(|place| place.runtime())
            .collect::<Vec<_>>()
    };
    assert_eq!(
        runtimes("cuda"),
        ["cuda:0:float16", "cuda:1:float16", "cpu:int8"]
    );
    assert_eq!(
        runtimes("cuda:1"),
        ["cuda:1:float16", "cuda:0:float16", "cpu:int8"]
    );
    assert_eq!(runtimes("cpu"), ["cpu:int8"]);
    assert!(places("cuda:x", "float16").is_none());
}

#[test]
fn last_duplicate_key_wins() {
    let parsed =
        parse_body(br#"{"audio_wav_b64":1,"words":1,"audio_wav_b64":"QQ==","words":"b"}"#).unwrap();
    assert!(matches!(parsed.audio, Audio::Text(text) if text == "QQ=="));
    assert_eq!(parsed.words.as_deref(), Some(&b"b"[..]));
}

#[test]
fn words_are_null_or_a_string() {
    assert_eq!(words(r#"{"audio_wav_b64":""}"#), None);
    assert_eq!(words(r#"{"audio_wav_b64":"","words":null}"#), None);
    assert_eq!(words(r#"{"audio_wav_b64":"","words":""}"#), None);
    for other in ["0", "false", "[]", "{}", "1.5"] {
        let body = format!(r#"{{"audio_wav_b64":"","words":{other}}}"#);
        assert!(parse_body(body.as_bytes()).is_none(), "{other}");
    }
}

#[test]
fn words_are_cut_to_300_code_points() {
    for unit in ["a", "가", "😀"] {
        let body = format!(r#"{{"audio_wav_b64":"","words":"{}"}}"#, unit.repeat(301));
        assert_eq!(words(&body).unwrap(), unit.repeat(300).into_bytes());
    }
}

#[test]
fn only_strict_json_objects_are_read() {
    let rejected: [&[u8]; 9] = [
        b"",
        b"null",
        b"[]",
        b"{}",
        b"{\"audio_wav_b64\":\"\",\"x\":NaN}",
        b"{\"audio_wav_b64\":\"\",\"x\":Infinity}",
        b"\xef\xbb\xbf{\"audio_wav_b64\":\"\"}",
        b"{\"audio_wav_b64\":\"\",\"a\x01\":0}",
        b"{\"audio_wav_b64\":\"\xff\"}",
    ];
    for body in rejected {
        assert!(parse_body(body).is_none());
    }
    let ignored = br#"{"x":1e400,"\ud800":"\udc00","audio_wav_b64":""}"#;
    assert!(parse_body(ignored).is_some());
}

#[test]
fn rates_are_bounded_and_input_is_limited() {
    assert!(Resampling::new(0).is_none());
    assert!(Resampling::new(u32::MAX).is_none());
    for rate in [1, 8_000, 16_000, 44_100, 48_000, 767_999] {
        let resampling = Resampling::new(rate).unwrap();
        assert!(resampling.output_len(resampling.input_limit) >= MAX_SAMPLES);
    }
    let studio = Resampling::new(48_000).unwrap();
    assert_eq!((studio.up, studio.down), (1, 3));
    assert_eq!(studio.output_len(11_998), 4_000);
    assert_eq!(studio.output_len(11_997), 3_999);
}

#[test]
fn durations_keep_three_decimals() {
    assert_eq!(round3(4_001.0 / 16_000.0), 0.25);
    assert_eq!(round3(16_017.0 / 16_000.0), 1.001);
    assert_eq!(round3(30.0), 30.0);
}
