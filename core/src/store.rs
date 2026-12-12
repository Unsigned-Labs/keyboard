//! The active packs and everything the engine computes from them.
//!
//! [`PackStore`] holds the packs that are in use (the [`crate::manager::PackManager`] decides which)
//! and answers every runtime question: candidates, conversion, corrections, predictions, emoji,
//! kaomoji, layout projections, themes. Apps on every platform call the same methods.

use std::collections::HashMap;
use std::sync::OnceLock;

use serde_json::{json, Value};
use unsigned_resource_format::{
    DictionaryFlag, InputMethod, KaomojiCategory, KeyboardLayout, LayoutInput, LayoutRole, Manifest, NumberingData, Pack, PackInfo,
    Payload, ResourceError, ResourceKind, Theme, WordApostrophe,
};

use crate::dictionary::word_lookup_key;
use crate::emoji::EmojiIndex;
use crate::{Candidate, CandidateKind, CandidateModel, Dictionary, Transliterator};

struct WordList {
    lookup: Dictionary,
    /// The list's script when `word_apostrophe` is `canonical`.
    canonical_apostrophe: Option<icu_properties::props::Script>,
    /// Lookup key → (never suggest, offensive).
    flags: HashMap<String, (bool, bool)>,
    bigrams: HashMap<String, HashMap<String, u64>>,
    /// Spelling groups, when the list has a spelling key.
    spellings: Option<crate::spelling::Spellings>,
    spelling_key: Option<unsigned_resource_format::SpellingKey>,
}

impl WordList {
    /// All uses of all words.
    fn total(&self) -> u64 {
        self.lookup.entries().map(|(_, count)| count).fold(0, u64::saturating_add).max(1)
    }

    /// This list with the words, pairs and flags of lists that extend it. An extending list's
    /// counts are scaled to this list's size, so each list's relative frequencies keep their
    /// weight whatever size of corpus it was counted in.
    fn merged(&self, extras: &[&WordList]) -> WordList {
        let mut words: HashMap<String, u64> = self.lookup.entries().map(|(w, c)| (w.to_string(), c)).collect();
        let mut bigrams = self.bigrams.clone();
        let mut flags = self.flags.clone();
        let total = self.total() as f64;
        for extra in extras {
            let factor = total / extra.total() as f64;
            let scaled = |count: u64| ((count as f64 * factor).round() as u64).max(1);
            for (word, count) in extra.lookup.entries() {
                let slot = words.entry(word.to_string()).or_default();
                *slot = slot.saturating_add(scaled(count));
            }
            for (word, pairs) in &extra.bigrams {
                let followers = bigrams.entry(word.clone()).or_default();
                for (next, count) in pairs {
                    let slot = followers.entry(next.clone()).or_default();
                    *slot = slot.saturating_add(scaled(*count));
                }
            }
            for (word, (never, offensive)) in &extra.flags {
                let slot = flags.entry(word.clone()).or_default();
                slot.0 |= never;
                slot.1 |= offensive;
            }
        }
        let lookup = Dictionary::new(&words, self.canonical_apostrophe);
        let spellings = self.spelling_key.clone().map(|key| crate::spelling::Spellings::new(key, &lookup));
        WordList { lookup, canonical_apostrophe: self.canonical_apostrophe, flags, bigrams, spellings, spelling_key: self.spelling_key.clone() }
    }
}

/// A word list that adds to another one (`dictionary.extends`).
struct Supplement {
    base: String,
    language: Option<String>,
    script: Option<String>,
    list: WordList,
}

/// A word list slot: either standalone or merged with active supplements.
enum WordListSlot {
    Base(WordList),
    Augmented { base: WordList, merged: Box<WordList> },
}

impl WordListSlot {
    fn active(&self) -> &WordList {
        match self {
            Self::Base(w) => w,
            Self::Augmented { merged, .. } => merged,
        }
    }

    fn own(&self) -> &WordList {
        match self {
            Self::Base(w) | Self::Augmented { base: w, .. } => w,
        }
    }

