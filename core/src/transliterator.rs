use std::cmp::Reverse;
use std::collections::HashMap;

use crate::types::{CharCategory, TransliterationSchema};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum TranslitState {
    Neutral { single_char_only: bool },
    AfterConsonant { suppress_conjunct: bool },
    RawBacktick,
}

impl TranslitState {
    const NEUTRAL: Self = Self::Neutral { single_char_only: false };

    fn is_after_consonant(self) -> bool {
        matches!(self, Self::AfterConsonant { .. })
    }

    fn is_single_char_only(self) -> bool {
        matches!(
            self,
            Self::Neutral { single_char_only: true }
                | Self::AfterConsonant { suppress_conjunct: true }
        )
    }

    fn allows_combination(self) -> bool {
        matches!(self, Self::AfterConsonant { suppress_conjunct: false })
    }

    fn with_single_char_only(self) -> Self {
        match self {
            Self::AfterConsonant { .. } => Self::AfterConsonant { suppress_conjunct: true },
            Self::Neutral { .. } => Self::Neutral { single_char_only: true },
            Self::RawBacktick => Self::RawBacktick,
        }
    }
}

struct CompiledRule {
    romanization: String,
    target: String,
    category: CharCategory,
    cat_rank: u8,
}

struct CompiledRules {
    ascii: [Vec<CompiledRule>; 128],
    non_ascii: Vec<CompiledRule>,
    special_combinations: Vec<(String, String)>,
    vowel_to_mark: HashMap<String, String>,
}

impl CompiledRules {
    fn build(schema: &TransliterationSchema) -> Self {
        let mut ascii: [Vec<CompiledRule>; 128] = std::array::from_fn(|_| Vec::new());
        let mut non_ascii = Vec::new();

        let categories = [
            (&schema.consonants, CharCategory::Consonant, 0u8),
            (&schema.vowels, CharCategory::Vowel, 1u8),
            (&schema.vowel_marks, CharCategory::VowelMark, 2u8),
            (&schema.special_char, CharCategory::SpecialChar, 3u8),
            (&schema.digits, CharCategory::Digit, 4u8),
        ];

        for (map, category, cat_rank) in categories {
            for (target, romanizations) in map {
                for romanization in romanizations {
                    let Some(&first) = romanization.as_bytes().first() else {
                        continue;
                    };
                    let rule = CompiledRule {
                        romanization: romanization.clone(),
                        target: target.clone(),
                        category,
                        cat_rank,
                    };
                    if first < 128 {
                        ascii[first as usize].push(rule);
                    } else {
                        non_ascii.push(rule);
                    }
                }
            }
        }

        let sort_bucket = |bucket: &mut Vec<CompiledRule>| {
            bucket.sort_by(|a, b| {
                Reverse(a.romanization.len())
                    .cmp(&Reverse(b.romanization.len()))
                    .then_with(|| a.cat_rank.cmp(&b.cat_rank))
                    .then_with(|| a.target.cmp(&b.target))
            });
        };
        for bucket in &mut ascii {
            sort_bucket(bucket);
        }
        sort_bucket(&mut non_ascii);

        let mut special_combinations: Vec<(String, String)> = schema
            .exceptions
            .special_combinations
            .iter()
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();
        special_combinations
            .sort_by(|a, b| Reverse(a.0.len()).cmp(&Reverse(b.0.len())).then_with(|| a.0.cmp(&b.0)));

        let mut sorted_marks: Vec<(&String, &Vec<String>)> = schema.vowel_marks.iter().collect();
        sorted_marks.sort_by(|a, b| a.0.cmp(b.0));
        let mut vowel_to_mark = HashMap::with_capacity(schema.vowels.len());
        for (vowel, roms) in &schema.vowels {
            if let Some(first_rom) = roms.first() {
                if let Some((mark, _)) = sorted_marks.iter().find(|(_, r)| r.contains(first_rom)) {
                    vowel_to_mark.insert(vowel.clone(), (*mark).clone());
                }
            }
        }

        Self {
            ascii,
            non_ascii,
            special_combinations,
            vowel_to_mark,
        }
    }

