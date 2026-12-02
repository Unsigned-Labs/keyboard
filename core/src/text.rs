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

use crate::unicode::{is_closing, is_opening, is_sentence_terminal, is_terminal_punctuation};

/// Whether the next letter typed after `before` should be a capital.
pub fn auto_capitalize(before: &str, mode: CapsMode) -> bool {
    let text = before.trim_end_matches(is_opening);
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
    let body = trimmed.trim_end_matches(is_closing);
    match body.chars().next_back() {
        None => true,
        Some('.') => !abbreviation(&body[..body.len() - 1]),
        Some(c) => is_sentence_terminal(c),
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

/// Whether a second space after `before` should become a full stop: `before` ends with one
/// space right after a word (or a closing quote or bracket after one).
pub fn double_space_full_stop(before: &str) -> bool {
    let Some(text) = before.strip_suffix(' ') else {
        return false;
    };
    text.trim_end_matches(is_closing)
        .graphemes(true)
        .next_back()
        .and_then(|g| g.chars().next())
        .is_some_and(char::is_alphanumeric)
}

/// Whether to insert a space before `next` because `before` ends with punctuation typed right
/// after a word (`hi,` + `t` → `hi, t`; `3.` + `5` stays `3.5`). The punctuation is the input
/// method's `autospace_after` list, or else Unicode's Terminal_Punctuation (`. , ? ! : ; । ॥`…).
pub fn autospace_after_punctuation(before: &str, next: &str, marks: Option<&[String]>) -> bool {
    let autospace = |c: char| match marks {
        Some(marks) => marks.iter().any(|m| m.chars().eq(std::iter::once(c))),
        None => is_terminal_punctuation(c),
    };
    let mut chars = before.chars().rev();
    chars.next().is_some_and(autospace)
        && chars.next().is_some_and(|c| !c.is_whitespace())
        && next.chars().next().is_some_and(char::is_alphabetic)
}

fn is_word(segment: &str) -> bool {
    segment.chars().any(char::is_alphanumeric)
}

fn is_space(segment: &str) -> bool {
    segment.chars().all(char::is_whitespace)
}

/// Where deleting one word back from the end of `before` starts: the spaces before the cursor,
/// then one word or one run of punctuation. A line break ends the step, so it never joins lines
/// with the word above. Boundaries are Unicode word boundaries, which never split a grapheme.
pub fn previous_word_start(before: &str) -> usize {
    let mut segments = before.split_word_bound_indices().rev().peekable();
    let mut start = before.len();
    while let Some(&(i, segment)) = segments.peek() {
        if !is_space(segment) {
            break;
        }
        start = i;
        segments.next();
        if segment.contains('\n') {
            return start;
        }
    }
    match segments.next() {
        None => start,
        Some((i, segment)) if is_word(segment) => i,
        Some((mut i, _)) => {
            while let Some(&(j, segment)) = segments.peek() {
                if is_word(segment) || is_space(segment) {
                    break;
                }
                i = j;
                segments.next();
            }
            i
        }
    }
}

/// The starts of up to `limit` successive word deletions back from the end of `before`.
pub fn previous_word_starts(before: &str, limit: usize) -> Vec<usize> {
    let mut starts = Vec::new();
    let mut end = before.len();
    while starts.len() < limit && end > 0 {
        let start = previous_word_start(&before[..end]);
        if start == end {
            break;
        }
        starts.push(start);
        end = start;
    }
    starts
}

/// Bytes covered by `count` grapheme clusters at the start of `text` (`forward`) or at its end.
pub fn grapheme_steps(text: &str, forward: bool, count: usize) -> usize {
    if forward {
        text.graphemes(true).take(count).map(str::len).sum()
    } else {
        text.graphemes(true).rev().take(count).map(str::len).sum()
    }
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
    fn double_space_needs_a_word_before_a_single_space() {
        for yes in ["hello ", "ভাষা ", "नमस्ते ", "ক্ ", "said\") ", "2026 "] {
            assert!(double_space_full_stop(yes), "{yes:?}");
        }
        for no in ["", " ", "hello", "hello  ", "hello. ", "hello, ", "ঘৰ। "] {
            assert!(!double_space_full_stop(no), "{no:?}");
        }
    }

    #[test]
    fn autospace_only_between_punctuation_and_a_letter() {
        let auto = |before, next| autospace_after_punctuation(before, next, None);
        assert!(auto("hi,", "t"));
        assert!(auto("ঘৰ।", "ক"));
        assert!(auto("Hi!", "Y"));
        assert!(auto("a;", "b"));
        assert!(!auto("3.", "5"));
        assert!(!auto("hi, ", "t"));
        assert!(!auto(" .", "t"));
        assert!(!auto("hi", "t"));
        assert!(!auto("hi,", "("));
        assert!(!auto("hi-", "t"));
    }

    #[test]
    fn an_input_method_can_choose_its_autospace_punctuation() {
        let only_comma = ["," .to_string()];
        assert!(autospace_after_punctuation("hi,", "t", Some(&only_comma)));
        assert!(!autospace_after_punctuation("hi.", "t", Some(&only_comma)));
        assert!(!autospace_after_punctuation("hi,", "t", Some(&[])));
    }

    #[test]
    fn word_steps_take_spaces_then_a_word_or_punctuation() {
        fn steps(t: &str) -> Vec<&str> {
            previous_word_starts(t, 10).into_iter().map(|i| &t[i..]).collect()
        }
        assert_eq!(steps("one two  "), ["two  ", "one two  "]);
        assert_eq!(steps("so... ok"), ["ok", "... ok", "so... ok"]);
        assert_eq!(steps("আমি ভাষা।"), ["।", "ভাষা।", "আমি ভাষা।"]);
        assert_eq!(steps("नमस्ते दुनिया"), ["दुनिया", "नमस्ते दुनिया"]);
        assert_eq!(steps("it's 👍🏽"), ["👍🏽", "it's 👍🏽"]);
        assert_eq!(steps("line\n  "), ["\n  ", "line\n  "]);
        assert_eq!(previous_word_start(""), 0);
        assert_eq!(previous_word_starts("a b c", 2).len(), 2);
    }

    #[test]
    fn cursor_steps_cover_whole_graphemes() {
        assert_eq!(grapheme_steps("ক্ষা", true, 1), "ক্ষা".len());
        assert_eq!(grapheme_steps("ab👩‍💻", false, 1), "👩‍💻".len());
        assert_eq!(grapheme_steps("ab👩‍💻", false, 2), "b👩‍💻".len());
        assert_eq!(grapheme_steps("নমস্কাৰ", true, 2), "নম".len());
        assert_eq!(grapheme_steps("a", true, 5), 1);
        assert_eq!(grapheme_steps("", false, 1), 0);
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
