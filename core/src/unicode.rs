//! Character classes from Unicode properties (ICU4X data, Unicode-3.0), instead of hand-made lists.

use icu_properties::props::{
    GeneralCategory, GeneralCategoryGroup, QuotationMark, Script, SentenceTerminal, TerminalPunctuation,
};
use icu_properties::{CodePointMapData, CodePointSetData, PropertyParser};

fn category(c: char) -> GeneralCategory {
    CodePointMapData::<GeneralCategory>::new().get(c)
}

/// Sentence_Terminal: `.` `!` `?` `।` `॥` `؟` `。` …
pub fn is_sentence_terminal(c: char) -> bool {
    CodePointSetData::new::<SentenceTerminal>().contains(c)
}

/// Terminal_Punctuation: sentence terminals plus `,` `:` `;` and their counterparts in other scripts.
pub fn is_terminal_punctuation(c: char) -> bool {
    CodePointSetData::new::<TerminalPunctuation>().contains(c)
}

/// Opening brackets and quotes (general categories Ps and Pi, or Quotation_Mark).
pub fn is_opening(c: char) -> bool {
    let group = GeneralCategoryGroup::OpenPunctuation.union(GeneralCategoryGroup::InitialPunctuation);
    group.contains(category(c)) || CodePointSetData::new::<QuotationMark>().contains(c)
}

/// Closing brackets and quotes (general categories Pe and Pf, or Quotation_Mark).
pub fn is_closing(c: char) -> bool {
    let group = GeneralCategoryGroup::ClosePunctuation.union(GeneralCategoryGroup::FinalPunctuation);
    group.contains(category(c)) || CodePointSetData::new::<QuotationMark>().contains(c)
}

/// General category P (punctuation).
pub fn is_punctuation(c: char) -> bool {
    GeneralCategoryGroup::Punctuation.contains(category(c))
}

/// General category M (combining marks).
pub fn is_mark(c: char) -> bool {
    GeneralCategoryGroup::Mark.contains(category(c))
}

pub fn script(c: char) -> Script {
    CodePointMapData::<Script>::new().get(c)
}

/// The Script property value for an ISO 15924 code (`Beng`, `Deva`).
pub fn script_from_code(code: &str) -> Option<Script> {
    PropertyParser::<Script>::new().get_strict(code)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classes_cover_the_punctuation_the_old_lists_had() {
        for c in ['.', '!', '?', '।', '॥', '‼', '⁇', '⁈', '⁉', '؟', '。'] {
            assert!(is_sentence_terminal(c), "{c}");
        }
        assert!(!is_sentence_terminal(','));
        for c in ['.', ',', '?', '!', ':', ';', '।', '॥'] {
            assert!(is_terminal_punctuation(c), "{c}");
        }
        assert!(!is_terminal_punctuation('-'));
        for c in ['(', '[', '{', '"', '\'', '“', '‘', '«'] {
            assert!(is_opening(c), "{c}");
        }
        for c in [')', ']', '}', '"', '\'', '”', '’', '»'] {
            assert!(is_closing(c), "{c}");
        }
        assert!(!is_opening(')') && !is_closing('('));
        assert!(is_mark('\u{09BC}') && is_mark('\u{0301}') && !is_mark('ক'));
        assert!(is_punctuation('।') && is_punctuation(',') && is_punctuation('?') && !is_punctuation('ক') && !is_punctuation('1'));
        assert_eq!(script('ক'), script_from_code("Beng").unwrap());
        assert_eq!(script('क'), script_from_code("Deva").unwrap());
        assert_eq!(script_from_code("Bngl"), None);
    }
}
