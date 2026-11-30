//! Emoji search and suggestions over the emoji packs: the catalogue comes from an `emoji` pack
//! (Unicode emoji-test.txt) and names and keywords from `emoji_annotations` packs (CLDR JSON), one
//! per language. The core only holds behaviour; the data is whatever packs are installed.

use std::collections::HashMap;

use unsigned_resource_format::emoji::{emoji_key, EmojiAnnotations, EmojiCatalog};
pub use unsigned_resource_format::{EmojiEntry, EmojiGroup};

struct Annotation {
    entry: usize,
    name: String,
    folded_name: String,
    folded_keywords: Vec<String>,
}

pub struct EmojiIndex {
    groups: Vec<EmojiGroup>,
    positions: HashMap<String, usize>,
    languages: Vec<(String, Vec<Annotation>)>,
    names: Vec<HashMap<usize, usize>>,
}

/// Lowercase, fold curly apostrophes and decompose precomposed nukta letters (NFC keeps them
/// decomposed, but native layouts can type the precomposed code points).
pub fn fold(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.trim().chars() {
        let base = match c {
            '\u{0958}' => Some('\u{0915}'),
            '\u{0959}' => Some('\u{0916}'),
            '\u{095A}' => Some('\u{0917}'),
            '\u{095B}' => Some('\u{091C}'),
            '\u{095C}' => Some('\u{0921}'),
            '\u{095D}' => Some('\u{0922}'),
            '\u{095E}' => Some('\u{092B}'),
            '\u{095F}' => Some('\u{092F}'),
            '\u{09DC}' => Some('\u{09A1}'),
            '\u{09DD}' => Some('\u{09A2}'),
            '\u{09DF}' => Some('\u{09AF}'),
            _ => None,
        };
        match base {
            Some(b) => {
                out.push(b);
                out.push(if (b as u32) < 0x0980 { '\u{093C}' } else { '\u{09BC}' });
            }
            None if c == '’' => out.push('\''),
            None => out.extend(c.to_lowercase()),
        }
    }
    out
}

fn words(text: &str) -> impl Iterator<Item = &str> {
    text.split(|c: char| c.is_whitespace() || matches!(c, ':' | ',' | '-' | '(' | ')' | '“' | '”'))
        .filter(|w| !w.is_empty())
}

/// One emoji's name and keywords in a language.
pub struct Named<'a> {
    pub emoji: &'a str,
    pub name: &'a str,
    pub keywords: Vec<&'a str>,
}