    fn find_longest_match(&self, input: &str, single_char_only: bool) -> Option<&CompiledRule> {
        let first = *input.as_bytes().first()?;
        let bucket = if first < 128 {
            &self.ascii[first as usize]
        } else {
            &self.non_ascii
        };
        bucket.iter().find(|rule| {
            (!single_char_only || rule.romanization.len() == 1)
                && input.starts_with(&rule.romanization)
        })
    }
}

/// Main transliterator struct
pub struct Transliterator {
    schema: TransliterationSchema,
    compiled: CompiledRules,
}

impl Transliterator {
    /// Creates a new Transliterator with the given schema
    pub fn new(schema: TransliterationSchema) -> Self {
        let compiled = CompiledRules::build(&schema);
        Self { schema, compiled }
    }

    /// Transliterates input text according to the schema
    pub fn transliterate(&self, input: &str) -> String {
        let mut output = String::with_capacity(input.len() * 2);
        let mut byte_idx = 0;
        let mut state = TranslitState::NEUTRAL;

        while byte_idx < input.len() {
            let remaining = &input[byte_idx..];
            let (consumed, next_state) = self.step(remaining, state, &mut output);
            byte_idx += consumed;
            state = next_state;
        }

        output
    }

    /// Gets a reference to the current schema
    pub fn get_schema(&self) -> &TransliterationSchema {
        &self.schema
    }

    /// Sets a new schema
    pub fn set_schema(&mut self, schema: TransliterationSchema) {
        self.compiled = CompiledRules::build(&schema);
        self.schema = schema;
    }

    fn step(
        &self,
        remaining: &str,
        state: TranslitState,
        output: &mut String,
    ) -> (usize, TranslitState) {
        // Handle escaped backtick \`
        if remaining.starts_with("\\`") {
            output.push('`');
            let next = match state {
                TranslitState::RawBacktick => TranslitState::RawBacktick,
                _ => TranslitState::NEUTRAL,
            };
            return (2, next);
        }

        // Toggle backtick mode
        if remaining.starts_with('`') {
            let next = match state {
                TranslitState::RawBacktick => TranslitState::NEUTRAL,
                _ => TranslitState::RawBacktick,
            };
            return (1, next);
        }

        // Inside backticks: pass character through verbatim
        if state == TranslitState::RawBacktick {
            let ch = remaining.chars().next().unwrap_or_default();
            output.push(ch);
            return (ch.len_utf8(), TranslitState::RawBacktick);
        }

        // Handle explicit halant (..) or single dot (suppress next combination)
        if remaining.starts_with("..") {
            output.push_str(&self.schema.exceptions.explicit_holonto);
            return (2, TranslitState::NEUTRAL);
        }
        if remaining.starts_with('.') {
            return (1, state.with_single_char_only());
        }

        // Check for special combinations
        for (combo, result) in &self.compiled.special_combinations {
            if remaining.starts_with(combo) {
                output.push_str(result);
                return (
                    combo.len(),
                    TranslitState::AfterConsonant {
                        suppress_conjunct: false,
                    },
                );
            }
        }

        // Regular transliteration
        if let Some(rule) = self
            .compiled
            .find_longest_match(remaining, state.is_single_char_only())
        {
            return self.apply_match(remaining, rule, state, output);
        }

        // No match: pass through the next character
        let ch = remaining.chars().next().unwrap_or_default();
        output.push(ch);
        (ch.len_utf8(), TranslitState::NEUTRAL)
    }

