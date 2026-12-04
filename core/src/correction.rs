use crate::spelling::Lexicon;
use crate::Dictionary;
use std::collections::HashMap;

/// Visit every one-edit ASCII neighbor leaving the first `keep` bytes alone, using a single
/// reusable scratch buffer so callers can probe a dictionary before allocating.
/// Non-ASCII inputs are ignored safely (never panics on UTF-8 boundaries).
fn for_each_edit_from(
    input: &str,
    alphabet: &[char],
    keep: usize,
    mut visit: impl FnMut(&str, f64),
) {
    if !input.is_ascii() {
        return;
    }
    let mut buf = String::with_capacity(input.len() + 1);
    let ascii_letters: Vec<char> = alphabet
        .iter()
        .copied()
        .filter(char::is_ascii_lowercase)
        .collect();
    for i in keep.min(input.len())..=input.len() {
        let (left, right) = input.split_at(i);
        for &c in &ascii_letters {
            buf.clear();
            buf.push_str(left);
            buf.push(c);
            buf.push_str(right);
            if buf != input {
                visit(&buf, 1.5);
            }
            if !right.is_empty() {
                buf.clear();
                buf.push_str(left);
                buf.push(c);
                buf.push_str(&right[1..]);
                if buf != input {
                    visit(&buf, 2.0);
                }
            }
        }
        if !right.is_empty() {
            buf.clear();
            buf.push_str(left);
            buf.push_str(&right[1..]);
            if buf != input {
                visit(&buf, 1.5);
            }
        }
        if right.len() >= 2 {
            buf.clear();
            buf.push_str(left);
            buf.push_str(&right[1..2]);
            buf.push_str(&right[..1]);
            buf.push_str(&right[2..]);
            if buf != input {
                visit(&buf, 0.5);
            }
        }
    }
}

pub(crate) fn confident(scores: HashMap<String, f64>, minimum: f64) -> Option<String> {
    confident_by(scores, minimum, 0.9)
}

fn confident_by(scores: HashMap<String, f64>, minimum: f64, margin: f64) -> Option<String> {
    let mut scores: Vec<_> = scores.into_iter().collect();
    scores.sort_unstable_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
    let (word, score) = scores.first()?;
    (*score >= minimum && scores.get(1).is_none_or(|other| score - other.1 >= margin))
        .then(|| word.clone())
}

/// What a spelling the list doesn't have, but whose key it has, costs (`kemoon` for `kemon`).
const SAME_KEY_COST: f64 = 0.5;
/// Romanized words are dense (one edit from a word is often another word) and people type many
/// words a list can't have, so corrections by edit are stricter than for English: the first
/// letter is kept, the typed word has at least 4 letters, and the winning group must be used at
/// least once in e^11 (about 60,000) words of the list and beat the next group by 1.0. Tuned on
/// the Aksharantar validation split (tools/eval-romanized.py --split valid): about 98% of human
/// spellings stay as typed there, close to the English keyboard on the same words.
const KEPT_LETTERS: usize = 1;
const MIN_EDIT_WORD: usize = 4;
const EDIT_MARGIN: f64 = 1.0;
const EDIT_MIN_SHARE: f64 = -11.0;

