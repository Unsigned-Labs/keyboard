//! Text processing around an IndicTrans2 translation model (`translation` packs with
//! `"preprocessing": "indictrans2"`).
//!
//! The model was trained on text processed by AI4Bharat's IndicProcessor (IndicTransToolkit,
//! MIT) on top of the Indic NLP Library (MIT) and sacremoses (MIT): punctuation and digit
//! normalisation, placeholders for e-mail addresses, URLs, numbers and handles, Moses
//! tokenisation for English, and for Indic text a script normaliser, a punctuation tokeniser and
//! transliteration of Bengali-script text into Devanagari (one shared Indic vocabulary). This is
//! a port of that processing so every platform feeds the model what it was trained on; the
//! model itself runs in the platform's native engine.
//!
//! [`prepare`] splits text into sentences and returns the model inputs; the engine translates
//! each `source` (SentencePiece + CTranslate2) and [`finish`] turns raw outputs into text.

use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::format::translation::indictrans2_tag;

/// Longest text accepted for one translation (characters).
pub const MAX_INPUT_CHARS: usize = 2000;

/// One sentence ready for the model.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Segment {
    /// Processed sentence, before SentencePiece. Empty for blank lines.
    pub source: String,
    /// Placeholder -> original text, restored after translation, in replacement order.
    pub placeholders: Vec<(String, String)>,
    /// Text that followed the sentence in the input (a space or line break), kept as is.
    pub separator: String,
}

/// Model input for a whole text.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Prepared {
    pub source_tag: String,
    pub target_tag: String,
    pub target: String,
    pub segments: Vec<Segment>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TranslationError {
    UnsupportedLanguage(String),
    SameLanguage,
    TooLong,
    OutputMismatch,
}

impl std::fmt::Display for TranslationError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::UnsupportedLanguage(l) => write!(f, "{l:?} isn't supported by IndicTrans2 processing"),
            Self::SameLanguage => write!(f, "source and target language are the same"),
            Self::TooLong => write!(f, "text longer than {MAX_INPUT_CHARS} characters"),
            Self::OutputMismatch => write!(f, "the engine returned a different number of segments"),
        }
    }
}

impl std::error::Error for TranslationError {}

/// Split `text` into sentences and process each for the model.
pub fn prepare(text: &str, source: &str, target: &str) -> Result<Prepared, TranslationError> {
    let source_tag = indictrans2_tag(source).ok_or_else(|| TranslationError::UnsupportedLanguage(source.into()))?;
    let target_tag = indictrans2_tag(target).ok_or_else(|| TranslationError::UnsupportedLanguage(target.into()))?;
    if source == target {
        return Err(TranslationError::SameLanguage);
    }
    if text.chars().count() > MAX_INPUT_CHARS {
        return Err(TranslationError::TooLong);
    }
    let segments = split_sentences(text)
        .into_iter()
        .map(|(sentence, separator)| {
            let (source, placeholders) = if sentence.trim().is_empty() {
                (String::new(), Vec::new())
            } else {
                preprocess(&sentence, source)
            };
            Segment { source, placeholders, separator }
        })
        .collect();
    Ok(Prepared { source_tag: source_tag.into(), target_tag: target_tag.into(), target: target.into(), segments })
}

/// Turn raw model outputs (one per segment, SentencePiece pieces already joined) into text.
pub fn finish(prepared: &Prepared, outputs: &[String]) -> Result<String, TranslationError> {
    if outputs.len() != prepared.segments.len() {
        return Err(TranslationError::OutputMismatch);
    }
    let mut text = String::new();
    for (segment, output) in prepared.segments.iter().zip(outputs) {
        if !segment.source.is_empty() {
            text.push_str(&postprocess(output, &prepared.target, &segment.placeholders));
        }
        text.push_str(&segment.separator);
    }
    Ok(text)
}

/* ------------------------------------------------------------------------------------------ */
/* Sentence splitting                                                                         */
/* ------------------------------------------------------------------------------------------ */

