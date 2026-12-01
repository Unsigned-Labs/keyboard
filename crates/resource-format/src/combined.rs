//! Dictionaries: AOSP LatinIME "combined" word lists (`.combined`, the text format of AOSP dicttool's
//! `CombinedInputOutput`, also used by OpenBoard, HeliBoard and FUTO word lists).
//!
//! ```text
//! dictionary=main:as,locale=as,description=Assamese words,date=1764460800,version=1
//!  word=আৰু,f=255
//!   bigram=কৰা,f=180
//!  word=fuck,f=120,possibly_offensive=true
//!  word=ain't,f=40,not_a_word=true
//! ```
//!
//! `f` (0–255) is a log-scale frequency. The pack manifest's `dictionary.frequency_scale` says how
//! many natural-log units one step is, so the engine ranks with `ln(count) ≈ f × scale`, the same
//! scale it uses for transliteration costs. Unknown attributes (AOSP's `flags`, `originalFreq`,
//! `historicalInfo`, …) are ignored; `shortcut=` lines are skipped.

use std::collections::{BTreeMap, HashMap};

use serde::{Deserialize, Serialize};

use crate::ValidationError;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Hash)]
#[serde(rename_all = "snake_case")]
pub enum DictionaryFlag {
    /// `possibly_offensive=true`: suggested only when the user allows offensive words.
    Offensive,
    /// `not_a_word=true`: never suggested.
    NoSuggest,
}

/// How dictionary words are compared, from the manifest's `dictionary` section.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct DictionaryOptions {
    /// Natural-log units per `f` step.
    pub frequency_scale: f64,
    /// Optional hashed JSON metadata preserving source counts beyond AOSP's 8-bit frequency.
    /// It cannot add words, pairs or flags to the standard word list.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub frequency_counts: Option<String>,
    /// `canonical`: an apostrophe between two letters of the pack's script (ASCII `'`, `’` or `ʼ`)
    /// is one character for lookups, so `নহ’লে` finds `নহ'লে`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub word_apostrophe: Option<WordApostrophe>,
    /// Which spellings count as the same word (romanized lists: `kemon`, `kemun`, `kaemon`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub spelling_key: Option<SpellingKey>,
    /// Id of the word list this one adds to (same language and script): while both are in use,
    /// its words, pairs and flags count as part of that list. Lets data under another licence
    /// (share-alike) ship as a separate, optional pack.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub extends: Option<String>,
}

/// A word's spelling key: the lower-cased word rewritten by `rules` in order. With
/// `collapse_repeats`, runs of one repeated letter collapse to one letter after every rule (and at
/// the end), so the first rule still sees doubled letters (`ee`) and later ones see `kyaa` as
/// `kya`. Words with equal keys are spellings of one word. A rule `[from, to]` replaces every
/// `from` left to right; a `from` starting with `^` or ending with `$` matches only at the start
/// or end of the word.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct SpellingKey {
    #[serde(default)]
    pub collapse_repeats: bool,
    pub rules: Vec<(String, String)>,
}

pub const MAX_SPELLING_RULES: usize = 128;

impl SpellingKey {
    pub fn validate(&self) -> Result<(), ValidationError> {
        if self.rules.len() > MAX_SPELLING_RULES {
            return Err(ValidationError::new("dictionary.spelling_key.rules", format!("at most {MAX_SPELLING_RULES} rules")));
        }
        if self.rules.is_empty() && !self.collapse_repeats {
            return Err(ValidationError::new("dictionary.spelling_key", "needs rules or collapse_repeats"));
        }
        for (i, (from, to)) in self.rules.iter().enumerate() {
            let path = format!("dictionary.spelling_key.rules[{i}]");
            let core = from.strip_prefix('^').unwrap_or(from);
            let core = core.strip_suffix('$').unwrap_or(core);
            let plain = |text: &str| text.chars().all(|c| c.is_alphabetic() && c.to_lowercase().eq(std::iter::once(c)));
            if core.is_empty() || !plain(core) || !plain(to) || core.chars().count() > 8 || to.chars().count() > 8 {
                return Err(ValidationError::new(path, "rules rewrite 1-8 lower-case letters (optional ^ or $) into 0-8 lower-case letters"));
            }
        }
        Ok(())
    }

