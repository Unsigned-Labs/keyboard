//! Several spellings for what the user typed, ranked by a dictionary.
//!
//! The deterministic transliterator turns `tumi` into exactly one string. People type loosely,
//! though: lower case for retroflex letters (`t` for ট), one `i` for ঈ, no inherent vowel between
//! consonants. This module walks every reading of the input under those relaxations, keeps the
//! readings a dictionary word can still start with, and ranks the finished words by how common
//! they are. Each relaxation costs a point, so exact readings win unless a loose one is a much
//! more common word; leaving out an optional sign (the chandrabindu) costs half a point.

use std::collections::{HashMap, HashSet};

use serde::Serialize;

use crate::dictionary::Dictionary;
use crate::types::TransliterationSchema;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum CandidateKind {
    /// A dictionary word that matches the whole input.
    Word,
    /// The exact transliteration of the input.
    Transliteration,
    /// A longer dictionary word that starts like the input.
    Completion,
    /// The input as typed, for Latin-script words.
    Latin,
    /// The word as typed with a style's own letters on the keys, not in its word list.
    Typed,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Candidate {
    pub text: String,
    pub kind: CandidateKind,
}

#[derive(Clone, Copy, PartialEq)]
enum Category {
    Consonant,
    Vowel,
    VowelMark,
    Other,
    Combination,
}

struct Entry {
    output: String,
    category: Category,
    /// Characters to match in the input.
    key: Vec<char>,
    /// Typed spelling in the schema, for `joined_consonants_after`.
    roman: String,
    /// 0 when the key is the schema's own spelling, more for a loosened one.
    cost: u32,
    /// The key is one of the scheme's `loose` spellings.
    loose: bool,
}

/// Precomputed lookup tables for one transliteration schema.
pub struct CandidateModel {
    entries: Vec<Entry>,
    by_first: HashMap<char, Vec<usize>>,
    vowel_marks: HashMap<String, String>,
    holonto: String,
    joined_before: HashMap<String, String>,
    joined_after: HashMap<String, String>,
    /// Signs a reading may add without a keystroke (the scheme's `optional_signs`).
    optional_signs: Vec<String>,
}

const BEAM: usize = 96;
/// Costs are counted in half points: a relaxation (case, doubled letter, loose spelling, left-out
/// inherent vowel) is a point, a left-out optional sign half of one.
const POINT: u32 = 2;
const HALF_POINT: u32 = 1;
const MAX_COST: u32 = 4 * POINT;
/// Natural-log count units per half point (2.0 per point).
const COST_WEIGHT: f64 = 1.0;
const COMPLETION_PENALTY: f64 = 1.5;

type Reading = (String, u32);

fn collapse_repeats(s: &str) -> String {
    let mut out = String::new();
    for c in s.chars() {
        if !out.ends_with(c) {
            out.push(c);
        }
    }
    out
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
enum SyllableTail {
    Other = 0,
    Consonant = 1,
}

impl CandidateModel {
    pub fn new(schema: &TransliterationSchema) -> Self {
        let mut entries = Vec::new();
        let mut seen = HashSet::new();
        // `loose`: 0 for the scheme's own spellings, a point for its `loose` ones.
        let mut add = |output: &str, category: Category, roman: &str, loose: u32, entries: &mut Vec<Entry>| {
            if roman.is_empty() {
                return;
            }
            let lower = roman.to_lowercase();
            let mut keys = vec![(roman.to_string(), loose)];
            // A loose spelling is already a relaxation: it isn't loosened further.
            if loose == 0 {
                keys.push((lower.clone(), POINT));
                keys.push((collapse_repeats(&lower), POINT));
                // Signs spelt with several letters (`ng` for the anusvara) are often typed with
                // the first letter only: `hain` for हैं.
                if category == Category::Other && lower.chars().count() > 1 {
                    keys.push((lower.chars().take(1).collect(), POINT));
                }
            }
            for (key, cost) in keys {
                if seen.insert((output.to_string(), category as u8, key.clone())) {
                    entries.push(Entry {
                        output: output.to_string(),
                        category,
                        key: key.chars().collect(),
                        roman: roman.to_string(),
                        cost,
                        loose: loose > 0,
                    });
                }
            }
        };

        for (map, category) in [
            (&schema.consonants, Category::Consonant),
            (&schema.vowels, Category::Vowel),
            (&schema.vowel_marks, Category::VowelMark),
            (&schema.special_char, Category::Other),
            (&schema.digits, Category::Other),
        ] {
            let mut sorted: Vec<_> = map.iter().collect();
            sorted.sort();
            for (output, romans) in sorted {
                for roman in romans {
                    add(output, category, roman, 0, &mut entries);
                }
            }
        }
        let mut combos: Vec<_> = schema.exceptions.special_combinations.iter().collect();
        combos.sort();
        for (roman, output) in combos {
            add(output, Category::Combination, roman, 0, &mut entries);
        }
        // A loose spelling reads as its output in that output's own category.
        let mut loose: Vec<_> = schema.loose.iter().collect();
        loose.sort();
        for (output, romans) in loose {
            let category = if schema.consonants.contains_key(output) {
                Category::Consonant
            } else if schema.vowels.contains_key(output) {
                Category::Vowel
            } else if schema.vowel_marks.contains_key(output) {
                Category::VowelMark
            } else if schema.special_char.contains_key(output) || schema.digits.contains_key(output) {
                Category::Other
            } else {
                Category::Combination
            };
            for roman in romans {
                add(output, category, roman, POINT, &mut entries);
            }
        }

        let mut by_first: HashMap<char, Vec<usize>> = HashMap::new();
        for (i, e) in entries.iter().enumerate() {
            by_first.entry(e.key[0]).or_default().push(i);
        }

        // Same rule as the transliterator: a vowel after a consonant becomes the vowel sign whose
        // spellings include the vowel's first spelling.
        let mut marks: Vec<_> = schema.vowel_marks.iter().collect();
        marks.sort();
        let mut vowel_marks = HashMap::new();
        for (vowel, romans) in &schema.vowels {
            if let Some(first) = romans.first() {
                if let Some((mark, _)) = marks.iter().find(|(_, r)| r.contains(first)) {
                    vowel_marks.insert(vowel.clone(), (*mark).clone());
                }
            }
        }

        Self {
            entries,
            by_first,
            vowel_marks,
            holonto: schema.exceptions.explicit_holonto.clone(),
            joined_before: schema.exceptions.joined_consonants_before.clone(),
            joined_after: schema.exceptions.joined_consonants_after.clone(),
            optional_signs: schema.optional_signs.clone(),
        }
    }

    fn matches(&self, raw: &[char], lower: &[char], i: usize) -> Vec<&Entry> {
        let mut firsts = vec![raw[i]];
        if lower[i] != raw[i] {
            firsts.push(lower[i]);
        }
        firsts
            .into_iter()
            .filter_map(|c| self.by_first.get(&c))
            .flatten()
            .map(|&idx| &self.entries[idx])
            .filter(|e| {
                let end = i + e.key.len();
                end <= raw.len()
                    && if e.cost == 0 {
                        raw[i..end] == e.key[..]
                    } else {
                        lower[i..end] == e.key[..]
                    }
            })
            .collect()
    }

    fn consonant_at(&self, raw: &[char], lower: &[char], i: usize) -> bool {
        i < raw.len()
            && self
                .matches(raw, lower, i)
                .iter()
                .any(|e| e.category == Category::Consonant)
    }

    /// Ways to write one matched entry, as (text, extra cost, ends in a consonant).
    fn emit(
        &self,
        e: &Entry,
        prev_consonant: bool,
        next_is_consonant: bool,
    ) -> Vec<(String, u32, bool)> {
        let mut out = Vec::new();
        match e.category {
            Category::Consonant => {
                let letter = if next_is_consonant {
                    self.joined_before.get(&e.output).unwrap_or(&e.output)
                } else {
                    &e.output
                };
                if prev_consonant {
                    if let Some(joined) = self.joined_after.get(&e.roman) {
                        out.push((format!("{}{}", self.holonto, joined), 0, true));
                    }
                    out.push((format!("{}{letter}", self.holonto), 0, true));
                    // The inherent vowel between the two consonants was left out.
                    out.push((letter.clone(), POINT, true));
                } else {
                    out.push((letter.clone(), 0, true));
                }
            }
            // A loose spelling of a vowel letter stands for the letter only; after a consonant
            // just the vowel signs' own loose spellings apply (`a` for অ must not make the
            // inherent vowel of `bisa`).
            Category::Vowel if prev_consonant && e.loose => {}
            Category::Vowel => {
                let text = match self.vowel_marks.get(&e.output) {
                    Some(mark) if prev_consonant => mark.clone(),
                    _ => e.output.clone(),
                };
                out.push((text, 0, false));
            }
            Category::VowelMark => {
                if prev_consonant {
                    out.push((e.output.clone(), 0, false));
                }
            }
            Category::Other => out.push((e.output.clone(), 0, false)),
            Category::Combination => out.push((e.output.clone(), 0, true)),
        }
        out
    }

    /// Every reading of `input` with its cost, cheapest first. With a dictionary, only readings
    /// that some dictionary word starts with are followed.
    fn readings(&self, input: &str, dictionary: Option<&Dictionary>) -> Vec<Reading> {
        let raw: Vec<char> = input.chars().collect();
        let lower: Vec<char> = raw
            .iter()
            .map(|c| c.to_lowercase().next().unwrap_or(*c))
            .collect();
        let n = raw.len();
        let mut states: Vec<HashMap<(String, SyllableTail), u32>> = vec![HashMap::new(); n + 1];
        states[0].insert((String::new(), SyllableTail::Other), 0);
        let mut scratch = String::new();
        let mut ch_buf = [0u8; 4];

        for i in 0..n {
            let mut here: Vec<((String, SyllableTail), u32)> =
                std::mem::take(&mut states[i]).into_iter().collect();
            here.sort_by(|a, b| a.1.cmp(&b.1).then_with(|| a.0.cmp(&b.0)));
            here.truncate(BEAM);

            let entries = self.matches(&raw, &lower, i);
            for ((text, tail), cost) in here {
                let prev_consonant = tail == SyllableTail::Consonant;
                let mut push = |next: usize, piece: &str, suffix: &str, extra: u32, next_tail: SyllableTail| {
                    let total = cost + extra;
                    if total > MAX_COST {
                        return;
                    }
                    scratch.clear();
                    scratch.push_str(&text);
                    scratch.push_str(piece);
                    scratch.push_str(suffix);
                    if let Some(dict) = dictionary {
                        if !scratch.is_empty() && !dict.has_prefix(&scratch) {
                            return;
                        }
                    }
                    let slot = states[next]
                        .entry((scratch.clone(), next_tail))
                        .or_insert(u32::MAX);
                    *slot = (*slot).min(total);
                };
                if entries.is_empty() {
                    let s = raw[i].encode_utf8(&mut ch_buf);
                    push(i + 1, s, "", 0, SyllableTail::Other);
                    continue;
                }
                for e in &entries {
                    let next = i + e.key.len();
                    let next_is_consonant = self.consonant_at(&raw, &lower, next);
                    for (piece, extra, consonant) in self.emit(e, prev_consonant, next_is_consonant)
                    {
                        let next_tail = if consonant { SyllableTail::Consonant } else { SyllableTail::Other };
                        // Consuming a typed terminal vowel as an empty inherent sign discards
                        // audible input, just like dropping an inherent vowel between consonants.
                        // In particular, lowercase vowel spellings must still be able to reach
                        // their written mark instead of always losing to the zero-output path.
                        let discarded_final_vowel = if next == n && prev_consonant && piece.is_empty()
                            && matches!(e.category, Category::Vowel | Category::VowelMark) {
                            POINT
                        } else { 0 };
                        push(next, &piece, "", e.cost + extra + discarded_final_vowel, next_tail);
                        // An optional sign left out after a written vowel or vowel sign (not the
                        // inherent vowel: `jo` stays জো, not জঁ); the dictionary decides whether
                        // the word has it.
                        let after_vowel = matches!(e.category, Category::Vowel | Category::VowelMark) && !piece.is_empty();
                        if after_vowel {
                            for sign in &self.optional_signs {
                                // A missing terminal nasal is common in informal typing. Inside
                                // a word it changes the following syllable and is substantially
                                // less certain; don't give it the terminal-sign discount.
                                let sign_cost = if next == n { HALF_POINT } else { 2 * POINT };
                                push(next, &piece, sign, e.cost + extra + sign_cost, SyllableTail::Other);
                            }
                        }
                    }
                }
            }
        }

        let mut done: HashMap<String, u32> = HashMap::new();
        for ((text, _), cost) in std::mem::take(&mut states[n]) {
            let slot = done.entry(text).or_insert(u32::MAX);
            *slot = (*slot).min(cost);
        }
        let mut done: Vec<Reading> = done.into_iter().collect();
        done.sort_by(|a, b| a.1.cmp(&b.1).then_with(|| a.0.cmp(&b.0)));
        done
    }

    pub(crate) fn word_readings(
        &self,
        input: &str,
        exact: &str,
        dict: &Dictionary,
    ) -> Vec<(String, f64)> {
        let mut readings = self.readings(input, Some(dict));
        if !readings.iter().any(|(text, _)| text == exact) {
            readings.push((exact.to_string(), 0));
        }
        readings
            .into_iter()
            .filter_map(|(text, cost)| {
                dict.count(&text)?;
                Some((text, f64::from(cost) * COST_WEIGHT))
            })
            .collect()
    }

    /// Candidates for `input`, best first. The first candidate is what a space should commit: the
    /// best dictionary word if there is one, else the exact transliteration (`exact`).
    /// Completions follow, and the input as typed comes last.
    pub fn candidates(
        &self,
        input: &str,
        exact: &str,
        dictionary: Option<&Dictionary>,
        limit: usize,
    ) -> Vec<Candidate> {
        let mut words: Vec<(String, f64)> = Vec::new();
        let mut completions: Vec<(String, f64)> = Vec::new();

        if let Some(dict) = dictionary.filter(|d| !d.is_empty()) {
            let mut readings = self.readings(input, Some(dict));
            if !readings.iter().any(|(t, _)| t == exact) {
                readings.push((exact.to_string(), 0));
            }
            let allow_completions = input.chars().count() >= 2;
            for (text, cost) in &readings {
                let penalty = COST_WEIGHT * f64::from(*cost);
                if let Some(count) = dict.count(text) {
                    words.push((text.clone(), (count as f64).ln() - penalty));
                }
                if allow_completions {
                    for (word, count) in dict.completions(text, limit) {
                        let score = (count as f64).ln() - penalty - COMPLETION_PENALTY;
                        completions.push((word.to_string(), score));
                    }
                }
            }
        }

        let by_score =
            |a: &(String, f64), b: &(String, f64)| b.1.total_cmp(&a.1).then_with(|| a.0.cmp(&b.0));
        words.sort_by(by_score);
        completions.sort_by(by_score);

        let mut out: Vec<Candidate> = Vec::new();
        let add = |text: String, kind: CandidateKind, out: &mut Vec<Candidate>| {
            if !text.is_empty() && !out.iter().any(|c| c.text == text) {
                out.push(Candidate { text, kind });
            }
        };
        for (text, _) in words {
            let kind = if text == exact {
                CandidateKind::Transliteration
            } else {
                CandidateKind::Word
            };
            add(text, kind, &mut out);
        }
        add(exact.to_string(), CandidateKind::Transliteration, &mut out);
        for (text, _) in completions {
            add(text, CandidateKind::Completion, &mut out);
        }
        out.truncate(limit.saturating_sub(1).max(1));
        add(input.to_string(), CandidateKind::Latin, &mut out);
        out
    }
}

/// Scheme-declared loose spellings and optional signs, on a synthetic scheme.
#[cfg(test)]
mod scheme_rule_tests {
    use super::*;
    use crate::Transliterator;

    /// A toy Devanagari scheme where `v` is भ (like the Bengali-derived Hindi scheme) and व is `w`.
    fn toy(loose: &[(&str, &[&str])], optional_signs: &[&str]) -> TransliterationSchema {
        let map = |pairs: &[(&str, &[&str])]| -> HashMap<String, Vec<String>> {
            pairs.iter().map(|(k, v)| (k.to_string(), v.iter().map(|s| s.to_string()).collect())).collect()
        };
        let mut s = TransliterationSchema::new();
        s.consonants = map(&[("भ", &["v", "bh"]), ("व", &["w"]), ("द", &["d"]), ("म", &["m"])]);
        s.vowels = map(&[("अ", &["a"]), ("आ", &["aa"]), ("इ", &["i"])]);
        s.vowel_marks = map(&[("", &["a"]), ("ा", &["aa"]), ("ि", &["i"])]);
        s.special_char = map(&[("ँ", &["*"])]);
        s.exceptions.explicit_holonto = "्".into();
        s.loose = map(loose);
        s.optional_signs = optional_signs.iter().map(|s| s.to_string()).collect();
        s
    }

    fn first(schema: &TransliterationSchema, input: &str, words: &[(&str, u64)]) -> Vec<String> {
        let dict = Dictionary::from_words(words.iter().map(|(w, c)| (w.to_string(), *c)));
        let exact = Transliterator::new(schema.clone()).transliterate(input);
        CandidateModel::new(schema).candidates(input, &exact, Some(&dict), 8).into_iter().map(|c| c.text).collect()
    }

    #[test]
    fn loose_spelling_reaches_a_dictionary_word_the_scheme_spells_otherwise() {
        let schema = toy(&[("व", &["v"])], &[]);
        assert_eq!(first(&schema, "vid", &[("विद", 10)]), ["विद", "भिद", "vid"]);
    }

    #[test]
    fn without_the_loose_spelling_the_word_is_not_reached() {
        let schema = toy(&[], &[]);
        assert_eq!(first(&schema, "vid", &[("विद", 10)]), ["भिद", "vid"]);
    }

    #[test]
    fn loose_spelling_leaves_the_exact_transliteration_alone() {
        let schema = toy(&[("व", &["v"])], &[]);
        assert_eq!(Transliterator::new(schema).transliterate("vid"), "भिद");
    }

    #[test]
    fn the_schemes_own_spelling_beats_a_loose_one_for_equally_common_words() {
        let schema = toy(&[("व", &["v"])], &[]);
        assert_eq!(first(&schema, "vid", &[("विद", 10), ("भिद", 10)])[0], "भिद");
    }

    #[test]
    fn loose_vowel_spelling_takes_the_vowel_sign_after_a_consonant() {
        // `e` loosely read as इ: ि after the consonant, as for the scheme's own `i`.
        let schema = toy(&[("इ", &["e"]), ("ि", &["e"])], &[]);
        assert_eq!(first(&schema, "dem", &[("दिम", 10)])[0], "दिम");
        assert_eq!(first(&schema, "em", &[("इम", 10)])[0], "इम");
    }

    #[test]
    fn a_typed_final_vowel_is_not_silently_cheaper_than_its_written_mark() {
        let schema = toy(&[], &[]);
        // A single `a` can read the long sign by repeat collapse. Discarding a typed
        // terminal vowel into the empty inherent sign is not a more exact reading.
        assert_eq!(first(&schema, "ma", &[("मा", 50), ("म", 10)])[0], "मा");
    }

    #[test]
    fn an_omitted_medial_sign_does_not_outvote_a_plain_reading() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "aad", &[("आँद", 100), ("आद", 10)])[0], "आद");
    }

    #[test]
    fn left_out_optional_sign_is_found_when_the_signed_word_is_more_common() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "maa", &[("माँ", 50), ("मा", 10)])[0], "माँ");
    }

    #[test]
    fn optional_sign_is_not_added_when_the_plain_word_is_more_common() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "maa", &[("माँ", 10), ("मा", 50)])[0], "मा");
    }

    #[test]
    fn optional_sign_is_only_offered_for_listed_words() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "maa", &[("मा", 10)]), ["मा", "maa"]);
    }

    #[test]
    fn a_typed_sign_beats_a_left_out_one_between_equally_common_words() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "maa", &[("माँ", 10), ("मा", 10)])[0], "मा");
    }

    #[test]
    fn optional_sign_is_not_added_to_a_bare_consonant() {
        let schema = toy(&[], &["ँ"]);
        // (One letter gets no completions either.)
        assert_eq!(first(&schema, "m", &[("मँ", 50)]), ["म", "m"]);
    }

    #[test]
    fn optional_sign_is_not_added_after_the_inherent_vowel() {
        let schema = toy(&[], &["ँ"]);
        assert_eq!(first(&schema, "va", &[("भँ", 50)]), ["भ", "भँ", "va"]);
    }

    #[test]
    fn a_loose_vowel_letter_spelling_does_not_apply_after_a_consonant() {
        // `e` read as इ at the start, but not as ि after द: that needs ि's own loose spelling.
        let schema = toy(&[("इ", &["e"])], &[]);
        assert_eq!(first(&schema, "em", &[("इम", 10)])[0], "इम");
        assert_eq!(first(&schema, "dem", &[("दिम", 10)])[0], "दeम");
    }

    #[test]
    fn a_loose_spelling_is_not_loosened_further() {
        // `vv` would collapse to `v`; a loose spelling gets no second relaxation.
        let schema = toy(&[("व", &["vv"])], &[]);
        assert_eq!(first(&schema, "vid", &[("विद", 10)]), ["भिद", "vid"]);
    }

    #[test]
    fn signs_that_are_not_declared_optional_are_never_added() {
        let schema = toy(&[], &[]);
        assert_eq!(first(&schema, "maa", &[("माँ", 50)]), ["मा", "माँ", "maa"]);
    }
}