    fn apply_match(
        &self,
        remaining: &str,
        rule: &CompiledRule,
        state: TranslitState,
        output: &mut String,
    ) -> (usize, TranslitState) {
        let matched_len = rule.romanization.len();
        let romanization = &remaining[..matched_len];

        // Check joined consonants after (overrides normal output for this token)
        if state.is_after_consonant() {
            if let Some(joined) = self
                .schema
                .exceptions
                .joined_consonants_after
                .get(romanization)
            {
                output.push_str(&self.schema.exceptions.explicit_holonto);
                output.push_str(joined);
                return (
                    matched_len,
                    TranslitState::AfterConsonant {
                        suppress_conjunct: false,
                    },
                );
            }
        }

        let mut next_state = TranslitState::NEUTRAL;
        match rule.category {
            CharCategory::Consonant => {
                if state.allows_combination() {
                    output.push_str(&self.schema.exceptions.explicit_holonto);
                }
                if let Some(joined) = self
                    .schema
                    .exceptions
                    .joined_consonants_before
                    .get(&rule.target)
                {
                    if self.has_next_consonant(&remaining[matched_len..]) {
                        output.push_str(joined);
                    } else {
                        output.push_str(&rule.target);
                    }
                } else {
                    output.push_str(&rule.target);
                }
                next_state = TranslitState::AfterConsonant {
                    suppress_conjunct: false,
                };
            }
            CharCategory::Vowel if state.allows_combination() => {
                if let Some(mark) = self.compiled.vowel_to_mark.get(&rule.target) {
                    output.push_str(mark);
                } else {
                    output.push_str(&rule.target);
                }
            }
            _ => {
                output.push_str(&rule.target);
            }
        }

        (matched_len, next_state)
    }

    fn has_next_consonant(&self, rest: &str) -> bool {
        for (byte_offset, _) in rest.char_indices() {
            if let Some(rule) = self.compiled.find_longest_match(&rest[byte_offset..], false) {
                return rule.category == CharCategory::Consonant;
            }
        }
        false
    }
}

/// Standalone function to transliterate with a schema
pub fn transliterate(input: &str, schema: &TransliterationSchema) -> String {
    let t = Transliterator::new(schema.clone());
    t.transliterate(input)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::Exceptions;

    fn minimal_schema() -> TransliterationSchema {
        let mut consonants = HashMap::new();
        consonants.insert("ক".into(), vec!["k".into()]);
        consonants.insert("খ".into(), vec!["kh".into()]);
        consonants.insert("ত".into(), vec!["t".into()]);
        let mut vowels = HashMap::new();
        vowels.insert("আ".into(), vec!["a".into()]);
        let mut vowel_marks = HashMap::new();
        vowel_marks.insert("া".into(), vec!["a".into()]);
        TransliterationSchema {
            consonants,
            vowels,
            vowel_marks,
            special_char: HashMap::new(),
            digits: HashMap::new(),
            exceptions: Exceptions {
                explicit_holonto: "্".into(),
                joined_consonants_before: HashMap::new(),
                joined_consonants_after: HashMap::new(),
                special_combinations: HashMap::new(),
            },
            loose: HashMap::new(),
            optional_signs: Vec::new(),
        }
    }

    #[test]
    fn backtick_fsm_handles_unclosed_and_escaped_backticks() {
        let t = Transliterator::new(minimal_schema());
        assert_eq!(t.transliterate("k`raw`t"), "কrawত");
        assert_eq!(t.transliterate("k`unclosed"), "কunclosed");
        assert_eq!(t.transliterate("k`a\\`b`t"), "কa`bত");
        assert_eq!(t.transliterate("k\\`t"), "ক`ত");
    }

    #[test]
    fn single_dot_suppresses_conjunct_and_limits_multi_char_match() {
        let t = Transliterator::new(minimal_schema());
        // Without dot: k + t forms conjunct ক্ত
        assert_eq!(t.transliterate("kt"), "ক্ত");
        // Single dot suppresses conjunct: ক + ত (no halant)
        assert_eq!(t.transliterate("k.t"), "কত");
        // Single dot also suppresses multi-char match `kh` -> matches `k` then `h`
        assert_eq!(t.transliterate("k.kh"), "ককh");
        // Double dot inserts explicit halant
        assert_eq!(t.transliterate("k..t"), "ক্ত");
    }
}