/// Sentences with the whitespace that followed them. A sentence ends at a line break, or at
/// `.?!।॥` followed by whitespace; the whitespace after a sentence is its separator.
fn split_sentences(text: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let mut sentence = String::new();
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        let ends = matches!(c, '.' | '?' | '!' | '।' | '॥') && chars.get(i + 1).is_some_and(|n| n.is_whitespace());
        if c == '\n' || ends {
            if c != '\n' {
                sentence.push(c);
                i += 1;
            }
            let mut separator = String::new();
            while i < chars.len() && chars[i].is_whitespace() {
                separator.push(chars[i]);
                i += 1;
            }
            out.push((std::mem::take(&mut sentence), separator));
            continue;
        }
        sentence.push(c);
        i += 1;
    }
    if !sentence.is_empty() || out.is_empty() {
        // Whitespace typed after the last word stays after its translation.
        let trimmed = sentence.trim_end().len();
        let separator = sentence.split_off(trimmed);
        out.push((sentence, separator));
    }
    out
}

/* ------------------------------------------------------------------------------------------ */
/* IndicProcessor                                                                             */
/* ------------------------------------------------------------------------------------------ */

fn re(pattern: &str) -> Regex {
    Regex::new(pattern).expect("valid pattern")
}

macro_rules! regex {
    ($pattern:expr) => {{
        static CELL: OnceLock<Regex> = OnceLock::new();
        CELL.get_or_init(|| re($pattern))
    }};
}