    fn into_own(self) -> WordList {
        match self {
            Self::Base(w) | Self::Augmented { base: w, .. } => w,
        }
    }
}

/// Active packs by id.
#[derive(Default)]
pub struct PackStore {
    packs: HashMap<String, Pack>,
    transliterators: HashMap<String, (Transliterator, CandidateModel)>,
    /// Word lists in use, by id; a list with active supplements stores both its base and merged forms.
    words: HashMap<String, WordListSlot>,
    /// Lists that extend another list, by their own id.
    supplements: HashMap<String, Supplement>,
    emoji: OnceLock<Option<EmojiIndex>>,
    gestures: OnceLock<HashMap<String, OnceLock<Vec<crate::gesture::GestureWord>>>>,
}

/// What apps show about a pack from its manifest alone, loaded or not: the [`PackInfo`] header,
/// `description`, `requires`, the `input_method` section and `dictionary.extends`. `active` says
/// whether the pack is in use (a switched-off pack is installed but not loaded).
pub fn manifest_facts(manifest: &Manifest, active: bool) -> Value {
    let mut value = json!(manifest.info());
    value["active"] = json!(active);
    if let Some(description) = &manifest.description {
        value["description"] = json!(description);
    }
    value["requires"] = json!(manifest.requires);
    if let Some(method) = &manifest.input_method {
        value["input_method"] = json!(method);
    }
    if let Some(base) = manifest.dictionary.as_ref().and_then(|d| d.extends.as_ref()) {
        value["dictionary"] = json!({ "extends": base });
    }
    value
}

