//! Suggestions and spell checking for Latin-script input methods without a transliteration scheme
//! (English). Moved here from the Android app so every platform uses the same word list rules.

use serde::Serialize;

use crate::spelling::Lexicon;
use crate::store::PackStore;
use crate::Dictionary;

const MAX_WORD_LENGTH: usize = 32;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Spelling {
    /// Not checked: another language, digits, mixed scripts, too short to judge.
    Neutral,
    InDictionary,
    Typo,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct SpellResult {
    pub status: Spelling,
    pub suggestions: Vec<String>,
}

impl SpellResult {
    fn neutral() -> Self {
        Self { status: Spelling::Neutral, suggestions: vec![] }
    }
}

fn normalize(text: &str) -> String {
    text.to_lowercase().replace('’', "'")
}

fn is_word(word: &str) -> bool {
    // [a-z]+('[a-z]+)*
    !word.is_empty()
        && word.split('\'').all(|part| !part.is_empty() && part.bytes().all(|b| b.is_ascii_lowercase()))
}

/// Typed text a Latin word list can complete: ASCII letters and apostrophes, starting with a
/// letter unless a word is already being composed.
pub fn accepts_composition(text: &str, composing: bool) -> bool {
    !text.is_empty()
        && text.chars().all(|c| c.is_ascii_alphabetic() || c == '\'' || c == '’')
        && (composing || text.starts_with(|c: char| c.is_ascii_alphabetic()))
}

fn match_case_and_apostrophe(word: &str, typed: &str) -> String {
    let letters = typed.chars().filter(char::is_ascii_alphabetic).count();
    let cased = if letters > 1 && !typed.chars().any(|c| c.is_ascii_lowercase()) {
        word.to_uppercase()
    } else if typed.starts_with(|c: char| c.is_ascii_uppercase()) {
        let mut chars = word.chars();
        chars.next().map(|c| c.to_uppercase().chain(chars).collect()).unwrap_or_default()
    } else {
        word.to_string()
    };
    if typed.contains('’') {
        cased.replace('\'', "’")
    } else {
        cased
    }
}

fn rank(dictionary: &Dictionary, words: &mut Vec<String>) {
    words.sort_by(|a, b| {
        dictionary.count(b).cmp(&dictionary.count(a)).then_with(|| a.cmp(b))
    });
}

/// Known words one insertion, deletion, substitution or adjacent transposition away.
fn corrections(dictionary: &Dictionary, word: &str, limit: usize, exclude: &[String]) -> Vec<String> {
    let chars: Vec<char> = word.chars().collect();
    let mut found: Vec<String> = Vec::new();
    let mut take = |candidate: String| {
        if candidate != word && dictionary.count(&candidate).is_some() && !exclude.contains(&candidate) && !found.contains(&candidate) {
            found.push(candidate);
        }
    };
    let joined = |parts: &[char]| parts.iter().collect::<String>();
    for i in 0..chars.len() {
        let (before, after) = (&chars[..i], &chars[i + 1..]);
        take(joined(before) + &joined(after));
        for c in dictionary.alphabet() {
            take(format!("{}{c}{}", joined(before), joined(after)));
        }
        if i + 1 < chars.len() {
            take(format!("{}{}{}{}", joined(before), chars[i + 1], chars[i], joined(&chars[i + 2..])));
        }
    }
    for i in 0..=chars.len() {
        for c in dictionary.alphabet() {
            take(format!("{}{c}{}", joined(&chars[..i]), joined(&chars[i..])));
        }
    }
    rank(dictionary, &mut found);
    found.truncate(limit);
    found
}

/// What the suggestion strip shows: the typed text first (it stays unless a suggestion is
/// tapped), then completions by frequency, then one-edit corrections when nothing completes.
pub fn compose(dictionary: Option<&Dictionary>, typed: &str, limit: usize) -> Vec<String> {
    let lexicon = dictionary.map(|words| Lexicon { words, spellings: None, secondary: vec![] });
    compose_lexicon(lexicon.as_ref(), typed, limit)
}

/// [`compose`] for a word list with spelling groups and secondary lists: after the typed text
/// come the usual spellings of the typed word (only more common ones when the typed spelling is
/// itself known), then completions of the list by text or by spelling key (by text only when
/// the typed text is a word of a secondary list only, such as English), then one-edit
/// corrections, and last, when the typed text is not a word of the list and there is room,
/// completions from the secondary lists.
pub(crate) fn compose_lexicon(lexicon: Option<&Lexicon>, typed: &str, limit: usize) -> Vec<String> {
    if limit == 0 || typed.is_empty() {
        return vec![];
    }
    let prefix = normalize(typed);
    let Some(lexicon) = lexicon else {
        return vec![typed.to_string()];
    };
    let dictionary = lexicon.words;
    if !(2..=MAX_WORD_LENGTH).contains(&prefix.chars().count()) || limit == 1 {
        return vec![typed.to_string()];
    }
    let room = limit - 1;
    let mut more: Vec<String> = Vec::new();
    let take = |more: &mut Vec<String>, word: &str| {
        if word != prefix && !more.iter().any(|w| w == word) {
            more.push(word.to_string());
        }
    };
    let own = dictionary.count(&prefix);
    // An English word typed in a romanized style is not a misspelt romanized word.
    let other_language = own.is_none() && lexicon.secondary.iter().any(|d| d.count(&prefix).is_some());
    let spellings = lexicon.spellings.filter(|_| !other_language);
    if let Some(spellings) = spellings {
        for (word, count) in spellings.group(&prefix).map(|(group, _)| group).unwrap_or_default().iter().take(2) {
            if own.is_none_or(|own| *count > own) {
                take(&mut more, word);
            }
        }
    }
    let mut completions = dictionary.completions(&prefix, room);
    if let Some(spellings) = spellings {
        completions.extend(spellings.completions(&prefix, room));
        completions.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(b.0)));
    }
    for (word, _) in completions {
        take(&mut more, word);
    }
    if prefix.chars().count() >= 3 && dictionary.count(&prefix).is_none() && more.len() < room {
        let found = corrections(dictionary, &prefix, room, &more);
        more.extend(found);
    }
    for secondary in lexicon.secondary.iter().filter(|_| own.is_none()) {
        if more.len() >= room {
            break;
        }
        for (word, _) in secondary.completions(&prefix, room) {
            take(&mut more, word);
        }
    }
    more.truncate(room);
    std::iter::once(typed.to_string()).chain(more.iter().map(|w| match_case_and_apostrophe(w, typed))).collect()
}