    /// The key of `word` (see [`SpellingKey`]).
    pub fn key(&self, word: &str) -> String {
        let collapse = |text: String| -> String {
            if !self.collapse_repeats {
                return text;
            }
            let mut collapsed = String::with_capacity(text.len());
            for c in text.chars() {
                if !collapsed.ends_with(c) || !c.is_alphabetic() {
                    collapsed.push(c);
                }
            }
            collapsed
        };
        let mut text = word.to_lowercase();
        for (from, to) in &self.rules {
            let (start, rest) = match from.strip_prefix('^') { Some(rest) => (true, rest), None => (false, from.as_str()) };
            let (end, core) = match rest.strip_suffix('$') { Some(core) => (true, core), None => (false, rest) };
            text = collapse(match (start, end) {
                (false, false) => text.replace(core, to),
                (true, false) => match text.strip_prefix(core) { Some(tail) => format!("{to}{tail}"), None => text },
                (false, true) => match text.strip_suffix(core) { Some(head) => format!("{head}{to}"), None => text },
                (true, true) => if text == core { to.clone() } else { text },
            });
        }
        collapse(text)
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum WordApostrophe {
    Canonical,
}

/// A parsed word list. Counts are `round(exp(f × scale))`, so ratios match the source counts.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Dictionary {
    pub words: HashMap<String, u64>,
    #[serde(default, skip_serializing_if = "HashMap::is_empty")]
    pub bigrams: HashMap<String, HashMap<String, u64>>,
    #[serde(default, skip_serializing_if = "HashMap::is_empty")]
    pub flags: HashMap<String, Vec<DictionaryFlag>>,
}

pub const MAX_FOLLOWERS: usize = 512;
pub const MAX_PAIRS: usize = 250_000;

fn count(f: u32, scale: f64) -> u64 {
    ((f as f64 * scale).exp().round() as u64).max(1)
}

pub fn parse(text: &str, options: &DictionaryOptions) -> Result<Dictionary, ValidationError> {
    let path = "words.combined";
    if !(options.frequency_scale > 0.0 && options.frequency_scale <= 1.0) {
        return Err(ValidationError::new("dictionary.frequency_scale", "must be above 0 and at most 1"));
    }
    if let Some(key) = &options.spelling_key {
        key.validate()?;
    }
    let mut dictionary = Dictionary::default();
    let mut header = false;
    let mut current: Option<String> = None;
    let mut pairs = 0usize;
    let mut pending_bigrams: Vec<(String, String, u64, usize)> = Vec::new();
    for (n, line) in text.lines().enumerate() {
        let at = |message: String| ValidationError::new(format!("{path}:{}", n + 1), message);
        if line.trim().is_empty() || line.trim_start().starts_with('#') {
            continue;
        }
        let attrs: Vec<(&str, &str)> = line
            .trim()
            .split(',')
            .map(|a| a.split_once('=').unwrap_or((a, "")))
            .collect();
        let (tag, value) = attrs[0];
        if !header {
            if tag != "dictionary" {
                return Err(at("the first line must be the dictionary= header".into()));
            }
            header = true;
            continue;
        }
        let get = |name: &str| attrs.iter().find(|(k, _)| *k == name).map(|(_, v)| *v);
        let frequency = || -> Result<u32, ValidationError> {
            get("f")
                .and_then(|f| f.parse::<u32>().ok())
                .filter(|f| *f <= 255)
                .ok_or_else(|| at("f must be a number from 0 to 255".into()))
        };
        match tag {
            "word" => {
                if value.is_empty() || value.chars().any(char::is_whitespace) {
                    return Err(at("words must be non-empty and contain no spaces".into()));
                }
                let f = frequency()?;
                if dictionary.words.insert(value.to_string(), count(f, options.frequency_scale)).is_some() {
                    return Err(at(format!("duplicate word {value}")));
                }
                let mut flags = Vec::new();
                if get("possibly_offensive") == Some("true") {
                    flags.push(DictionaryFlag::Offensive);
                }
                if get("not_a_word") == Some("true") {
                    flags.push(DictionaryFlag::NoSuggest);
                }
                if !flags.is_empty() {
                    dictionary.flags.insert(value.to_string(), flags);
                }
                current = Some(value.to_string());
            }
            "bigram" => {
                let previous = current.clone().ok_or_else(|| at("bigram before any word".into()))?;
                if value.is_empty() || value.chars().any(char::is_whitespace) {
                    return Err(at("bigram words must be non-empty and contain no spaces".into()));
                }
                let f = frequency()?;
                pairs += 1;
                if pairs > MAX_PAIRS {
                    return Err(at(format!("at most {MAX_PAIRS} bigrams")));
                }
                pending_bigrams.push((previous, value.to_string(), count(f, options.frequency_scale), n + 1));
            }
            "shortcut" => {}
            other => return Err(at(format!("unknown line type {other:?}"))),
        }
    }
    if !header {
        return Err(ValidationError::new(path, "missing dictionary= header"));
    }
    if dictionary.words.is_empty() {
        return Err(ValidationError::new(path, "must contain at least one word"));
    }
    for (previous, next, count, line) in pending_bigrams {
        if !dictionary.words.contains_key(&next) {
            return Err(ValidationError::new(format!("{path}:{line}"), format!("bigram {next} is not a word in the list")));
        }
        let followers = dictionary.bigrams.entry(previous).or_default();
        followers.insert(next, count);
        if followers.len() > MAX_FOLLOWERS {
            return Err(ValidationError::new(format!("{path}:{line}"), format!("a word can have at most {MAX_FOLLOWERS} bigrams")));
        }
    }
    Ok(dictionary)
}

/// Apply optional source-count metadata only to entries already in the AOSP list, and only
/// within its frequency bin. This preserves exact ranking without defining a second lexicon.
pub fn apply_counts(dictionary: &mut Dictionary, bytes: &[u8], scale: f64) -> Result<(), ValidationError> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Counts {
        words: HashMap<String, u64>,
        #[serde(default)]
        bigrams: HashMap<String, HashMap<String, u64>>,
    }
    let counts: Counts = serde_json::from_slice(bytes)
        .map_err(|e| ValidationError::new("dictionary.frequency_counts", e.to_string()))?;
    let apply = |existing: Option<&mut u64>, source: u64| -> Result<(), ValidationError> {
        let existing = existing.ok_or_else(|| ValidationError::new("dictionary.frequency_counts", "unknown word or pair"))?;
        let quantised = count(((source as f64).ln() / scale).round().min(255.0) as u32, scale);
        if source == 0 || quantised != *existing {
            return Err(ValidationError::new("dictionary.frequency_counts", "count is outside its AOSP frequency bin"));
        }
        *existing = source;
        Ok(())
    };
    for (word, source) in counts.words { apply(dictionary.words.get_mut(&word), source)?; }
    for (previous, followers) in counts.bigrams {
        for (next, source) in followers {
            apply(dictionary.bigrams.get_mut(&previous).and_then(|m| m.get_mut(&next)), source)?;
        }
    }
    Ok(())
}

