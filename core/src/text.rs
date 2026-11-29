//! Editing rules every keyboard client shares. Offsets are byte indices into the given text.

use unicode_segmentation::UnicodeSegmentation;

/// What the editor asked to capitalise (Android `InputType` caps flags, HTML `autocapitalize`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CapsMode {
    None,
    Characters,
    Words,
    Sentences,
}

const OPENING: &[char] = &['(', '[', '{', '"', '\'', '“', '‘', '«', '¿', '¡'];
const CLOSING: &[char] = &[')', ']', '}', '"', '\'', '”', '’', '»'];
const TERMINATORS: &[char] = &['.', '!', '?', '।', '॥', '…', '‼', '⁇', '⁈', '⁉', '؟', '。'];

/// Whether the next letter typed after `before` should be a capital.
pub fn auto_capitalize(before: &str, mode: CapsMode) -> bool {
    let text = before.trim_end_matches(OPENING);
    match mode {
        CapsMode::None => false,
        CapsMode::Characters => true,
        CapsMode::Words => text.chars().next_back().map_or(true, char::is_whitespace),
        CapsMode::Sentences => sentence_start(text),
    }
}

fn sentence_start(text: &str) -> bool {
    let trimmed = text.trim_end();
    if trimmed.is_empty() {
        return true;
    }
    if trimmed.len() == text.len() {
        return false;
    }
    if text[trimmed.len()..].contains('\n') {
        return true;
    }
    let body = trimmed.trim_end_matches(CLOSING);
    match body.chars().next_back() {
        None => true,
        Some('.') => !abbreviation(&body[..body.len() - 1]),
        Some(c) => TERMINATORS.contains(&c),
    }
}

/// `e.g.` or `U.S.`: the word before the final dot has a dot between letters.
fn abbreviation(before_dot: &str) -> bool {
    let word = before_dot.rsplit(char::is_whitespace).next().unwrap_or("");
    word.contains('.') && !word.ends_with('.')
}

/// The word ending `before`, if it is a lower-case spelling of one of `words` (`i` → `I`).
/// Returns where it starts and its replacement. With `complete` false, `before` may start
/// inside a word, so a word at its very start is not trusted.
pub fn capitalized_word(before: &str, complete: bool, words: &[String]) -> Option<(usize, String)> {
    let (start, word) = before.split_word_bound_indices().next_back()?;
    if (start == 0 && !complete)
        || !word.chars().any(char::is_alphabetic)
        || word.chars().any(char::is_uppercase)
    {
        return None;
    }
    words
        .iter()
        .find(|w| w.as_str() != word && w.to_lowercase() == word)
        .map(|w| (start, w.clone()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sentence_capitals_follow_terminators_and_line_starts() {
        let caps = |t| auto_capitalize(t, CapsMode::Sentences);
        for yes in ["", "Hi. ", "Hi!  ", "Why? ", "ঘৰ। ", "घर। ", "Done.\" ", "(", "One\n", "Line.\n\"", "Wait... "] {
            assert!(caps(yes), "{yes:?}");
        }
        for no in ["Hi", "Hi.", "Hi ", "e.g. ", "U.S. ", "ঘৰ ", "3.5 "] {
            assert!(!caps(no), "{no:?}");
        }
    }

    #[test]
    fn other_modes() {
        assert!(auto_capitalize("new york", CapsMode::Characters));
        assert!(auto_capitalize("new ", CapsMode::Words));
        assert!(!auto_capitalize("new", CapsMode::Words));
        assert!(!auto_capitalize("", CapsMode::None));
    }

    #[test]
    fn capitalises_listed_words_typed_in_lower_case() {
        let words = vec!["I".to_string(), "I'm".to_string()];
        assert_eq!(capitalized_word("so i", true, &words), Some((3, "I".into())));
        assert_eq!(capitalized_word("i'm", true, &words), Some((0, "I'm".into())));
        assert_eq!(capitalized_word("i", false, &words), None);
        assert_eq!(capitalized_word("hi", true, &words), None);
        assert_eq!(capitalized_word("so I", true, &words), None);
        assert_eq!(capitalized_word("i ", true, &words), None);
    }
}