/// Whether `text` is a known word, a typo with suggestions, or not judged.
pub fn spell(dictionary: &Dictionary, text: &str, limit: usize) -> SpellResult {
    if !(1..=MAX_WORD_LENGTH).contains(&text.chars().count()) || !accepts_composition(text, false) {
        return SpellResult::neutral();
    }
    let word = normalize(text);
    if !is_word(&word) {
        return SpellResult::neutral();
    }
    if dictionary.count(&word).is_some() {
        return SpellResult { status: Spelling::InDictionary, suggestions: vec![] };
    }
    if word.chars().count() < 3 {
        return SpellResult::neutral();
    }
    let max = limit.min(8);
    let matches = corrections(dictionary, &word, max.max(1), &[]);
    if matches.is_empty() {
        return SpellResult::neutral();
    }
    SpellResult {
        status: Spelling::Typo,
        suggestions: matches.iter().take(max).map(|w| match_case_and_apostrophe(w, text)).collect(),
    }
}

fn primary_language(tag: &str) -> String {
    tag.split(['-', '_']).next().unwrap_or_default().to_ascii_lowercase()
}

impl PackStore {
    /// Suggestions for a Latin input method (see [`compose`]); with a spelling key and
    /// secondary word lists as described in [`compose_lexicon`].
    pub fn latin_compose(&self, method: &str, typed: &str, limit: usize) -> Vec<String> {
        compose_lexicon(self.latin_lexicon(method).as_ref(), typed, limit)
    }