/// Write a word list in the combined format, most frequent first (ties alphabetical).
/// Returns the text and the scale to put in the manifest: the largest count gets `f=255`.
pub fn write(dictionary: &Dictionary, locale: &str, description: &str, version: u32) -> (String, f64) {
    let max = dictionary.words.values().copied().max().unwrap_or(1).max(2);
    let scale = (max as f64).ln() / 255.0;
    let f = |count: u64| ((count.max(1) as f64).ln() / scale).round().min(255.0) as u32;
    let mut words: Vec<(&String, &u64)> = dictionary.words.iter().collect();
    words.sort_by(|a, b| b.1.cmp(a.1).then(a.0.cmp(b.0)));
    let description = description.replace(',', " ");
    let mut out = format!("dictionary=main:{locale},locale={locale},description={description},version={version}\n");
    for (word, count) in words {
        out.push_str(&format!(" word={word},f={}", f(*count)));
        for flag in dictionary.flags.get(word).into_iter().flatten() {
            out.push_str(match flag {
                DictionaryFlag::Offensive => ",possibly_offensive=true",
                DictionaryFlag::NoSuggest => ",not_a_word=true",
            });
        }
        out.push('\n');
        if let Some(next) = dictionary.bigrams.get(word) {
            let sorted: BTreeMap<_, _> = next.iter().map(|(w, c)| (w, *c)).collect();
            let mut sorted: Vec<_> = sorted.into_iter().collect();
            sorted.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(b.0)));
            for (next, count) in sorted {
                out.push_str(&format!("  bigram={next},f={}\n", f(count)));
            }
        }
    }
    (out, scale)
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIST: &str = "dictionary=main:en,locale=en,description=Test,version=1\n word=hello,f=255\n  bigram=there,f=128\n word=there,f=128,originalFreq=128\n word=damn,f=60,possibly_offensive=true\n word=ain't,f=10,not_a_word=true\n  shortcut=is not,f=whitelist\n";

    fn options() -> DictionaryOptions {
        DictionaryOptions { frequency_scale: 0.05, frequency_counts: None, word_apostrophe: None, spelling_key: None, extends: None }
    }

    #[test]
    fn reads_words_bigrams_and_flags() {
        let d = parse(LIST, &options()).unwrap();
        assert_eq!(d.words["hello"], (255.0f64 * 0.05).exp().round() as u64);
        assert_eq!(d.words["hello"], 344_552);
        assert_eq!(d.words["there"], 602);
        assert_eq!(d.bigrams["hello"]["there"], 602);
        assert_eq!(d.flags["damn"], [DictionaryFlag::Offensive]);
        assert_eq!(d.flags["ain't"], [DictionaryFlag::NoSuggest]);
        assert!(!d.flags.contains_key("hello"));
    }

    #[test]
    fn rejects_bad_lines() {
        for (bad, why) in [
            (" word=a,f=1\n", "header"),
            ("dictionary=main:en\n word=a b,f=1\n", "space"),
            ("dictionary=main:en\n word=a,f=256\n", "f range"),
            ("dictionary=main:en\n word=a,f=1\n  bigram=b,f=1\n", "unknown bigram"),
            ("dictionary=main:en\n  bigram=b,f=1\n", "orphan bigram"),
            ("dictionary=main:en\n word=a,f=1\n word=a,f=2\n", "duplicate"),
            ("dictionary=main:en\n", "empty"),
        ] {
            assert!(parse(bad, &options()).is_err(), "{why}");
        }
    }

    #[test]
    fn source_counts_preserve_precision_inside_a_frequency_bin() {
        let original = Dictionary { words: HashMap::from([("hello".into(), 1000), ("there".into(), 999)]), ..Default::default() };
        let (text, scale) = write(&original, "en", "Test", 1);
        let mut back = parse(&text, &DictionaryOptions { frequency_scale: scale, frequency_counts: None, word_apostrophe: None, spelling_key: None, extends: None }).unwrap();
        assert_eq!(back.words["there"], 1000); // 8-bit quantisation loses this distinction.
        apply_counts(&mut back, br#"{"words":{"hello":1000,"there":999}}"#, scale).unwrap();
        assert_eq!(back.words, original.words);
    }

    #[test]
    fn source_counts_cannot_add_words_pairs_or_change_frequency_bins() {
        for bytes in [
            br#"{"words":{"unknown":100}}"#.as_slice(),
            br#"{"words":{"hello":1}}"#,
            br#"{"words":{"hello":0}}"#,
            br#"{"words":{},"bigrams":{"hello":{"unknown":100}}}"#,
            br#"{"words":{},"flags":{"hello":["offensive"]}}"#,
        ] {
            let mut dictionary = parse(LIST, &options()).unwrap();
            assert!(apply_counts(&mut dictionary, bytes, 0.05).is_err());
        }
    }

    fn key(rules: &[(&str, &str)], collapse_repeats: bool) -> SpellingKey {
        SpellingKey { collapse_repeats, rules: rules.iter().map(|(a, b)| (a.to_string(), b.to_string())).collect() }
    }

    #[test]
    fn spelling_keys_rewrite_in_order_then_collapse_repeated_letters() {
        let k = key(&[("ee", "i"), ("sh", "s"), ("a$", ""), ("^x", "s")], true);
        assert_eq!(k.key("Meeraa"), "mir");
        assert_eq!(k.key("kyaa"), k.key("kya"));
        assert_eq!(k.key("kya"), "ky");
        assert_eq!(k.key("shaadi"), "sadi");
        assert_eq!(k.key("xomoy"), "somoy");
        assert_eq!(k.key("axom"), "axom");
        assert_eq!(k.key("accha"), "ach");
        assert_eq!(key(&[], true).key("Kyaa"), "kya");
        assert_eq!(key(&[("a", "o")], false).key("baat"), "boot");
    }

    #[test]
    fn spelling_keys_are_bounded_lower_case_letter_rules() {
        assert!(key(&[("ph", "f"), ("a$", ""), ("^x", "")], true).validate().is_ok());
        for bad in [
            key(&[], false),
            key(&[("", "a")], true),
            key(&[("^$", "a")], true),
            key(&[("Ph", "f")], true),
            key(&[("p h", "f")], true),
            key(&[("ph", "F")], true),
            key(&[("abcdefghi", "a")], true),
            key(&[("a", "1")], true),
        ] {
            assert!(bad.validate().is_err(), "{bad:?}");
        }
        let many = SpellingKey { collapse_repeats: false, rules: vec![("a".into(), "b".into()); MAX_SPELLING_RULES + 1] };
        assert!(many.validate().is_err());
        let options = DictionaryOptions { spelling_key: Some(key(&[("Ph", "f")], false)), ..options() };
        assert!(parse(LIST, &options).is_err());
    }

    #[test]
    fn written_lists_read_back_with_the_same_ranking() {
        let mut d = Dictionary::default();
        for (w, c) in [("আৰু", 368_563u64), ("কৰা", 155_459), ("নদী", 2_310), ("কম", 19)] {
            d.words.insert(w.into(), c);
        }
        d.flags.insert("কম".into(), vec![DictionaryFlag::Offensive]);
        let (text, scale) = write(&d, "as", "Assamese words", 1);
        assert!(text.starts_with("dictionary=main:as,locale=as,description=Assamese words,version=1\n word=আৰু,f=255\n"));
        let back = parse(&text, &DictionaryOptions { frequency_scale: scale, frequency_counts: None, word_apostrophe: None, spelling_key: None, extends: None }).unwrap();
        for (w, c) in &d.words {
            let ratio = back.words[w] as f64 / *c as f64;
            assert!((0.97..1.03).contains(&ratio), "{w}: {} vs {c}", back.words[w]);
        }
        assert_eq!(back.flags["কম"], [DictionaryFlag::Offensive]);
    }
}
