//! Word lookups for ranking and completing candidates.

use std::borrow::Cow;
use std::collections::{BTreeSet, HashMap};

use icu_properties::props::Script;

/// With `canonical` (a word list's `word_apostrophe: canonical`) set to the list's script, an
/// apostrophe alias between two letters of that script (`’`, `ʼ`) is looked up as the ASCII `'`
/// the word list uses; quotation marks around a word are left alone.
/// Returns `Cow::Borrowed` without allocating on the common path.
pub fn word_lookup_key_cow(canonical: Option<Script>, word: &str) -> Cow<'_, str> {
    let Some(script) = canonical else {
        return Cow::Borrowed(word);
    };
    if !word.contains(['’', 'ʼ']) {
        return Cow::Borrowed(word);
    }
    let letter = |c: char| crate::unicode::script(c) == script && c.is_alphabetic();
    let letter_or_mark = |c: char| crate::unicode::script(c) == script && (c.is_alphabetic() || crate::unicode::is_mark(c));
    let mut canonical = String::with_capacity(word.len());
    let mut chars = word.chars().peekable();
    let mut previous = None;
    while let Some(c) = chars.next() {
        if matches!(c, '\'' | '’' | 'ʼ') {
            if !previous.is_some_and(letter_or_mark) || !chars.peek().copied().is_some_and(letter) {
                return Cow::Borrowed(word);
            }
            canonical.push('\'');
        } else if letter_or_mark(c) {
            canonical.push(c);
        } else {
            return Cow::Borrowed(word);
        }
        previous = Some(c);
    }
    Cow::Owned(canonical)
}

/// Owned version of [`word_lookup_key_cow`] for callers that need a `String`.
pub fn word_lookup_key(canonical: Option<Script>, word: &str) -> String {
    word_lookup_key_cow(canonical, word).into_owned()
}

/// Words sorted by text, so prefix queries are a binary search away.
pub struct Dictionary {
    words: Vec<(String, u64)>,
    alphabet: Vec<char>,
}

impl Dictionary {
    /// A lookup table for a word list; with `canonical_apostrophe`, spellings that differ only
    /// in the apostrophe alias count as one word.
    pub fn new(words: &HashMap<String, u64>, canonical_apostrophe: Option<Script>) -> Self {
        if canonical_apostrophe.is_some() {
            let mut merged = HashMap::with_capacity(words.len());
            for (word, count) in words {
                let total = merged.entry(word_lookup_key(canonical_apostrophe, word)).or_insert(0_u64);
                *total = total.saturating_add(*count);
            }
            return Self::from_words(merged);
        }
        Self::from_words(words.iter().map(|(w, c)| (w.clone(), *c)))
    }

    pub fn from_words(words: impl IntoIterator<Item = (String, u64)>) -> Self {
        let mut words: Vec<(String, u64)> = words.into_iter().collect();
        words.sort_unstable_by(|a, b| a.0.cmp(&b.0));
        words.dedup_by(|later, earlier| {
            if later.0 == earlier.0 {
                earlier.1 = earlier.1.saturating_add(later.1);
                true
            } else {
                false
            }
        });
        let alphabet: Vec<char> = words
            .iter()
            .flat_map(|(word, _)| word.chars())
            .collect::<BTreeSet<char>>()
            .into_iter()
            .collect();
        Self { words, alphabet }
    }

    /// Letters and punctuation actually used in this installed word list.
    pub fn alphabet(&self) -> &[char] { &self.alphabet }

    pub fn len(&self) -> usize {
        self.words.len()
    }

    pub(crate) fn entries(&self) -> impl Iterator<Item = (&str, u64)> {
        self.words.iter().map(|(word, count)| (word.as_str(), *count))
    }

    pub fn is_empty(&self) -> bool {
        self.words.is_empty()
    }

    fn lower_bound(&self, prefix: &str) -> usize {
        self.words.partition_point(|(w, _)| w.as_str() < prefix)
    }

    pub fn count(&self, word: &str) -> Option<u64> {
        let i = self.lower_bound(word);
        self.words
            .get(i)
            .filter(|(w, _)| w == word)
            .map(|(_, c)| *c)
    }

    /// True if some word starts with `prefix` (or equals it).
    pub fn has_prefix(&self, prefix: &str) -> bool {
        self.words
            .get(self.lower_bound(prefix))
            .is_some_and(|(w, _)| w.starts_with(prefix))
    }

    /// The most frequent words longer than `prefix` that start with it.
    pub fn completions(&self, prefix: &str, limit: usize) -> Vec<(&str, u64)> {
        const MAX_SCAN: usize = 20_000;
        let mut found: Vec<(&str, u64)> = self.words[self.lower_bound(prefix)..]
            .iter()
            .take(MAX_SCAN)
            .take_while(|(w, _)| w.starts_with(prefix))
            .filter(|(w, _)| w.len() > prefix.len())
            .map(|(w, c)| (w.as_str(), *c))
            .collect();
        found.sort_unstable_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(b.0)));
        found.truncate(limit);
        found
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_apostrophe_merges_only_internal_aliases() {
        let words: HashMap<String, u64> = [
            ("নহ'লে".to_string(), 4),
            ("নহ’লে".to_string(), 11),
            ("নহʼলে".to_string(), 8),
            ("’নহলে".to_string(), 40),
            ("নহলেʼ".to_string(), 50),
            ("নহ’abc".to_string(), 60),
            ("নহ’১".to_string(), 70),
        ]
        .into();
        let bengali = crate::unicode::script_from_code("Beng");
        let dictionary = Dictionary::new(&words, bengali);
        assert_eq!(dictionary.completions("নহ'", 5), [("নহ'লে", 23)]);
        assert_eq!(dictionary.count("'নহলে"), None);
        assert_eq!(dictionary.count("নহলে'"), None);
        assert_eq!(Dictionary::new(&words, None).count("নহ'লে"), Some(4));
        // Letters of another script don't count as word-internal.
        let devanagari = crate::unicode::script_from_code("Deva");
        assert_eq!(Dictionary::new(&words, devanagari).count("নহ'লে"), Some(4));
    }

    #[test]
    fn looks_up_words_prefixes_and_completions() {
        let d = Dictionary::from_words([
            ("কথা".to_string(), 50),
            ("কথাটো".to_string(), 5),
            ("কথাবোৰ".to_string(), 9),
            ("কম".to_string(), 20),
        ]);
        assert_eq!(d.count("কথা"), Some(50));
        assert_eq!(d.count("কথ"), None);
        assert!(d.has_prefix("কথ"));
        assert!(!d.has_prefix("খ"));
        let c: Vec<&str> = d.completions("কথা", 5).into_iter().map(|(w, _)| w).collect();
        assert_eq!(c, ["কথাবোৰ", "কথাটো"]);
    }

    #[test]
    fn from_words_merges_duplicate_word_counts() {
        let d = Dictionary::from_words([
            ("hello".to_string(), 10),
            ("world".to_string(), 5),
            ("hello".to_string(), 7),
        ]);
        assert_eq!(d.len(), 2);
        assert_eq!(d.count("hello"), Some(17));
        assert_eq!(d.count("world"), Some(5));
    }
}