/// Loose-spelling behaviour pinned to the real Assamese scheme (`--features pack-sources`).
#[cfg(all(test, feature = "pack-sources"))]
mod tests {
    use super::*;
    use crate::{TransliterationSchema, Transliterator};

    fn scheme(language: &str) -> TransliterationSchema {
        let path = crate::testing::packs_dir().join(format!("in.unsigned.transliteration.{language}/scheme.json"));
        serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap()
    }

    fn assamese(words: &[(&str, u64)]) -> (CandidateModel, Transliterator, Dictionary) {
        let schema = scheme("as");
        let dict = Dictionary::from_words(words.iter().map(|(w, c)| (w.to_string(), *c)));
        (
            CandidateModel::new(&schema),
            Transliterator::new(schema),
            dict,
        )
    }

    fn texts(c: &[Candidate]) -> Vec<&str> {
        c.iter().map(|c| c.text.as_str()).collect()
    }

    #[test]
    fn without_a_dictionary_offers_the_transliteration_and_the_input() {
        let (model, t, _) = assamese(&[]);
        let c = model.candidates("nomoskar", &t.transliterate("nomoskar"), None, 8);
        assert_eq!(texts(&c), ["নমস্কাৰ", "nomoskar"]);
        assert_eq!(c[0].kind, CandidateKind::Transliteration);
        assert_eq!(c[1].kind, CandidateKind::Latin);
    }