    /// Spell check `text` for a locale (`en`, `en-US`, `en_US`) with a Latin word list in use for
    /// that language. Without one, everything is neutral.
    pub fn spell(&self, locale: &str, text: &str, limit: usize) -> SpellResult {
        let language = primary_language(locale);
        if language.is_empty() {
            return SpellResult::neutral();
        }
        match self.latin_dictionary_for_language(&language) {
            Some(dictionary) => spell(dictionary, text, limit),
            None => SpellResult::neutral(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dictionary() -> Dictionary {
        Dictionary::from_words([("hello", 10), ("help", 20), ("don't", 9), ("the", 30)].map(|(w, c)| (w.to_string(), c)))
    }

    #[test]
    fn completions_respect_ranking_and_keep_typed_spelling() {
        let d = dictionary();
        assert_eq!(compose(Some(&d), "he", 4), ["he", "help", "hello"]);
        assert_eq!(compose(Some(&d), "He", 4), ["He", "Help", "Hello"]);
        assert_eq!(compose(Some(&d), "HE", 4), ["HE", "HELP", "HELLO"]);
        assert_eq!(compose(Some(&d), "Don’", 4), ["Don’", "Don’t"]);
        assert_eq!(compose(None, "he", 4), ["he"]);
    }

    #[test]
    fn a_misspelling_without_completions_offers_one_edit_corrections() {
        assert_eq!(compose(Some(&dictionary()), "teh", 4), ["teh", "the"]);
    }

    #[test]
    fn spelling_is_case_insensitive_and_accepts_curly_apostrophes() {
        assert_eq!(spell(&dictionary(), "HELLO", 4).status, Spelling::InDictionary);
        assert_eq!(spell(&dictionary(), "don’t", 4).status, Spelling::InDictionary);
    }

    #[test]
    fn transposition_is_a_typo_when_a_correction_exists() {
        let result = spell(&dictionary(), "Teh", 4);
        assert_eq!(result, SpellResult { status: Spelling::Typo, suggestions: vec!["The".into()] });
        let quiet = spell(&dictionary(), "teh", 0);
        assert_eq!(quiet.status, Spelling::Typo);
        assert!(quiet.suggestions.is_empty());
    }

    #[test]
    fn other_scripts_and_uncorrectable_tokens_are_neutral() {
        for word in ["অসমীয়া", "ৰhello", "a\u{09BC}", "hello123", "somerarelongname"] {
            assert_eq!(spell(&dictionary(), word, 4).status, Spelling::Neutral, "{word}");
        }
    }

    #[test]
    fn an_apostrophe_only_continues_a_word() {
        assert!(accepts_composition("'", true));
        assert!(!accepts_composition("'", false));
        assert!(!accepts_composition("3", true));
    }

    #[cfg(feature = "pack-sources")]
    #[test]
    fn the_spell_checker_uses_the_latin_word_list_of_the_locales_language() {
        let mut store = PackStore::new();
        for id in ["in.unsigned.layout.qwerty", "in.unsigned.input.en", "in.unsigned.dictionary.en"] {
            store.load(&crate::testing::pack(id)).unwrap();
        }
        assert_eq!(store.spell("en_US", "keyboard", 4).status, Spelling::InDictionary);
        assert_eq!(store.spell("en", "keybaord", 4).suggestions.first().map(String::as_str), Some("keyboard"));
        assert_eq!(store.spell("as-IN", "keybaord", 4).status, Spelling::Neutral);
        assert_eq!(store.spell("", "keybaord", 4).status, Spelling::Neutral);
        assert_eq!(store.latin_compose("in.unsigned.input.en", "keyb", 3)[..2], ["keyb".to_string(), "keyboard".to_string()]);
    }
}
