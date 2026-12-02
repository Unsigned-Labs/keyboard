//! Spelling variants of one word: a word list's spelling key (pack data, see
//! [`unsigned_resource_format::SpellingKey`]) groups spellings such as `kemon`/`kemun` or
//! `accha`/`achha`, so suggestions can offer the most common spelling, Space can correct a stray
//! spelling to it, and pairs learned or listed for one spelling serve the others.

use std::collections::HashMap;

use unsigned_resource_format::SpellingKey;

use crate::Dictionary;

pub(crate) struct Spellings {
    key: SpellingKey,
    /// Key -> its words, most frequent first, and their summed count.
    groups: HashMap<String, (Vec<(String, u64)>, u64)>,
    /// Prefix keys (the key without end-anchored rules) of every word, sorted, for completions.
    prefixes: Vec<(String, String, u64)>,
    /// All uses of all words.
    total: u64,
}

impl Spellings {
    pub(crate) fn new(key: SpellingKey, dictionary: &Dictionary) -> Self {
        let mut groups: HashMap<String, (Vec<(String, u64)>, u64)> = HashMap::new();
        let mut prefixes = Vec::with_capacity(dictionary.len());
        let mut total = 0_u64;
        for (word, count) in dictionary.entries() {
            total = total.saturating_add(count);
            let group = groups.entry(key.key(word)).or_default();
            group.0.push((word.to_string(), count));
            group.1 = group.1.saturating_add(count);
            prefixes.push((prefix_key(&key, word), word.to_string(), count));
        }
        for (words, _) in groups.values_mut() {
            words.sort_unstable_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        }
        prefixes.sort_unstable();
        Self { key, groups, prefixes, total }
    }

    /// All uses of all words of the list.
    pub(crate) fn total(&self) -> u64 {
        self.total
    }

    pub(crate) fn key(&self, word: &str) -> String {
        self.key.key(word)
    }

    /// The spellings sharing `word`'s key, most frequent first, and their summed count.
    pub(crate) fn group(&self, word: &str) -> Option<(&[(String, u64)], u64)> {
        self.groups.get(&self.key(word)).map(|(words, total)| (words.as_slice(), *total))
    }

    /// Words whose key goes on past `prefix`'s key, most frequent first (spellings of the typed
    /// word itself are its [`Self::group`]).
    pub(crate) fn completions(&self, prefix: &str, limit: usize) -> Vec<(&str, u64)> {
        const MAX_SCAN: usize = 20_000;
        let key = prefix_key(&self.key, prefix);
        if key.is_empty() {
            return vec![];
        }
        let start = self.prefixes.partition_point(|(k, _, _)| k.as_str() < key.as_str());
        let mut found: Vec<(&str, u64)> = self.prefixes[start..]
            .iter()
            .take(MAX_SCAN)
            .take_while(|(k, _, _)| k.starts_with(&key))
            .filter(|(k, _, _)| k.len() > key.len())
            .map(|(_, w, c)| (w.as_str(), *c))
            .collect();
        found.sort_unstable_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(b.0)));
        found.truncate(limit);
        found
    }
}

/// The key of a word as far as it is typed: rules anchored at the end (`a$`) wait for the end.
fn prefix_key(key: &SpellingKey, text: &str) -> String {
    let partial = SpellingKey {
        collapse_repeats: key.collapse_repeats,
        rules: key.rules.iter().filter(|(from, _)| !from.ends_with('$')).cloned().collect(),
    };
    partial.key(text)
}

/// The word lists a Latin input method types with: its own, the spelling groups of its own, and
/// the other languages' lists it accepts (see `input_method.secondary_dictionaries`).
pub(crate) struct Lexicon<'a> {
    pub(crate) words: &'a Dictionary,
    pub(crate) spellings: Option<&'a Spellings>,
    pub(crate) secondary: Vec<&'a Dictionary>,
}

impl Lexicon<'_> {
    /// Known in the style's own list or one it accepts.
    pub(crate) fn accepts(&self, word: &str) -> bool {
        self.words.count(word).is_some() || self.secondary.iter().any(|d| d.count(word).is_some())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn spellings() -> Spellings {
        let key = SpellingKey { collapse_repeats: true, rules: vec![("ph".into(), "f".into()), ("a$".into(), "".into())] };
        let words = Dictionary::from_words(
            [("phalina", 300), ("falina", 40), ("falin", 5), ("tora", 90)].map(|(w, c)| (w.to_string(), c)),
        );
        Spellings::new(key, &words)
    }

    #[test]
    fn spellings_with_one_key_form_a_group_most_frequent_first() {
        let s = spellings();
        let (words, total) = s.group("FFalinaa").unwrap();
        assert_eq!(words.iter().map(|(w, _)| w.as_str()).collect::<Vec<_>>(), ["phalina", "falina", "falin"]);
        assert_eq!(total, 345);
        assert!(s.group("tor").is_some());
        assert!(s.group("torr").is_some());
        assert!(s.group("tara").is_none());
    }

    #[test]
    fn completions_match_typed_prefixes_by_key_without_end_rules() {
        let s = spellings();
        let words: Vec<&str> = s.completions("fal", 5).into_iter().map(|(w, _)| w).collect();
        assert_eq!(words, ["phalina", "falina", "falin"]);
        // `a$` must not turn the typed prefix "falina" into "falin" and offer "falin" again.
        assert_eq!(s.completions("falina", 5), []);
        assert_eq!(s.completions("", 5), []);
    }
}