/// A confident correction. Words in the list or a secondary list are never changed.
/// Without spelling groups: a one-edit correction (English). With them, spellings of a listed
/// word (same key) are variants and stay as typed too; anything else gets a stricter one-edit
/// correction where every candidate stands for its group (the uses of all its spellings add up)
/// and gives the group's most common spelling.
pub(crate) fn latin_lexicon(lexicon: &Lexicon, typed: &str) -> Option<String> {
    if !(3..=24).contains(&typed.len())
        || !typed.bytes().all(|c| c.is_ascii_alphabetic())
        || typed.as_bytes()[1..].iter().any(u8::is_ascii_uppercase)
    {
        return None;
    }
    let key = typed.to_ascii_lowercase();
    if lexicon.accepts(&key) {
        return None;
    }
    let dict = lexicon.words;
    let mut corrected = match lexicon.spellings {
        None => {
            let mut scores: HashMap<String, f64> = HashMap::new();
            for_each_edit_from(&key, dict.alphabet(), 0, |word, cost| {
                if let Some(count) = dict.count(word) {
                    let score = (count as f64).ln() - cost;
                    if let Some(slot) = scores.get_mut(word) {
                        *slot = f64::max(*slot, score);
                    } else {
                        scores.insert(word.to_string(), score);
                    }
                }
            });
            confident(scores, 2.2)?
        }
        Some(spellings) => {
            let all = (spellings.total() as f64).ln();
            match spellings.group(&key) {
                // Another spelling of a listed word: a variant, kept (the strip offers the usual one).
                Some(_) => return None,
                _ if key.len() < MIN_EDIT_WORD => return None,
                _ => {
                    let mut groups: HashMap<String, f64> = HashMap::new();
                    for_each_edit_from(&key, dict.alphabet(), KEPT_LETTERS, |word, cost| {
                        if let Some((group, total)) = spellings.group(word) {
                            let extra = if dict.count(word).is_some() { 0.0 } else { SAME_KEY_COST };
                            let score = (total as f64).ln() - cost - extra;
                            let slot = groups.entry(group[0].0.clone()).or_insert(score);
                            *slot = f64::max(*slot, score);
                        }
                    });
                    confident_by(groups, all + EDIT_MIN_SHARE, EDIT_MARGIN)?
                }
            }
        }
    };
    if typed.as_bytes()[0].is_ascii_uppercase() {
        corrected[..1].make_ascii_uppercase();
    }
    Some(corrected)
}

/// An opt-in touch bias must have positive dictionary evidence for only one side.
pub(crate) fn prefer_adjacent(
    dict: &Dictionary,
    prefix: &str,
    primary: char,
    alternate: char,
) -> bool {
    if !(2..=16).contains(&prefix.len())
        || !prefix.bytes().all(|c| c.is_ascii_alphabetic())
        || !primary.is_ascii_alphabetic()
        || !alternate.is_ascii_alphabetic()
        || primary.eq_ignore_ascii_case(&alternate)
    {
        return false;
    }
    let prefix = prefix.to_ascii_lowercase();
    let primary = format!("{prefix}{}", primary.to_ascii_lowercase());
    let alternate = format!("{prefix}{}", alternate.to_ascii_lowercase());
    !dict.has_prefix(&primary)
        && (dict.count(&alternate).is_some_and(|n| n >= 12)
            || dict
                .completions(&alternate, 1)
                .first()
                .is_some_and(|(_, n)| *n >= 12))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hit_bias_requires_known_alternate_and_no_primary_evidence() {
        let dict = Dictionary::from_words(
            [("hello", 50), ("help", 20), ("held", 2)].map(|(w, n)| (w.into(), n)),
        );
        assert!(prefer_adjacent(&dict, "he", 'k', 'l'));
        assert!(!prefer_adjacent(&dict, "hel", 'p', 'l'));
        assert!(!prefer_adjacent(&dict, "h", 'w', 'e'));
        assert!(!prefer_adjacent(&dict, "he", '.', 'l'));
    }

    #[test]
    fn latin_corrects_a_strong_transposition_but_preserves_known_and_ambiguous_words() {
        let dict = Dictionary::from_words(
            [("the", 500), ("ten", 400), ("tea", 450), ("name", 3)].map(|(w, n)| (w.into(), n)),
        );
        let lexicon = Lexicon { words: &dict, spellings: None, secondary: vec![] };
        assert_eq!(latin_lexicon(&lexicon, "Teh").as_deref(), Some("The"));
        for typed in ["name", "teq", "THE", "zxk9", "t", "teh's"] {
            assert_eq!(latin_lexicon(&lexicon, typed), None, "{typed}");
        }
    }

    #[test]
    fn edits_from_ignores_non_ascii_without_panicking() {
        let mut visited = 0usize;
        for_each_edit_from("কথা", &['a', 'b'], 0, |_, _| visited += 1);
        assert_eq!(visited, 0);
    }
}