impl PackStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Read a pack ZIP and add it (replacing a pack with the same id). Prefer
    /// [`crate::manager::PackManager`], which also checks dependencies and versions.
    pub fn load(&mut self, bytes: &[u8]) -> Result<PackInfo, ResourceError> {
        Ok(self.insert(Pack::from_zip(bytes)?))
    }

    fn invalidate_caches(&mut self, kind: ResourceKind) {
        if matches!(kind, ResourceKind::Emoji | ResourceKind::EmojiAnnotations) {
            self.emoji = OnceLock::new();
        }
        if matches!(
            kind,
            ResourceKind::InputMethod
                | ResourceKind::Dictionary
                | ResourceKind::Transliteration
                | ResourceKind::KeyboardLayout
        ) {
            self.gestures = OnceLock::new();
        }
    }

    /// Add a parsed pack, replacing one with the same id.
    pub fn insert(&mut self, mut pack: Pack) -> PackInfo {
        let info = pack.info();
        self.remove(&info.id);
        self.invalidate_caches(pack.kind());
        let mut word_list = None;
        match &mut pack.payload {
            Payload::Transliteration(schema) => {
                let model = CandidateModel::new(schema);
                self.transliterators.insert(info.id.clone(), (Transliterator::new((**schema).clone()), model));
            }
            Payload::Dictionary(dictionary) => {
                let canonical = pack
                    .manifest
                    .dictionary
                    .as_ref()
                    .filter(|d| d.word_apostrophe == Some(WordApostrophe::Canonical))
                    .and(pack.manifest.script.as_deref())
                    .and_then(crate::unicode::script_from_code);
                let mut flags: HashMap<String, (bool, bool)> = HashMap::new();
                for (word, kinds) in &dictionary.flags {
                    let entry = flags.entry(word_lookup_key(canonical, &word.to_lowercase())).or_default();
                    entry.0 |= kinds.contains(&DictionaryFlag::NoSuggest);
                    entry.1 |= kinds.contains(&DictionaryFlag::Offensive);
                }
                // The words live in the sorted lookup table only.
                let words = std::mem::take(&mut dictionary.words);
                let lookup = Dictionary::new(&words, canonical);
                let spelling_key = pack.manifest.dictionary.as_ref().and_then(|d| d.spelling_key.clone());
                let spellings = spelling_key.clone().map(|key| crate::spelling::Spellings::new(key, &lookup));
                word_list = Some(WordList {
                    lookup,
                    canonical_apostrophe: canonical,
                    flags,
                    bigrams: std::mem::take(&mut dictionary.bigrams),
                    spellings,
                    spelling_key,
                });
            }
            _ => {}
        }
        let extends = pack.manifest.dictionary.as_ref().and_then(|d| d.extends.clone());
        let (language, script) = (pack.manifest.language.clone(), pack.manifest.script.clone());
        self.packs.insert(info.id.clone(), pack);
        if let Some(list) = word_list {
            let base = match extends {
                Some(base) => {
                    self.supplements.insert(info.id.clone(), Supplement { base: base.clone(), language, script, list });
                    base
                }
                None => {
                    self.words.insert(info.id.clone(), WordListSlot::Base(list));
                    info.id.clone()
                }
            };
            self.merge_supplements(&base);
        }
        info
    }

    /// Store `base`'s word list merged with the active lists extending it (same language and
    /// script), or as its own pack has it when there are none.
    fn merge_supplements(&mut self, base: &str) {
        let Some(pack) = self.packs.get(base) else { return };
        let (language, script) = (&pack.manifest.language, &pack.manifest.script);
        let mut ids: Vec<&String> = self
            .supplements
            .iter()
            .filter(|(_, s)| s.base == base && &s.language == language && &s.script == script)
            .map(|(id, _)| id)
            .collect();
        ids.sort();
        let Some(slot) = self.words.remove(base) else { return };
        let own = slot.into_own();
        if ids.is_empty() {
            self.words.insert(base.to_string(), WordListSlot::Base(own));
            return;
        }
        let extras: Vec<&WordList> = ids.iter().map(|id| &self.supplements[*id].list).collect();
        let merged = Box::new(own.merged(&extras));
        self.words.insert(base.to_string(), WordListSlot::Augmented { base: own, merged });
    }

    pub fn remove(&mut self, id: &str) {
        if let Some(pack) = self.packs.remove(id) {
            self.invalidate_caches(pack.kind());
        }
        self.transliterators.remove(id);
        self.words.remove(id);
        if let Some(supplement) = self.supplements.remove(id) {
            self.merge_supplements(&supplement.base);
        }
    }

    pub fn clear(&mut self) {
        *self = Self::default();
    }

    pub fn get(&self, id: &str) -> Option<&Pack> {
        self.packs.get(id)
    }

    pub(crate) fn pack_ids(&self) -> Vec<String> {
        self.packs.keys().cloned().collect()
    }

    pub fn list(&self) -> Vec<PackInfo> {
        let mut all: Vec<PackInfo> = self.packs.values().map(Pack::info).collect();
        all.sort_by(|a, b| a.id.cmp(&b.id));
        all
    }

    fn input_method(&self, id: &str) -> Option<(&Pack, &InputMethod)> {
        match self.packs.get(id) {
            Some(pack @ Pack { payload: Payload::InputMethod(method), .. }) => Some((pack, method)),
            _ => None,
        }
    }

    fn word_list(&self, method: &InputMethod) -> Option<&WordList> {
        method.dictionary.as_deref().and_then(|id| self.words.get(id)).map(WordListSlot::active)
    }

    /// Decode using only the active method's installed dictionary and actual visible geometry.
    pub fn gesture(&self, id: &str, request: &crate::gesture::GestureRequest) -> crate::gesture::GestureResult {
        let Some((_, method)) = self.input_method(id) else { return Default::default(); };
        let Some(layout) = self.layout(&method.layout) else { return Default::default(); };
        if layout.input != LayoutInput::Latin || layout.role != LayoutRole::Letters { return Default::default(); }
        let Some(list) = self.word_list(method) else { return Default::default(); };
        let indexes = self.gestures.get_or_init(|| self.packs.iter().filter(|(_,p)| matches!(p.payload,Payload::InputMethod(_)))
            .map(|(id,_)|(id.clone(),OnceLock::new())).collect());
        let Some(index) = indexes.get(id) else { return Default::default(); };
        let words = index.get_or_init(|| {
            let inverse = method.transliteration.as_ref().and_then(|id|self.transliterators.get(id))
                .map(|(t,_)|crate::gesture_readings::InverseReadings::new(t.get_schema()));
            let mut words = Vec::new();
            for (word,count) in list.lookup.entries() {
                let flags = list.flags.get(&word.to_lowercase()).copied().unwrap_or_default();
                if flags.0 {continue;}
                let readings = inverse.as_ref().map(|i|i.readings(word)).unwrap_or_else(||vec![word.to_lowercase()]);
                for reading in readings {
                    if !(2..=32).contains(&reading.len()) || !reading.chars().all(|c|c.is_ascii_alphabetic()) {continue;}
                    words.push(crate::gesture::GestureWord{text:word.to_string(),reading,count,offensive:flags.1});
                }
            }
            words
        });
        crate::gesture::decode(words, request)
    }

    fn numbering(&self) -> Option<&NumberingData> {
        self.packs.values().find_map(|p| match &p.payload {
            Payload::CldrData(data) => Some(data),
            _ => None,
        })
    }

    /// The layout apps render: the pack's projection with the script's digits from CLDR (the
    /// layout's `numbering` system, or for direct layouts the language's native one).
    pub fn layout(&self, id: &str) -> Option<KeyboardLayout> {
        let pack = self.packs.get(id)?;
        let Payload::KeyboardLayout(layout) = &pack.payload else {
            return None;
        };
        let mut layout = layout.clone();
        let options = pack.manifest.layout.as_ref()?;
        let numbering = self.numbering();
        layout.digits = match (&options.numbering, numbering) {
            (Some(system), Some(data)) => data.digits.get(system).cloned().unwrap_or_default(),
            (None, Some(data)) if options.input == LayoutInput::Direct => pack
                .manifest
                .language
                .as_deref()
                .and_then(|l| data.native_digits(l))
                .map(<[String]>::to_vec)
                .unwrap_or_default(),
            _ => vec![],
        };
        if layout.digits.iter().map(String::as_str).eq(["0", "1", "2", "3", "4", "5", "6", "7", "8", "9"]) {
            layout.digits.clear();
        }
        Some(layout)
    }

    /// The layout for a role (`symbols`, `numeric`, `email`…): an imported one if any, else the
    /// bundled `in.unsigned.*` one; ties by id.
    pub fn layout_for_role(&self, role: LayoutRole) -> Option<&str> {
        let mut ids: Vec<&str> = self
            .packs
            .values()
            .filter(|p| matches!(&p.payload, Payload::KeyboardLayout(l) if l.role == role))
            .map(|p| p.id())
            .collect();
        ids.sort_by_key(|id| (id.starts_with("in.unsigned."), *id));
        ids.first().copied()
    }

    /// A pack in use as JSON for apps: its [`manifest_facts`] (`"active": true`) plus the kind's
    /// runtime projection.
    pub fn pack_json(&self, id: &str) -> Option<String> {
        let pack = self.packs.get(id)?;
        let mut value = manifest_facts(&pack.manifest, true);
        let body = match &pack.payload {
            Payload::KeyboardLayout(_) => json!({ "layout": self.layout(id)? }),
            Payload::InputMethod(method) => json!({ "input_method": method }),
            Payload::Transliteration(schema) => json!({ "schema": schema }),
            Payload::Theme(theme) => json!({ "theme": { "appearance": pack.manifest.theme.as_ref().map(|t| t.appearance), "colors": theme.colors, "dimensions": theme.dimensions, "background": theme.background } }),
            Payload::Kaomoji(list) => json!({ "kaomoji": list }),
            Payload::Dictionary(_) => {
                let own = self.words.get(id).map(WordListSlot::own).or_else(|| self.supplements.get(id).map(|s| &s.list));
                let mut dictionary = json!({ "words": own?.lookup.len() });
                if let Some(base) = pack.manifest.dictionary.as_ref().and_then(|d| d.extends.as_ref()) {
                    dictionary["extends"] = json!(base);
                }
                json!({ "dictionary": dictionary })
            }
            _ => json!({}),
        };
        if let Some(obj) = body.as_object() {
            for (k, v) in obj {
                value[k] = v.clone();
            }
        }
        Some(value.to_string())
    }

    /// Theme tokens: the active theme pack for an appearance (imported first, then bundled).
    pub fn theme(&self, appearance: unsigned_resource_format::Appearance) -> Option<&Theme> {
        let mut themes: Vec<&Pack> = self
            .packs
            .values()
            .filter(|p| p.manifest.theme.as_ref().is_some_and(|t| t.appearance == appearance))
            .collect();
        themes.sort_by(|a, b| {
            a.id().starts_with("in.unsigned.")
                .cmp(&b.id().starts_with("in.unsigned."))
                .then_with(|| a.id().cmp(b.id()))
        });
        themes.first().and_then(|p| match &p.payload {
            Payload::Theme(theme) => Some(theme),
            _ => None,
        })
    }

    /// Kaomoji categories from every kaomoji pack, in id order.
    pub fn kaomoji(&self) -> Vec<&KaomojiCategory> {
        let mut packs: Vec<&Pack> = self.packs.values().filter(|p| p.kind() == ResourceKind::Kaomoji).collect();
        packs.sort_by(|a, b| a.id().cmp(b.id()));
        packs
            .into_iter()
            .flat_map(|p| match &p.payload {
                Payload::Kaomoji(list) => list.categories.iter().collect::<Vec<_>>(),
                _ => vec![],
            })
            .collect()
    }

    /// Emoji search and suggestions over the emoji pack and the annotation packs in use.
    pub fn emoji(&self) -> Option<&EmojiIndex> {
        self.emoji
            .get_or_init(|| {
                let catalog = self.packs.values().find_map(|p| match &p.payload {
                    Payload::Emoji(c) => Some(c),
                    _ => None,
                })?;
                let mut annotations: Vec<(&str, &unsigned_resource_format::EmojiAnnotations)> = self
                    .packs
                    .values()
                    .filter_map(|p| match &p.payload {
                        Payload::EmojiAnnotations(a) => Some((p.manifest.language.as_deref().unwrap_or_default(), a)),
                        _ => None,
                    })
                    .collect();
                annotations.sort_by_key(|(tag, _)| *tag);
                Some(EmojiIndex::from_packs(catalog, &annotations))
            })
            .as_ref()
    }

    /// Ids an input method needs (not optional ones) that aren't loaded.
    pub fn missing_dependencies(&self, input_method_id: &str) -> Vec<String> {
        match self.packs.get(input_method_id) {
            Some(pack) => pack
                .manifest
                .requires
                .iter()
                .filter(|r| !r.optional && !self.packs.contains_key(&r.id))
                .map(|r| r.id.clone())
                .collect(),
            None => vec![input_method_id.to_string()],
        }
    }

    /// Every character used in the inputs of a transliteration pack. Apps send these keys to the
    /// transliterator and type anything else directly.
    pub fn input_alphabet(&self, transliteration_id: &str) -> String {
        match self.packs.get(transliteration_id).map(|p| &p.payload) {
            Some(Payload::Transliteration(schema)) => schema.input_alphabet().into_iter().collect(),
            _ => String::new(),
        }
    }

    /// Transliterate with a loaded transliteration pack. Unknown ids return the input unchanged.
    pub fn transliterate(&self, transliteration_id: &str, input: &str) -> String {
        match self.transliterators.get(transliteration_id) {
            Some((t, _)) => t.transliterate(input),
            None => input.to_string(),
        }
    }

    /// Converts a whole text typed with an input method, word by word, taking each word's best
    /// candidate. Punctuation the scheme doesn't use is kept around a word (`kotha,` → `কথা,`, and a
    /// final full stop stays a full stop); a word with such characters inside it, like `mo.i` or a
    /// backtick escape, goes through the plain transliterator so its controls still work.
    pub fn convert(&self, input_method_id: &str, text: &str) -> String {
        let Some((_, im)) = self.input_method(input_method_id) else {
            return text.to_string();
        };
        let Some(transliteration) = im.transliteration.as_deref() else {
            return text.to_string();
        };
        if text.contains('`') {
            // Text between backticks stays as typed; the rest is converted.
            return text
                .split('`')
                .enumerate()
                .map(|(i, part)| if i % 2 == 1 { part.to_string() } else { self.convert(input_method_id, part) })
                .collect();
        }
        let alphabet = self.input_alphabet(transliteration);
        let in_alphabet = |c: char| alphabet.contains(c);

        let mut out = String::with_capacity(text.len() * 3);
        let mut rest = text;
        while !rest.is_empty() {
            let space_len = rest.len() - rest.trim_start().len();
            out.push_str(&rest[..space_len]);
            rest = &rest[space_len..];
            let word_len = rest.find(char::is_whitespace).unwrap_or(rest.len());
            let word = &rest[..word_len];
            rest = &rest[word_len..];
            if word.is_empty() {
                continue;
            }
            let core_start = word.find(in_alphabet).unwrap_or(word.len());
            let core_end = word
                .rfind(in_alphabet)
                .map_or(core_start, |i| i + word[i..].chars().next().map_or(0, char::len_utf8));
            let (lead, core, trail) = (&word[..core_start], &word[core_start..core_end], &word[core_end..]);
            if core.is_empty() {
                out.push_str(word);
            } else if core.chars().all(in_alphabet) {
                out.push_str(lead);
                match self.candidates(input_method_id, core, 2).first() {
                    Some(best) => out.push_str(&best.text),
                    None => out.push_str(&self.transliterate(transliteration, core)),
                }
                out.push_str(trail);
            } else {
                out.push_str(&self.transliterate(transliteration, word));
            }
        }
        out
    }

    /// A Latin-script input method without a scheme, and its word list.
    fn latin_words(&self, method: &str) -> Option<&WordList> {
        let (pack, im) = self.input_method(method)?;
        if im.transliteration.is_some() || !pack.manifest.script.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("Latn")) {
            return None;
        }
        self.word_list(im)
    }

    /// A word list with its spelling groups, plus the secondary lists the method accepts.
    fn lexicon<'a>(&'a self, im: &'a InputMethod, list: &'a WordList) -> crate::spelling::Lexicon<'a> {
        crate::spelling::Lexicon {
            words: &list.lookup,
            spellings: list.spellings.as_ref(),
            secondary: im.secondary_dictionaries.iter().filter_map(|id| self.words.get(id)).map(|l| &l.active().lookup).collect(),
        }
    }

    /// The word lists of a Latin-script input method without a scheme.
    pub(crate) fn latin_lexicon(&self, method: &str) -> Option<crate::spelling::Lexicon<'_>> {
        let (_, im) = self.input_method(method)?;
        Some(self.lexicon(im, self.latin_words(method)?))
    }

    /// The Latin-script word list in use for a language (primary subtag), for spell checking.
    /// Romanized lists (with a spelling key) are left out: most valid spellings of a romanized
    /// language are not in any list, so marking unlisted ones as typos would mark valid words.
    pub(crate) fn latin_dictionary_for_language(&self, language: &str) -> Option<&Dictionary> {
        let mut ids: Vec<&str> = self
            .words
            .keys()
            .map(String::as_str)
            .filter(|id| self.words[*id].active().spellings.is_none())
            .filter(|id| {
                self.packs.get(*id).is_some_and(|p| {
                    p.manifest.script.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("Latn"))
                        && p.manifest.language.as_deref().is_some_and(|l| {
                            l.split('-').next().is_some_and(|primary| primary.eq_ignore_ascii_case(language))
                        })
                })
            })
            .collect();
        // An imported list before the bundled one, then by id.
        ids.sort_by_key(|id| (id.starts_with("in.unsigned."), *id));
        ids.first().map(|id| &self.words[*id].active().lookup)
    }

    /// Prefix predictions for a Latin dictionary, without correcting or switching styles.
    pub fn latin_predictions(&self, method: &str, typed: &str, limit: usize) -> Vec<String> {
        if !(2..=40).contains(&typed.len()) || !typed.bytes().all(|c| c.is_ascii_alphabetic() || c == 39) {
            return vec![];
        }
        let Some(list) = self.latin_words(method) else {
            return vec![];
        };
        let dict = &list.lookup;
        let key = typed.to_ascii_lowercase();
        let mut words: Vec<_> = dict.count(&key).map(|_| key.clone()).into_iter().collect();
        words.extend(dict.completions(&key, limit.saturating_sub(words.len())).into_iter().map(|(word, _)| word.to_string()));
        words.truncate(limit);
        words
    }

    pub fn prefer_adjacent_letter(&self, method: &str, prefix: &str, primary: char, alternate: char) -> bool {
        self.latin_words(method)
            .is_some_and(|list| crate::correction::prefer_adjacent(&list.lookup, prefix, primary, alternate))
    }

    /// A high-confidence correction for a Latin input method, not a completion: never for a
    /// word in its list or a secondary list; with a spelling key, to the usual spelling.
    pub fn latin_correction(&self, method: &str, typed: &str) -> Option<String> {
        let (_, im) = self.input_method(method)?;
        if im.transliteration.is_some() {
            return None;
        }
        crate::correction::latin_lexicon(&self.lexicon(im, self.word_list(im)?), typed)
    }

    /// Correct a probable repeated key or adjacent transposition without changing known readings.
    pub fn phonetic_correction(&self, method: &str, typed: &str) -> Option<String> {
        if !(4..=24).contains(&typed.len()) || !typed.bytes().all(|c| c.is_ascii_alphabetic()) {
            return None;
        }
        let (_, im) = self.input_method(method)?;
        let (transliterator, model) = self.transliterators.get(im.transliteration.as_deref()?)?;
        let dict = &self.word_list(im)?.lookup;
        let baseline = self.candidates(method, typed, 1).into_iter().next()?;
        if dict.count(&baseline.text).is_some() {
            return None;
        }
        let mut scores = HashMap::new();
        for (i, pair) in typed.as_bytes().windows(2).enumerate() {
            let mut changed = typed.as_bytes().to_vec();
            let cost = if pair[0] == pair[1] {
                changed.remove(i);
                0.5
            } else {
                changed.swap(i, i + 1);
                2.0
            };
            let edited = std::str::from_utf8(&changed).ok()?;
            let exact = transliterator.transliterate(edited);
            for (output, reading_cost) in model.word_readings(edited, &exact, dict) {
                if output == baseline.text {
                    continue;
                }
                if let Some(count) = dict.count(&output) {
                    let score = (count as f64).ln() - cost - reading_cost;
                    let old = scores.entry(output).or_insert(score);
                    *old = f64::max(*old, score);
                }
            }
        }
        crate::correction::confident(scores, 5.0)
    }

    /// Whether suggestions must leave a word out: `not_a_word` always, `possibly_offensive` when
    /// the user blocks offensive words. Typing and conversion are never affected.
    pub fn blocked_word(&self, method: &str, word: &str, block_offensive: bool) -> bool {
        let Some((_, im)) = self.input_method(method) else {
            return false;
        };
        let Some(list) = self.word_list(im) else {
            return false;
        };
        let key = word_lookup_key(list.canonical_apostrophe, &word.trim_matches(['\'', '’']).to_lowercase());
        list.flags.get(&key).is_some_and(|&(never, offensive)| never || (block_offensive && offensive))
    }

    /// Rank pack and local pair counts without modifying either source.
    pub fn next_words(&self, method: &str, previous: &str, learned: &[(String, u32)], limit: usize) -> Vec<String> {
        let mut scores: HashMap<String, u64> = HashMap::new();
        if let Some(list) = self.input_method(method).and_then(|(_, im)| self.word_list(im)) {
            let key = word_lookup_key(list.canonical_apostrophe, &previous.to_lowercase());
            // Another spelling of a word with listed pairs shares them (`kemun` -> `kemon`'s).
            let other_spelling = || {
                let (group, _) = list.spellings.as_ref()?.group(&key)?;
                group.iter().find_map(|(word, _)| list.bigrams.get(word))
            };
            if let Some(pairs) = list.bigrams.get(previous).or_else(|| list.bigrams.get(&key)).or_else(other_spelling) {
                scores.extend(pairs.iter().map(|(word, count)| (word.clone(), *count)));
            }
        }
        for (word, count) in learned.iter().filter(|(_, count)| *count > 0) {
            let score = scores.entry(word.clone()).or_default();
            *score = score.saturating_add(u64::from(*count) * 3);
        }
        let mut ranked: Vec<_> = scores.into_iter().collect();
        ranked.sort_unstable_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        ranked.into_iter().take(limit).map(|(word, _)| word).collect()
    }

    /// Ranked candidates for what was typed with an input method: dictionary words, the exact
    /// transliteration, completions and the input itself. See [`CandidateModel::candidates`].
    /// A style with its own letters on the keys gets [`Self::letter_candidates`].
    pub fn candidates(&self, input_method_id: &str, input: &str, limit: usize) -> Vec<Candidate> {
        let Some((pack, im)) = self.input_method(input_method_id) else {
            return vec![];
        };
        let Some(scheme) = im.transliteration.as_deref() else {
            let latin = pack.manifest.script.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("Latn"));
            return if latin { vec![] } else { self.letter_candidates(im, input, limit) };
        };
        let Some((transliterator, model)) = self.transliterators.get(scheme) else {
            return vec![];
        };
        let dictionary = self.word_list(im).map(|list| &list.lookup);
        // A scheme may use the ASCII apostrophe as a vowel mark inside a word. At the edges
        // it is punctuation: rank the enclosed word and put the quotes back unchanged.
        let marks_apostrophe = transliterator
            .get_schema()
            .vowel_marks
            .get("'")
            .is_some_and(|inputs| inputs.iter().any(|s| s == "'"));
        let (unquoted, core) = if marks_apostrophe {
            let unquoted = input.trim_start_matches('\'');
            (unquoted, unquoted.trim_end_matches('\''))
        } else {
            (input, input)
        };
        if core.is_empty() || core == input {
            let exact = transliterator.transliterate(input);
            return model.candidates(input, &exact, dictionary, limit);
        }
        let lead = &input[..input.len() - unquoted.len()];
        let trail = &unquoted[core.len()..];
        let exact = transliterator.transliterate(core);
        let mut candidates = model.candidates(core, &exact, dictionary, limit);
        for candidate in &mut candidates {
            candidate.text = format!("{lead}{}{trail}", candidate.text);
        }
        candidates
    }

    /// Candidates for letters typed straight from the keys: the word as typed first (Space keeps
    /// it), then completions and one-edit corrections from the style's word list.
    fn letter_candidates(&self, im: &InputMethod, input: &str, limit: usize) -> Vec<Candidate> {
        use unicode_normalization::UnicodeNormalization;
        let typed: String = input.nfc().collect();
        let list = self.word_list(im);
        let lexicon = list.map(|list| self.lexicon(im, list));
        let known = |word: &str| list.is_some_and(|list| list.lookup.count(word).is_some());
        crate::latin::compose_lexicon(lexicon.as_ref(), &typed, limit)
            .into_iter()
            .map(|text| {
                let kind = if text != typed {
                    if text.starts_with(&typed) { CandidateKind::Completion } else { CandidateKind::Word }
                } else if known(&text) {
                    CandidateKind::Word
                } else {
                    CandidateKind::Typed
                };
                Candidate { text, kind }
            })
            .collect()
    }

    /// A short JSON description of an input method for apps (the manifest section plus language).
    pub fn input_method_json(&self, id: &str) -> Option<Value> {
        let (pack, im) = self.input_method(id)?;
        Some(json!({"id": id, "language": pack.manifest.language, "script": pack.manifest.script, "input_method": im}))
    }
}

#[cfg(test)]
#[path = "store_tests.rs"]
mod tests;