impl EmojiIndex {
    /// Index `groups`, with names and keywords per language (each list in catalogue order).
    pub fn new(groups: Vec<EmojiGroup>, languages: Vec<(String, Vec<Named<'_>>)>) -> Result<Self, String> {
        let mut positions = HashMap::new();
        for (index, entry) in groups.iter().flat_map(|g| &g.entries).enumerate() {
            if entry.emoji.is_empty() || !(entry.tones.is_empty() || entry.tones.len() == 5) {
                return Err(format!("bad emoji entry {:?}", entry.emoji));
            }
            if positions.insert(entry.emoji.clone(), index).is_some() {
                return Err(format!("duplicate emoji {}", entry.emoji));
            }
        }
        let mut indexed = Vec::new();
        for (tag, named) in languages {
            let mut annotations = Vec::new();
            for n in named {
                let Some(&entry) = positions.get(n.emoji) else {
                    return Err(format!("name for unknown emoji {}", n.emoji));
                };
                annotations.push(Annotation {
                    entry,
                    name: n.name.to_string(),
                    folded_name: fold(n.name),
                    folded_keywords: n.keywords.iter().map(|k| fold(k)).collect(),
                });
            }
            indexed.push((tag, annotations));
        }
        let names = indexed
            .iter()
            .map(|(_, a)| a.iter().enumerate().map(|(i, a)| (a.entry, i)).collect())
            .collect();
        Ok(Self { groups, positions, languages: indexed, names })
    }

    /// The index for an emoji pack and the annotation packs of any number of languages. For each
    /// base emoji a language uses the first CLDR entry with a short name (`tts`), from
    /// annotations.json before annotationsDerived.json; derived names such as "flag: India" also
    /// match the part after the colon.
    pub fn from_packs(catalog: &EmojiCatalog, annotations: &[(&str, &EmojiAnnotations)]) -> Self {
        let wanted: HashMap<String, (usize, &str)> = catalog
            .groups
            .iter()
            .flat_map(|g| &g.entries)
            .enumerate()
            .map(|(i, e)| (emoji_key(&e.emoji), (i, e.emoji.as_str())))
            .collect();
        let mut languages = Vec::new();
        for (tag, data) in annotations {
            let mut named: HashMap<usize, Named<'_>> = HashMap::new();
            let sources = [(false, &data.annotations), (true, &data.derived)];
            for (derived, entries) in sources {
                for (emoji, entry) in entries.iter() {
                    let Some(&(index, base)) = wanted.get(&emoji_key(emoji)) else {
                        continue;
                    };
                    if named.contains_key(&index) {
                        continue;
                    }
                    let tts = entry.tts.first().map(|t| t.trim()).unwrap_or_default();
                    if tts.is_empty() {
                        continue;
                    }
                    let mut keywords: Vec<&str> = entry.default.iter().map(|w| w.trim()).filter(|w| !w.is_empty()).collect();
                    if derived {
                        if let Some((_, after)) = tts.split_once(": ") {
                            keywords.push(after);
                        }
                    }
                    let mut unique: Vec<&str> = Vec::new();
                    for k in keywords {
                        if k != tts && !unique.contains(&k) {
                            unique.push(k);
                        }
                    }
                    named.insert(index, Named { emoji: base, name: tts, keywords: unique });
                }
            }
            let mut ordered: Vec<(usize, Named<'_>)> = named.into_iter().collect();
            ordered.sort_by_key(|(i, _)| *i);
            languages.push((tag.to_string(), ordered.into_iter().map(|(_, n)| n).collect()));
        }
        Self::new(catalog.groups.clone(), languages).expect("pack data is consistent")
    }

    /// Languages with names, in the order they were added.
    pub fn languages(&self) -> Vec<&str> {
        self.languages.iter().map(|(t, _)| t.as_str()).collect()
    }

    pub fn groups(&self) -> &[EmojiGroup] {
        &self.groups
    }

    fn entry(&self, index: usize) -> &EmojiEntry {
        let mut rest = index;
        for group in &self.groups {
            if rest < group.entries.len() {
                return &group.entries[rest];
            }
            rest -= group.entries.len();
        }
        unreachable!("emoji index out of range")
    }

    fn language_index(&self, tag: &str) -> Option<usize> {
        let tag = tag.split(['-', '_']).next().unwrap_or(tag);
        self.languages.iter().position(|(t, _)| t == tag)
    }

    fn language(&self, tag: &str) -> Option<&[Annotation]> {
        self.language_index(tag).map(|i| self.languages[i].1.as_slice())
    }

    /// The CLDR short name of a base emoji in a language.
    pub fn name(&self, emoji: &str, language: &str) -> Option<&str> {
        let entry = *self.positions.get(emoji)?;
        let language = self.language_index(language)?;
        let annotation = *self.names[language].get(&entry)?;
        Some(&self.languages[language].1[annotation].name)
    }

    /// Emoji whose name or keywords match every word of `query`, in any bundled language.
    /// Whole-name and whole-keyword matches rank first, then whole words, then word prefixes,
    /// then (for words of three or more letters) keyword substrings; ties keep Unicode's order.
    pub fn search(&self, query: &str, limit: usize) -> Vec<String> {
        let query = fold(query);
        let terms: Vec<&str> = words(&query).collect();
        if terms.is_empty() || limit == 0 {
            return Vec::new();
        }
        let mut best: HashMap<usize, u32> = HashMap::new();
        for (_, annotations) in &self.languages {
            for a in annotations {
                let score = score(a, &query, &terms);
                if score > 0 {
                    let slot = best.entry(a.entry).or_insert(0);
                    *slot = (*slot).max(score);
                }
            }
        }
        let mut ranked: Vec<(usize, u32)> = best.into_iter().collect();
        ranked.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        ranked
            .into_iter()
            .take(limit)
            .map(|(i, _)| self.entry(i).emoji.clone())
            .collect()
    }

    /// Emoji for a whole typed word in one language: its CLDR name first, then names that
    /// contain the word (shorter names first), then emoji that have it as a keyword unless the
    /// keyword is too broad (more than [`MAX_KEYWORD_EMOJI`] emoji, such as "face").
    pub fn suggestions(&self, language: &str, word: &str, limit: usize) -> Vec<String> {
        let word = fold(word);
        let Some(annotations) = self.language(language) else {
            return Vec::new();
        };
        if word.chars().count() < 2 || limit == 0 {
            return Vec::new();
        }
        let named = annotations.iter().filter(|a| a.folded_name == word).map(|a| a.entry);
        let mut in_name: Vec<(usize, usize)> = annotations
            .iter()
            .filter(|a| a.folded_name != word && words(&a.folded_name).any(|w| w == word))
            .map(|a| (words(&a.folded_name).count(), a.entry))
            .collect();
        in_name.sort();
        let mut keyword: Vec<usize> = annotations
            .iter()
            .filter(|a| a.folded_keywords.iter().any(|k| *k == word))
            .map(|a| a.entry)
            .collect();
        if keyword.len() > MAX_KEYWORD_EMOJI {
            keyword.clear();
        }
        let mut seen = Vec::new();
        for i in named.chain(in_name.into_iter().map(|(_, i)| i)).chain(keyword) {
            if !seen.contains(&i) {
                seen.push(i);
            }
        }
        seen.into_iter()
            .take(limit)
            .map(|i| self.entry(i).emoji.clone())
            .collect()
    }
}

/// A keyword shared by more emoji than this (such as "face") is not a suggestion.
pub const MAX_KEYWORD_EMOJI: usize = 6;

fn score(a: &Annotation, query: &str, terms: &[&str]) -> u32 {
    if a.folded_name == query {
        return 10_000;
    }
    if a.folded_keywords.iter().any(|k| k == query) {
        return 9_000;
    }
    let texts = || std::iter::once(&a.folded_name).chain(a.folded_keywords.iter());
    let mut total = 0;
    for term in terms {
        let mut term_score = 0;
        for text in texts() {
            for w in words(text) {
                if w == *term {
                    term_score = term_score.max(3);
                } else if w.starts_with(term) {
                    term_score = term_score.max(2);
                }
            }
            if term_score == 0 && term.chars().count() >= 3 && text.contains(term) {
                term_score = 1;
            }
        }
        if term_score == 0 {
            return 0;
        }
        let in_name = words(&a.folded_name).any(|w| w.starts_with(term));
        total += term_score * 100 + if in_name { 50 } else { 0 };
    }
    total
}

#[cfg(test)]
mod tests {
    use super::*;

    fn group(id: &str, emoji: &[&str]) -> EmojiGroup {
        EmojiGroup { id: id.into(), entries: emoji.iter().map(|e| EmojiEntry { emoji: e.to_string(), tones: vec![] }).collect() }
    }

    fn named<'a>(rows: &[(&'a str, &'a str, &[&'a str])]) -> Vec<Named<'a>> {
        rows.iter().map(|(emoji, name, keywords)| Named { emoji, name, keywords: keywords.to_vec() }).collect()
    }

    fn index() -> EmojiIndex {
        let mut people = group("people", &["👋"]);
        people.entries[0].tones = ["👋🏻", "👋🏼", "👋🏽", "👋🏾", "👋🏿"].map(String::from).to_vec();
        let groups = vec![group("smileys", &["😀", "😍"]), people, group("food", &["🍕", "🍔"])];
        let en = named(&[
            ("😀", "grinning face", &["face", "grin", "happy"]),
            ("😍", "smiling face with heart-eyes", &["face", "love", "eye"]),
            ("👋", "waving hand", &["hand", "wave", "waving"]),
            ("🍕", "pizza", &["cheese", "food", "slice"]),
            ("🍔", "hamburger", &["burger", "food"]),
        ]);
        let hi = named(&[("🍕", "पिज़्ज़ा स्लाइस", &["पिज़्ज़ा", "खाना"])]);
        EmojiIndex::new(groups, vec![("en".into(), en), ("hi".into(), hi)]).unwrap()
    }

    #[test]
    fn parses_groups_in_order_with_skin_tones() {
        let i = index();
        let ids: Vec<&str> = i.groups().iter().map(|g| g.id.as_str()).collect();
        assert_eq!(ids, ["smileys", "people", "food"]);
        assert_eq!(i.groups()[1].entries[0].tones, ["👋🏻", "👋🏼", "👋🏽", "👋🏾", "👋🏿"]);
        assert!(i.groups()[0].entries[0].tones.is_empty());
    }

    #[test]
    fn rejects_malformed_data() {
        let mut bad_tones = group("a", &["👋"]);
        bad_tones.entries[0].tones = vec!["👋🏻".into()];
        assert!(EmojiIndex::new(vec![bad_tones], vec![]).is_err());
        assert!(EmojiIndex::new(vec![group("a", &["😀", "😀"])], vec![]).is_err());
        let unknown = named(&[("🍕", "pizza", &[])]);
        assert!(EmojiIndex::new(vec![group("a", &["😀"])], vec![("en".into(), unknown)]).is_err());
    }

    #[test]
    fn search_ranks_whole_name_over_keyword_and_prefix() {
        let i = index();
        assert_eq!(i.search("pizza", 5), ["🍕"]);
        assert_eq!(i.search("food", 5), ["🍕", "🍔"]);
        assert_eq!(i.search("ham", 5), ["🍔"]);
        assert_eq!(i.search("FACE", 5), ["😀", "😍"]);
        assert_eq!(i.search("heart eyes", 5), ["😍"]);
        assert_eq!(i.search("face wav", 5), Vec::<String>::new());
        assert_eq!(i.search("  ", 5), Vec::<String>::new());
        assert_eq!(i.search("food", 1), ["🍕"]);
    }

    #[test]
    fn search_matches_other_languages_and_precomposed_nukta() {
        let i = index();
        assert_eq!(i.search("पिज़्ज़ा", 5), ["🍕"]);
        // U+095B (precomposed ज़) as a native layout types it.
        assert_eq!(i.search("पि\u{095B}्\u{095B}ा", 5), ["🍕"]);
    }

    #[test]
    fn suggestions_need_a_whole_word_in_the_typing_language() {
        let i = index();
        assert_eq!(i.suggestions("en", "pizza", 2), ["🍕"]);
        assert_eq!(i.suggestions("en", "Pizza", 2), ["🍕"]);
        assert_eq!(i.suggestions("en", "pizz", 2), Vec::<String>::new());
        assert_eq!(i.suggestions("en", "love", 2), ["😍"]);
        assert_eq!(i.suggestions("en", "hand", 2), ["👋"]);
        assert_eq!(i.suggestions("en", "face", 3), ["😀", "😍"]);
        assert_eq!(i.suggestions("hi", "पिज़्ज़ा", 2), ["🍕"]);
        assert_eq!(i.suggestions("hi", "pizza", 2), Vec::<String>::new());
        assert_eq!(i.suggestions("fr", "pizza", 2), Vec::<String>::new());
        assert_eq!(i.suggestions("en-IN", "food", 1), ["🍕"]);
    }

    #[test]
    fn broad_keywords_do_not_suggest() {
        let emoji: Vec<String> = (0..=MAX_KEYWORD_EMOJI).map(|n| char::from_u32(0x1F600 + n as u32).unwrap().to_string()).collect();
        let names: Vec<String> = (0..=MAX_KEYWORD_EMOJI).map(|n| format!("thing {n}")).collect();
        let rows: Vec<Named<'_>> = emoji.iter().zip(&names).map(|(e, n)| Named { emoji: e, name: n, keywords: vec!["face"] }).collect();
        let refs: Vec<&str> = emoji.iter().map(String::as_str).collect();
        let i = EmojiIndex::new(vec![group("a", &refs)], vec![("en".into(), rows)]).unwrap();
        assert_eq!(i.suggestions("en", "face", 3), Vec::<String>::new());
        assert_eq!(i.suggestions("en", "thing 0", 3), ["😀"]);
        // A word in the names still suggests, shortest name first.
        assert_eq!(i.suggestions("en", "thing", 2), ["😀", "😁"]);
    }

    #[test]
    fn cldr_names_prefer_annotations_and_derived_names_add_the_part_after_the_colon() {
        use unsigned_resource_format::emoji::Annotation;
        let catalog = EmojiCatalog { version: "18.0".into(), groups: vec![group("flags", &["🇮🇳", "☺\u{FE0F}"])] };
        let entry = |tts: &str, default: &[&str]| Annotation { tts: vec![tts.into()], default: default.iter().map(|d| d.to_string()).collect() };
        let data = EmojiAnnotations {
            annotations: vec![("☺".into(), entry("smiling face", &["face", "smiling face", "face"]))],
            derived: vec![("☺".into(), entry("ignored", &[])), ("🇮🇳".into(), entry("flag: India", &["flag"]))],
        };
        let i = EmojiIndex::from_packs(&catalog, &[("en", &data)]);
        assert_eq!(i.name("☺\u{FE0F}", "en"), Some("smiling face"));
        assert_eq!(i.name("🇮🇳", "en"), Some("flag: India"));
        assert_eq!(i.suggestions("en", "india", 2), ["🇮🇳"]);
        assert_eq!(i.languages(), ["en"]);
    }
}