/// IndicProcessor `_punc_norm`.
fn punc_norm(text: &str) -> String {
    let mut t = text.replace('\r', "");
    t = regex!(r"\(\s*").replace_all(&t, "(").into_owned();
    t = regex!(r"\s*\)").replace_all(&t, ")").into_owned();
    t = regex!(r"\s:\s?").replace_all(&t, ":").into_owned();
    t = regex!(r"\s;\s?").replace_all(&t, ";").into_owned();
    t = regex!(r"[`´‘‚’]").replace_all(&t, "'").into_owned();
    t = regex!(r"[„“”«»]").replace_all(&t, "\"").into_owned();
    t = regex!(r"[–—]").replace_all(&t, "-").into_owned();
    t = t.replace(" %", "%");
    t = regex!(r" ([?!;])").replace_all(&t, "$1").into_owned();
    t = regex!(r"[ ]{2,}").replace_all(&t, " ").into_owned();
    t = regex!(r"\) ([\.!:?;,])").replace_all(&t, ")$1").into_owned();
    t = regex!(r"(\d) %").replace_all(&t, "$1%").into_owned();
    t = regex!(r#""([,\.]+)"#).replace_all(&t, "$1\"").into_owned();
    t = regex!(r"(\d) (\d)").replace_all(&t, "$1.$2").into_owned();
    t.trim().to_string()
}

/// Digits of the Indic and Arabic scripts IndicProcessor maps to ASCII.
const DIGIT_ZEROS: [u32; 10] = [0x09E6, 0x0AE6, 0x0CE6, 0x0966, 0x0660, 0xABF0, 0x0B66, 0x0A66, 0x1C50, 0x06F0];

fn ascii_digits(text: &str) -> String {
    text.chars()
        .map(|c| {
            let code = c as u32;
            for zero in DIGIT_ZEROS.iter().chain(std::iter::once(&0x0C66)) {
                if (*zero..*zero + 10).contains(&code) {
                    // IndicProcessor has no Telugu zero; its table maps Telugu 1-9 only.
                    if *zero == 0x0C66 && code == 0x0C66 {
                        return c;
                    }
                    return char::from(b'0' + (code - zero) as u8);
                }
            }
            c
        })
        .collect()
}

/// Spellings of a placeholder the model may produce, as IndicProcessor restores them.
fn placeholder_variants(serial: usize) -> Vec<String> {
    const FAILURE_CASES: [&str; 21] = [
        "آی ڈی ", "ꯑꯥꯏꯗꯤ", "आईडी", "आई . डी . ", "आई . डी .", "आई. डी. ", "आई. डी.", "आय. डी. ", "आय. डी.", "आय . डी . ",
        // IndicProcessor's list concatenates the next two literals (a missing comma upstream).
        "आय . डी .आइ . डी . ", "आइ . डी .", "आइ. डी. ", "आइ. डी.", "ऐटि", "آئی ڈی ", "ᱟᱭᱰᱤ ᱾", "आयडी", "ऐडि", "आइडि", "ᱟᱭᱰᱤ",
    ];
    let n = serial;
    let mut v = vec![
        format!("<ID{n}>"), format!("< ID{n} >"), format!("[ID{n}]"), format!("[ ID{n} ]"), format!("[ID {n}]"),
        format!("<ID{n}]"), format!("< ID{n}]"), format!("<ID{n} ]"),
        format!("<id{n}>"), format!("< id{n} >"), format!("[id{n}]"), format!("[ id{n} ]"), format!("[id {n}]"),
        format!("<id{n}]"), format!("< id{n}]"), format!("<id{n} ]"),
    ];
    for case in FAILURE_CASES {
        v.extend([
            format!("<{case}{n}>"), format!("< {case}{n} >"), format!("< {case} {n} >"), format!("<{case} {n}]"),
            format!("< {case} {n} ]"), format!("[{case}{n}]"), format!("[{case} {n}]"), format!("[ {case}{n} ]"),
            format!("[ {case} {n} ]"), format!("{case} {n}"), format!("{case}{n}"),
        ]);
    }
    v
}

/// The URL pattern without look-around: `(?<![\w/.])` and `(?!\.\w+)\b` are checked by hand.
fn url_matches(text: &str) -> Vec<String> {
    let pattern = regex!(r"\b(?:(?:https?|ftp)://)?(?:[\w-]+\.)+[\w/\-?#&=%.]*[\w/\-?#&=%]");
    let mut found = Vec::new();
    for m in pattern.find_iter(text) {
        let before = text[..m.start()].chars().next_back();
        if before.is_some_and(|c| c.is_alphanumeric() || c == '_' || c == '/' || c == '.') {
            continue;
        }
        let mut s = m.as_str();
        // The match must not end right before ".word" and must end at a word boundary.
        while let Some(stripped) = s.strip_suffix(|c: char| !(c.is_alphanumeric() || c == '_')) {
            s = stripped;
        }
        if s.is_empty() || !s.contains('.') {
            continue;
        }
        let rest = &text[m.start() + s.len()..];
        if regex!(r"^\.\w").is_match(rest) {
            continue;
        }
        found.push(s.to_string());
    }
    found
}

/// IndicProcessor `_wrap_with_placeholders`, numbering matches in order of appearance.
fn wrap_with_placeholders(text: &str) -> (String, Vec<(String, String)>) {
    let mut text = text.to_string();
    let mut map = Vec::new();
    let mut serial = 1;
    let email = regex!(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Z|a-z]{2,}");
    let numeral = regex!(
        r"(~?\d+\.?\d*\s?%?\s?-?\s?~?\d+\.?\d*\s?%|~?\d+%|\d+[-/.,:']\d+[-/.,:'+]\d+(?:\.\d+)?|\d+[-/.:'+]\d+(?:\.\d+)?)"
    );
    let other = regex!(r"[A-Za-z0-9]*[#|@]\w+");
    for kind in 0..4 {
        let mut matches: Vec<String> = match kind {
            0 => email.find_iter(&text).map(|m| m.as_str().to_string()).collect(),
            1 => url_matches(&text),
            2 => numeral.find_iter(&text).map(|m| m.as_str().to_string()).collect(),
            _ => other.find_iter(&text).map(|m| m.as_str().to_string()).collect(),
        };
        let mut seen = std::collections::HashSet::new();
        matches.retain(|m| seen.insert(m.clone()));
        for found in matches {
            if kind == 1 && found.replace('.', "").chars().count() < 4 {
                continue;
            }
            if kind == 2 && found.replace([' ', '.', ':'], "").chars().count() < 4 {
                continue;
            }
            for variant in placeholder_variants(serial) {
                map.push((variant, found.clone()));
            }
            text = text.replace(&found, &format!("<ID{serial}>"));
            serial += 1;
        }
    }
    let text = regex!(r"\s+").replace_all(&text, " ").replace(">/", ">").replace("]/", "]");
    (text, map)
}

/// IndicProcessor `_preprocess` for one sentence; returns the processed text and placeholders.
fn preprocess(sentence: &str, language: &str) -> (String, Vec<(String, String)>) {
    let text = punc_norm(sentence);
    let (text, placeholders) = wrap_with_placeholders(&ascii_digits(&text));
    let processed = if language == "en" {
        moses_tokenize(&moses_punct_normalize(text.trim())).join(" ")
    } else {
        let normalized = indic_normalize(text.trim(), language);
        let joined = trivial_tokenize(&normalized).join(" ");
        transliterate(&joined, language, "hi").replace(" ् ", "्")
    };
    (processed.trim().to_string(), placeholders)
}

/// IndicProcessor `_postprocess`.
fn postprocess(output: &str, language: &str, placeholders: &[(String, String)]) -> String {
    let mut text = output.to_string();
    for (key, value) in placeholders {
        text = text.replace(key.as_str(), value);
    }
    if language == "en" {
        let tokens: Vec<&str> = text.split(' ').collect();
        moses_detokenize(&tokens)
    } else {
        trivial_detokenize(&transliterate(&text, "hi", language))
    }
}

/* ------------------------------------------------------------------------------------------ */
/* Indic NLP Library                                                                          */
/* ------------------------------------------------------------------------------------------ */

fn script_start(language: &str) -> Option<u32> {
    match language {
        "hi" => Some(0x0900),
        "as" | "bn" => Some(0x0980),
        _ => None,
    }
}

/// UnicodeIndicTransliterator: map the coordinated range (offsets 0x00-0x6f, except the
/// dandas) between Brahmic script blocks.
pub fn transliterate(text: &str, from: &str, to: &str) -> String {
    let (Some(a), Some(b)) = (script_start(from), script_start(to)) else { return text.to_string() };
    text.chars()
        .map(|c| {
            let code = c as u32;
            if code >= a && code <= a + 0x6f && c != '\u{0964}' && c != '\u{0965}' {
                char::from_u32(b + (code - a)).unwrap_or(c)
            } else {
                c
            }
        })
        .collect()
}

/// IndicNormalizerFactory normalisers for Devanagari (hi) and Bengali script (as, bn) with the
/// IndicProcessor defaults (no nukta removal, nasals untouched).
fn indic_normalize(text: &str, language: &str) -> String {
    let mut t = text.to_string();
    for (from, to) in [("\u{FEFF}", ""), ("\u{FFFE}", ""), ("\u{2060}", ""), ("\u{00AD}", ""), ("\u{200B}", " "), ("\u{00A0}", " "),
        ("\u{200C}", ""), ("\u{200D}", "")]
    {
        t = t.replace(from, to);
    }
    for (from, to) in [("\u{FEFF}", ""), ("„", "\""), ("“", "\""), ("”", "\""), ("–", "-"), ("—", " - "), ("´", "'"), ("‘", "'"),
        ("‚", "'"), ("’", "'"), ("''", "\""), ("´´", "\""), ("…", "...")]
    {
        t = t.replace(from, to);
    }
    if language == "hi" {
        for (from, to) in [("\u{0972}", "\u{090f}"), ("\u{0929}", "\u{0928}\u{093C}"), ("\u{0931}", "\u{0930}\u{093C}"),
            ("\u{0934}", "\u{0933}\u{093C}"), ("\u{0958}", "\u{0915}\u{093C}"), ("\u{0959}", "\u{0916}\u{093C}"),
            ("\u{095A}", "\u{0917}\u{093C}"), ("\u{095B}", "\u{091C}\u{093C}"), ("\u{095C}", "\u{0921}\u{093C}"),
            ("\u{095D}", "\u{0922}\u{093C}"), ("\u{095E}", "\u{092B}\u{093C}"), ("\u{095F}", "\u{092F}\u{093C}"), ("|", "\u{0964}")]
        {
            t = t.replace(from, to);
        }
        t = regex!(r"([\x{0900}-\x{097f}]):").replace_all(&t, "$1\u{0903}").into_owned();
    } else {
        for (from, to) in [("\u{09dc}", "\u{09a1}\u{09BC}"), ("\u{09dd}", "\u{09a2}\u{09BC}"), ("\u{09df}", "\u{09af}\u{09BC}"),
            ("\u{09e4}", "\u{0964}"), ("\u{09e5}", "\u{0965}"), ("|", "\u{0964}"), ("\u{09f7}", "\u{0964}"),
            ("\u{09c7}\u{09be}", "\u{09cb}"), ("\u{09c7}\u{09d7}", "\u{09cc}")]
        {
            t = t.replace(from, to);
        }
        t = regex!(r"([\x{0980}-\x{09ff}]):").replace_all(&t, "$1\u{0983}").into_owned();
    }
    t
}

const ASCII_PUNCTUATION: &str = r##"!"#$%&'()*+,-./:;<=>?@[\]^_`{|}~"##;

/// `indic_tokenize.trivial_tokenize` for Brahmic scripts.
fn trivial_tokenize(text: &str) -> Vec<String> {
    let mut spaced = String::new();
    for c in text.replace('\t', " ").chars() {
        if ASCII_PUNCTUATION.contains(c) || matches!(c, '\u{0964}' | '\u{0965}' | '\u{AAF1}' | '\u{AAF0}' | '\u{ABEB}'..='\u{ABEF}' | '\u{1C7E}' | '\u{1C7F}') {
            spaced.push(' ');
            spaced.push(c);
            spaced.push(' ');
        } else {
            spaced.push(c);
        }
    }
    let s = regex!(r"[ ]+").replace_all(&spaced, " ").trim_matches(' ').to_string();
    let s = join_number_sequences(&s);
    s.split(' ').map(str::to_string).collect()
}

fn join_number_sequences(s: &str) -> String {
    regex!(r"([0-9]+ [,.:/] )+[0-9]+").replace_all(s, |c: &regex::Captures| c[0].replace(' ', "")).into_owned()
}

/// `indic_detokenize.trivial_detokenize`.
fn trivial_detokenize(text: &str) -> String {
    let mut s = join_number_sequences(text);
    s = regex!(r"[ ]([-/\\])[ ]").replace_all(&s, "$1").into_owned();
    s = regex!(r"[ ]([!%)\]},.:;>?\x{0964}\x{0965}])").replace_all(&s, "$1").into_owned();
    s = regex!(r"([#$(\[{<@])[ ]").replace_all(&s, "$1").into_owned();
    for quote in ['\'', '"', '`'] {
        let mut out = String::new();
        let mut count = 0;
        for c in s.chars() {
            if c == quote {
                out.push_str(if count % 2 == 0 { "@RA" } else { "@LA" });
                count += 1;
            } else {
                out.push(c);
            }
        }
        let q = quote.to_string();
        s = out.replace("@RA ", &q).replace(" @LA", &q).replace("@RA", &q).replace("@LA", &q);
    }
    s
}

/* ------------------------------------------------------------------------------------------ */
/* Moses (sacremoses) for English                                                             */
/* ------------------------------------------------------------------------------------------ */

/// MosesPunctNormalizer("en") with sacremoses' defaults.
fn moses_punct_normalize(text: &str) -> String {
    let mut t = text.to_string();
    let rules: [(&Regex, &str); 34] = [
        (regex!(r"\r"), ""),
        (regex!(r"\("), " ("),
        (regex!(r"\)"), ") "),
        (regex!(r" +"), " "),
        (regex!(r"\) ([.!:?;,])"), ")$1"),
        (regex!(r"\( "), "("),
        (regex!(r" \)"), ")"),
        (regex!(r"(\d) %"), "${1}%"),
        (regex!(r" :"), ":"),
        (regex!(r" ;"), ";"),
        (regex!(r"`"), "'"),
        (regex!(r"''"), " \" "),
        (regex!(r"„"), "\""),
        (regex!(r"“"), "\""),
        (regex!(r"”"), "\""),
        (regex!(r"–"), "-"),
        (regex!(r"—"), " - "),
        (regex!(r" +"), " "),
        (regex!(r"´"), "'"),
        (regex!(r"([a-zA-Z])‘([a-zA-Z])"), "$1'$2"),
        (regex!(r"([a-zA-Z])’([a-zA-Z])"), "$1'$2"),
        (regex!(r"‘"), "'"),
        (regex!(r"‚"), "'"),
        (regex!(r"’"), "'"),
        (regex!(r"''"), "\""),
        (regex!(r"´´"), "\""),
        (regex!(r"…"), "..."),
        (regex!("\u{00A0}«\u{00A0}|«\u{00A0}|«|\u{00A0}»\u{00A0}|\u{00A0}»|»"), "\""),
        (regex!("\u{00A0}%"), "%"),
        (regex!("\u{00A0}:"), ":"),
        (regex!("\u{00A0}\\?"), "?"),
        (regex!("\u{00A0}!"), "!"),
        (regex!(r#""([,.]+)"#), "$1\""),
        (regex!("(\\d)\u{00A0}(\\d)"), "$1.$2"),
    ];
    for (pattern, replacement) in rules {
        t = pattern.replace_all(&t, replacement).into_owned();
    }
    for (from, to) in [("nº\u{00A0}", "nº "), ("\u{00A0}ºC", " ºC"), ("\u{00A0}cm", " cm"), ("\u{00A0};", ";"), (",\u{00A0}", ", ")] {
        t = t.replace(from, to);
    }
    regex!(r" +").replace_all(&t, " ").into_owned()
}

/// English abbreviations whose period does not end a sentence (our own list).
const NONBREAKING: [&str; 52] = [
    "Mr", "Mrs", "Ms", "Dr", "Prof", "Sr", "Jr", "St", "Mt", "Gen", "Col", "Capt", "Lt", "Sgt", "Gov", "Sen", "Rep", "Rev", "Hon",
    "Inc", "Ltd", "Co", "Corp", "vs", "etc", "e.g", "i.e", "approx", "Jan", "Feb", "Mar", "Apr", "Jun", "Jul", "Aug", "Sep", "Sept",
    "Oct", "Nov", "Dec", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun", "Ave", "Blvd", "Rd", "Dept", "Univ",
];
/// Abbreviations that keep their period only before a number ("No. 5").
const NUMERIC_ONLY: [&str; 4] = ["No", "Nos", "Art", "pp"];

fn is_alpha(c: char) -> bool {
    c.is_alphabetic() || matches!(c, '\u{094D}' | '\u{09CD}' | '\u{093C}' | '\u{09BC}')
}

/// MosesTokenizer("en").tokenize(escape=False).
fn moses_tokenize(text: &str) -> Vec<String> {
    let mut t = regex!(r"\s+").replace_all(text, " ").into_owned();
    t = regex!(r"[\x00-\x1f]").replace_all(&t, "").into_owned();
    t = t.trim().to_string();
    // Pad everything that isn't alphanumeric, whitespace or . ' ` , -
    let mut padded = String::new();
    for c in t.chars() {
        if is_alpha(c) || c.is_numeric() || c.is_whitespace() || matches!(c, '.' | '\'' | '`' | ',' | '-') {
            padded.push(c);
        } else {
            padded.push(' ');
            padded.push(c);
            padded.push(' ');
        }
    }
    t = padded;
    // Multi-dots stay together.
    let len = t.len();
    t = regex!(r"\.{2,}")
        .replace_all(&t, |c: &regex::Captures| {
            let Some(m) = c.get(0) else { return String::new() };
            let marker = format!(" {}MULTI", "DOT".repeat(m.len()));
            if m.end() < len { marker + " " } else { marker }
        })
        .into_owned();
    // Commas, except inside numbers.
    t = regex!(r"([^\p{N}]),").replace_all(&t, "$1 , ").into_owned();
    t = regex!(r",([^\p{N}])").replace_all(&t, " , $1").into_owned();
    t = regex!(r"(\p{N}),$").replace_all(&t, "$1 , ").into_owned();
    // English apostrophes.
    t = regex!(r"([^\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])'([^\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])")
        .replace_all(&t, "$1 ' $2")
        .into_owned();
    t = regex!(r"([^\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}\p{N}])'([\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])")
        .replace_all(&t, "$1 ' $2")
        .into_owned();
    t = regex!(r"([\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])'([^\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])")
        .replace_all(&t, "$1 ' $2")
        .into_owned();
    t = regex!(r"([\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])'([\p{Alphabetic}\x{094D}\x{09CD}\x{093C}\x{09BC}])")
        .replace_all(&t, "$1 '$2")
        .into_owned();
    t = regex!(r"(\p{N})'(s)").replace_all(&t, "$1 '$2").into_owned();
    // Periods ending a token, unless an abbreviation.
    let tokens: Vec<String> = t.split_whitespace().map(str::to_string).collect();
    let mut out = Vec::with_capacity(tokens.len());
    for (i, token) in tokens.iter().enumerate() {
        let Some(prefix) = token.strip_suffix('.').filter(|p| !p.is_empty()) else {
            out.push(token.clone());
            continue;
        };
        let next = tokens.get(i + 1);
        let keep = (prefix.contains('.') && prefix.chars().any(is_alpha))
            || NONBREAKING.contains(&prefix)
            || (prefix.chars().count() == 1 && prefix.chars().all(|c| c.is_uppercase()))
            || next.is_some_and(|n| n.chars().next().is_some_and(|c| c.is_lowercase()))
            || (NUMERIC_ONLY.contains(&prefix) && next.is_some_and(|n| n.starts_with(|c: char| c.is_ascii_digit())));
        out.push(if keep { token.clone() } else { format!("{prefix} .") });
    }
    t = regex!(r"\s+").replace_all(&out.join(" "), " ").trim().to_string();
    t = regex!(r"\.' ?$").replace_all(&t, " . ' ").into_owned();
    t = regex!(r"(?:DOT)+MULTI").replace_all(&t, |c: &regex::Captures| ".".repeat((c[0].len() - 5) / 3)).into_owned();
    t.split_whitespace().map(str::to_string).collect()
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum QuoteState {
    Closed,
    Open,
}

impl QuoteState {
    fn toggle(self) -> Self {
        match self {
            Self::Closed => Self::Open,
            Self::Open => Self::Closed,
        }
    }
}

enum TokenClass {
    PrefixAttach,
    SuffixAttach,
    Quote,
    Word,
}

/// MosesDetokenizer("en").detokenize.
fn moses_detokenize(tokens: &[&str]) -> String {
    let tokens: Vec<&str> = tokens.iter().copied().filter(|t| !t.is_empty()).collect();
    let mut quotes: std::collections::HashMap<String, QuoteState> = std::collections::HashMap::new();
    let mut text = String::new();
    let mut prepend = " ";
    for (i, token) in tokens.iter().enumerate() {
        let token = *token;
        let class = if token.chars().all(|c| matches!(c, '$' | '£' | '€' | '¥' | '₹' | '¢' | '(' | '[' | '{' | '¿' | '¡')) {
            TokenClass::PrefixAttach
        } else if token.chars().all(|c| matches!(c, ',' | '.' | '?' | '!' | ':' | ';' | '\\' | '%' | '}' | ']' | ')'))
            || (i > 0 && token.starts_with('\'') && token.chars().nth(1).is_some_and(is_alpha))
        {
            TokenClass::SuffixAttach
        } else if token.chars().all(|c| matches!(c, '\'' | '"' | '„' | '“' | '`')) {
            TokenClass::Quote
        } else {
            TokenClass::Word
        };
        match class {
            TokenClass::PrefixAttach => {
                text.push_str(prepend);
                text.push_str(token);
                prepend = "";
            }
            TokenClass::SuffixAttach => {
                text.push_str(token);
                prepend = " ";
            }
            TokenClass::Quote => {
                let key = if token.chars().all(|c| matches!(c, '„' | '“' | '”')) { "\"".to_string() } else { token.to_string() };
                let state = quotes.entry(key).or_insert(QuoteState::Closed);
                match *state {
                    QuoteState::Closed => {
                        if token == "'" && i > 0 && tokens[i - 1].ends_with('s') {
                            text.push_str(token);
                            prepend = " ";
                        } else {
                            text.push_str(prepend);
                            text.push_str(token);
                            prepend = "";
                            *state = state.toggle();
                        }
                    }
                    QuoteState::Open => {
                        text.push_str(token);
                        prepend = " ";
                        *state = state.toggle();
                    }
                }
            }
            TokenClass::Word => {
                text.push_str(prepend);
                text.push_str(token);
                prepend = " ";
            }
        }
    }
    regex!(r" {2,}").replace_all(&text, " ").trim().to_string()
}

#[cfg(test)]
#[path = "translation_tests.rs"]
mod tests;
