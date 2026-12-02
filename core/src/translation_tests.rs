//! Expected values come from AI4Bharat's IndicProcessor (IndicTransToolkit 1.1.1 with
//! indic-nlp-library and sacremoses) run on these hand-written sentences, the processing the
//! IndicTrans2 models were trained with.

use super::*;

#[test]
fn sentences_are_processed_like_indicprocessor() {
    let cases = [
        ("en", "How are you today?", "How are you today ?"),
        ("en", "I'll meet Dr. Sharma at 10:30 tomorrow, okay?", "I 'll meet Dr. Sharma at < ID1 > tomorrow , okay ?"),
        ("en", "Mail me at basanta@example.com or visit keyboard.unsigned.in.", "Mail me at < ID1 > or visit < ID2 > ."),
        ("en", "The price rose by 12.5% (from ₹1,200 to ₹1,350)...", "The price rose by < ID1 > ( from ₹ 1,200 to ₹ 1,350 ) ..."),
        ("en", "She said “don't worry” and left—quickly.", "She said \" don 't worry \" and left-quickly ."),
        ("en", "Follow #UnsignedKeyboard and @unsigned!", "Follow < ID1 > and < ID2 > !"),
        ("hi", "आप कैसे हैं?", "आप कैसे हैं ?"),
        ("hi", "मैं कल सुबह १०:३० बजे बाज़ार जाऊँगा।", "मैं कल सुबह < ID1 > बजे बाज़ार जाऊँगा ।"),
        ("hi", "यह क़लम मेरी है|", "यह क़लम मेरी है ।"),
        ("bn", "তুমি কেমন আছ?", "तुमि केमन आछ ?"),
        ("bn", "আমি কাল ৫টায় আসব।", "आमि काल 5टाय़ आसब ।"),
        ("bn", "এটা আমার বাড়ি।", "एटा आमार बाड़ि ।"),
        ("as", "তুমি কেনে আছা?", "तुमि केने आछा ?"),
        ("as", "মই কাইলৈ ৰাতিপুৱা বজাৰলৈ যাম।", "मइ काइलै ৰातिपुৱा बजाৰलै याम ।"),
        ("as", "এইখন মোৰ কিতাপ, ৱেবছাইট নহয়।", "एइखन मोৰ किताप , ৱेबछाइट नहय़ ।"),
    ];
    for (language, input, expected) in cases {
        assert_eq!(preprocess(input, language).0, expected, "{language}: {input}");
    }
}

#[test]
fn model_outputs_are_finished_like_indicprocessor() {
    let cases = [
        ("hi", "आप कैसे हैं ?", "आप कैसे हैं?"),
        ("hi", "मैं कल बाज़ार जाऊँगा ।", "मैं कल बाज़ार जाऊँगा।"),
        ("hi", "\" यह \" ठीक है ।", "\"यह\" ठीक है।"),
        ("bn", "तुमि केमन आछ ?", "তুমি কেমন আছ?"),
        ("bn", "आमि काल आसब ।", "আমি কাল আসব।"),
        ("as", "मइ काइलै बजारलै याम ।", "মই কাইলৈ বজারলৈ যাম।"),
        ("as", "आजि केने आछ ?", "আজি কেনে আছ?"),
        ("en", "How are you ?", "How are you?"),
        ("en", "I don 't know , really .", "I don't know, really."),
        ("en", "He said \" yes \" ( loudly ) .", "He said \"yes\" (loudly)."),
        ("en", "It costs $ 5 .", "It costs $5."),
    ];
    for (language, output, expected) in cases {
        assert_eq!(postprocess(output, language, &[]), expected, "{language}: {output}");
    }
}

#[test]
fn placeholders_survive_translation_in_any_spelling_the_model_uses() {
    let prepared = prepare("Mail basanta@example.com at 10:30.", "en", "hi").unwrap();
    assert_eq!(prepared.segments[0].source, "Mail < ID1 > at < ID2 > .");
    // The model writes the placeholders back in its own way ("<ID1>", "[ID 2]").
    let text = finish(&prepared, &["<ID1> पर 10 [ID 2] मेल करें ।".to_string()]).unwrap();
    assert_eq!(text, "basanta@example.com पर 10 10:30 मेल करें।");
}

#[test]
fn text_is_split_into_sentences_and_reassembled_with_its_line_breaks() {
    let prepared = prepare("How are you? I am fine.\n\nBye!", "en", "bn").unwrap();
    let sources: Vec<&str> = prepared.segments.iter().map(|s| s.source.as_str()).collect();
    assert_eq!(sources, ["How are you ?", "I am fine .", "Bye !"]);
    assert_eq!(prepared.segments[1].separator, "\n\n");
    assert_eq!((prepared.source_tag.as_str(), prepared.target_tag.as_str()), ("eng_Latn", "ben_Beng"));
    let outputs = ["तुमि केमन आछ ?", "आमि भालो आछि ।", "बिदाय़ !"].map(String::from);
    assert_eq!(finish(&prepared, &outputs).unwrap(), "তুমি কেমন আছ? আমি ভালো আছি।\n\nবিদায়!");
}

#[test]
fn a_trailing_space_typed_after_a_word_is_kept() {
    let prepared = prepare("good morning ", "en", "hi").unwrap();
    assert_eq!(prepared.segments.len(), 1);
    assert_eq!(finish(&prepared, &["सुप्रभात".to_string()]).unwrap(), "सुप्रभात ");
    let prepared = prepare("good. ", "en", "hi").unwrap();
    assert_eq!(finish(&prepared, &["अच्छा ।".to_string()]).unwrap(), "अच्छा। ");
}

#[test]
fn blank_text_needs_no_model_call() {
    let prepared = prepare("", "en", "hi").unwrap();
    assert_eq!(prepared.segments.iter().map(|s| s.source.as_str()).collect::<Vec<_>>(), [""]);
    assert_eq!(finish(&prepared, &[String::new()]).unwrap(), "");
}

#[test]
fn unsupported_or_identical_languages_and_overlong_text_are_refused() {
    assert_eq!(prepare("hi", "en", "ta").unwrap_err(), TranslationError::UnsupportedLanguage("ta".into()));
    assert_eq!(prepare("hi", "hi-IN", "en").unwrap_err(), TranslationError::UnsupportedLanguage("hi-IN".into()));
    assert_eq!(prepare("hi", "hi", "hi").unwrap_err(), TranslationError::SameLanguage);
    assert_eq!(prepare(&"অ".repeat(MAX_INPUT_CHARS + 1), "as", "en").unwrap_err(), TranslationError::TooLong);
    assert!(prepare(&"অ".repeat(MAX_INPUT_CHARS), "as", "en").is_ok());
    let prepared = prepare("a. b", "en", "hi").unwrap();
    assert_eq!(finish(&prepared, &["x".to_string()]).unwrap_err(), TranslationError::OutputMismatch);
}

#[test]
fn transliteration_between_devanagari_and_bengali_script_round_trips_assamese_letters() {
    // ৰ (U+09F0) and ৱ (U+09F1) lie outside the shared range and pass through unchanged.
    let assamese = "ৰাতিপুৱা বজাৰ ১২";
    let devanagari = transliterate(assamese, "as", "hi");
    assert_eq!(devanagari, "ৰातिपुৱा बजाৰ १२");
    assert_eq!(transliterate(&devanagari, "hi", "as"), assamese);
    assert_eq!(transliterate("নমস্কাৰ। ॥", "bn", "hi"), "नमस्काৰ। ॥");
}