    #[test]
    fn exact_dictionary_word_stays_first() {
        let (model, t, dict) = assamese(&[("কথা", 100), ("কথাবোৰ", 10)]);
        let exact = t.transliterate("kotha");
        assert_eq!(exact, "কথা");
        let c = model.candidates("kotha", &exact, Some(&dict), 8);
        assert_eq!(texts(&c), ["কথা", "কথাবোৰ", "kotha"]);
        assert_eq!(c[1].kind, CandidateKind::Completion);
    }

    #[test]
    fn loose_spelling_finds_the_dictionary_word() {
        let (model, t, dict) = assamese(&[("নদী", 100)]);
        let exact = t.transliterate("nodi");
        assert_ne!(exact, "নদী");
        let c = model.candidates("nodi", &exact, Some(&dict), 8);
        assert_eq!(c[0].text, "নদী");
        assert_eq!(c[0].kind, CandidateKind::Word);
        assert!(texts(&c).contains(&exact.as_str()));
    }

    #[test]
    fn left_out_inherent_vowel_is_found() {
        let (model, t, dict) = assamese(&[("কমল", 100)]);
        let c = model.candidates("kml", &t.transliterate("kml"), Some(&dict), 8);
        assert_eq!(c[0].text, "কমল");
    }

    #[test]
    fn multi_letter_sign_can_be_typed_with_its_first_letter() {
        let schema = scheme("hi");
        let dict = Dictionary::from_words([("हैं".to_string(), 100)]);
        let t = Transliterator::new(schema.clone());
        let c = CandidateModel::new(&schema).candidates(
            "hain",
            &t.transliterate("hain"),
            Some(&dict),
            8,
        );
        assert_eq!(c[0].text, "हैं");
    }

    #[test]
    fn short_input_gets_no_completions() {
        let (model, t, dict) = assamese(&[("কথা", 100)]);
        let c = model.candidates("k", &t.transliterate("k"), Some(&dict), 8);
        assert_eq!(texts(&c), ["ক", "k"]);
    }
}
