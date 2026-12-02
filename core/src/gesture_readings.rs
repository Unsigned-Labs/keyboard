//! Bounded inverse readings derived entirely from the installed transliteration scheme.
//! This is an index for gesture search, not a replacement for the forward transliterator.
use crate::types::TransliterationSchema;
use std::collections::HashMap;
use unicode_normalization::UnicodeNormalization;
struct Token {
    output: String,
    roman: String,
    consonant: bool,
    mark: bool,
}
pub(crate) struct InverseReadings {
    by_first: HashMap<char, Vec<Token>>,
    inherent: String,
    virama: String,
}
impl InverseReadings {
    pub fn new(schema: &TransliterationSchema) -> Self {
        let mut by_first: HashMap<char, Vec<Token>> = HashMap::new();
        let mut add = |output: &str, roman: &str, consonant: bool, mark: bool| {
            let output: String = output.nfc().collect();
            let roman = roman.to_lowercase();
            if !roman.chars().all(|c| c.is_ascii_alphabetic()) {
                return;
            }
            if let Some(first) = output.chars().next() {
                by_first.entry(first).or_default().push(Token {
                    output,
                    roman,
                    consonant,
                    mark,
                });
            }
        };
        for (map, consonant, mark) in [
            (&schema.consonants, true, false),
            (&schema.vowels, false, false),
            (&schema.vowel_marks, false, true),
            (&schema.special_char, false, false),
        ] {
            for (output, romans) in map {
                for roman in romans {
                    add(output, roman, consonant, mark);
                }
            }
        }
        for (roman, output) in &schema.exceptions.special_combinations {
            add(output, roman, true, false);
        }
        for (roman, output) in &schema.exceptions.joined_consonants_after {
            add(output, roman, true, false);
        }
        for (original, output) in &schema.exceptions.joined_consonants_before {
            if let Some(romans) = schema.consonants.get(original) {
                for roman in romans {
                    add(output, roman, true, false);
                }
            }
        }
        for tokens in by_first.values_mut() {
            tokens.sort_by(|a, b| {
                b.output
                    .len()
                    .cmp(&a.output.len())
                    .then(a.roman.len().cmp(&b.roman.len()))
                    .then(a.roman.cmp(&b.roman))
            });
            tokens.dedup_by(|a, b| {
                a.output == b.output
                    && a.roman == b.roman
                    && a.consonant == b.consonant
                    && a.mark == b.mark
            });
        }
        Self {
            by_first,
            inherent: schema
                .vowel_marks
                .get("")
                .and_then(|v| v.first())
                .cloned()
                .unwrap_or_default()
                .to_lowercase(),
            virama: schema.exceptions.explicit_holonto.nfc().collect(),
        }
    }
    pub fn readings(&self, word: &str) -> Vec<String> {
        let word: String = word.nfc().collect();
        if word.chars().count() > 32 {
            return vec![];
        }
        // At each Unicode byte boundary retain a small deterministic beam; no exponential
        // enumeration. Include schwa omission and alternate pack spellings, never per-word rules.
        let mut states: Vec<Vec<(String, bool, u32)>> = vec![vec![]; word.len() + 1];
        states[0].push((String::new(), false, 0));
        for offset in 0..word.len() {
            if !word.is_char_boundary(offset) {
                continue;
            }
            let mut current = std::mem::take(&mut states[offset]);
            current.sort_by(|a, b| {
                a.2.cmp(&b.2)
                    .then(a.0.len().cmp(&b.0.len()))
                    .then(a.0.cmp(&b.0))
            });
            current.dedup_by(|a, b| a.0 == b.0 && a.1 == b.1);
            current.truncate(16);
            let suffix = &word[offset..];
            for (reading, previous, cost) in current {
                if previous && !self.virama.is_empty() && suffix.starts_with(&self.virama) {
                    states[offset + self.virama.len()].push((reading, false, cost));
                    continue;
                }
                let Some(tokens) = suffix.chars().next().and_then(|c| self.by_first.get(&c)) else {
                    continue;
                };
                for token in tokens
                    .iter()
                    .filter(|t| suffix.starts_with(&t.output) && (!t.mark || previous))
                {
                    let end = offset + token.output.len();
                    let prefix = if previous && !token.mark {
                        self.inherent.as_str()
                    } else {
                        ""
                    };
                    let next = format!("{reading}{prefix}{}", token.roman);
                    if next.len() <= 32 {
                        states[end].push((next, token.consonant, cost));
                    }
                    if !prefix.is_empty() {
                        states[end].push((
                            format!("{reading}{}", token.roman),
                            token.consonant,
                            cost + 1,
                        ));
                    }
                }
            }
        }
        let mut end = std::mem::take(&mut states[word.len()]);
        end.sort_by(|a, b| {
            a.2.cmp(&b.2)
                .then(a.0.len().cmp(&b.0.len()))
                .then(a.0.cmp(&b.0))
        });
        let mut readings: Vec<String> = end.into_iter().map(|s| s.0).collect();
        readings.dedup();
        readings.truncate(16);
        readings
    }
}
