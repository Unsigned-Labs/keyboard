use crate::Dictionary;
use std::collections::HashMap;

/// One ASCII edit; bounded by the caller. Transpositions cost less than substitutions.
fn edits(input: &str, alphabet: &[char]) -> HashMap<String, f64> {
    let mut out = HashMap::new();
    let mut add = |word: String, cost: f64| {
        if word != input {
            let slot = out.entry(word).or_insert(cost);
            *slot = f64::min(*slot, cost);
        }
    };
    for i in 0..=input.len() {
        let (left, right) = input.split_at(i);
        for c in alphabet.iter().filter(|c| c.is_ascii_lowercase()) {
            add(format!("{left}{c}{right}"), 1.5);
            if !right.is_empty() {
                add(format!("{left}{c}{}", &right[1..]), 2.0);
            }
        }
        if !right.is_empty() {
            add(format!("{left}{}", &right[1..]), 1.5);
        }
        if right.len() >= 2 {
            add(
                format!("{left}{}{}{}", &right[1..2], &right[..1], &right[2..]),
                0.5,
            );
        }
    }
    out
}

pub(crate) fn confident(scores: HashMap<String, f64>, minimum: f64) -> Option<String> {
    let mut scores: Vec<_> = scores.into_iter().collect();
    scores.sort_unstable_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
    let (word, score) = scores.first()?;
    (*score >= minimum && scores.get(1).is_none_or(|other| score - other.1 >= 0.9))
        .then(|| word.clone())
}

pub fn latin(dict: &Dictionary, typed: &str) -> Option<String> {
    if !(3..=24).contains(&typed.len())
        || !typed.bytes().all(|c| c.is_ascii_alphabetic())
        || typed.as_bytes()[1..].iter().any(u8::is_ascii_uppercase)
    {
        return None;
    }
    let key = typed.to_ascii_lowercase();
    if dict.count(&key).is_some() {
        return None;
    }
    let scores = edits(&key, dict.alphabet())
        .into_iter()
        .filter_map(|(word, cost)| {
            let count = dict.count(&word)?;
            Some((word, (count as f64).ln() - cost))
        })
        .collect();
    let mut corrected = confident(scores, 2.2)?;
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
        assert_eq!(latin(&dict, "Teh").as_deref(), Some("The"));
        for typed in ["name", "teq", "THE", "zxk9", "t", "teh's"] {
            assert_eq!(latin(&dict, typed), None, "{typed}");
        }
    }
}
