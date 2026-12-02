//! Loading language packs into the engine.

use std::collections::HashMap;
use unsigned_resource_format::ValidationError;

use crate::dictionary::word_lookup_key;
use crate::{Candidate, CandidateModel, Dictionary, Transliterator};

pub use unsigned_resource_format::{
    bundle, compare_versions, EngineCompatibility, InputMethodModule, KeyboardLayoutModule,
    LanguageIdentity, Pack, PackInfo, ResourceError, ResourceKind, ResourceMetadata,
    TransliterationModule, RESOURCE_FORMAT_VERSION, TRANSLITERATION_ENGINE_ABI,
};

/// Load one transliteration pack into a ready-to-use transliterator.
pub fn load_transliteration_module(bytes: &[u8]) -> Result<Transliterator, ResourceError> {
    let module = TransliterationModule::from_json_slice(bytes)?;
    Ok(Transliterator::new(module.schema))
}

/// The packs an app has loaded, by resource id. Loading a pack whose id is already present replaces
/// it only if the new version is the same or newer, so an older imported copy can't shadow a newer
/// bundled one by accident.
#[derive(Default)]
pub struct PackStore {
    packs: HashMap<String, Pack>,
    transliterators: HashMap<String, (Transliterator, CandidateModel)>,
    dictionaries: HashMap<String, Dictionary>,
    flagged: HashMap<String, HashMap<String, (bool, bool)>>,
}

impl PackStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Validate and add a pack. Returns its info, or why it was rejected.
    pub fn load(&mut self, bytes: &[u8]) -> Result<PackInfo, ResourceError> {
        let pack = Pack::from_json_slice(bytes)?;
        let info = pack.info();
        if let Some(existing) = self.packs.get(&info.id) {
            if existing.resource().kind != info.kind {
                return Err(ResourceError::Validation(ValidationError {
                    path: "resource.id".into(),
                    message: format!(
                        "{} is already used by a different kind of resource",
                        info.id
                    ),
                }));
            }
            if compare_versions(&existing.resource().version, &info.version).is_gt() {
                return Ok(existing.info());
            }
        }
        let pack = match pack {
            Pack::Transliteration(module) => {
                let model = CandidateModel::new(&module.schema);
                let transliterator = Transliterator::new(module.schema.clone());
                self.transliterators
                    .insert(info.id.clone(), (transliterator, model));
                Pack::Transliteration(module)
            }
            // The words live in the sorted lookup table only; the kept pack is just its header.
            Pack::Dictionary(mut module) => {
                use unsigned_resource_format::DictionaryFlag::{NoSuggest, Offensive};
                let mut flags: HashMap<String, (bool, bool)> = HashMap::new();
                for (word, kinds) in &module.dictionary.flags {
                    let key = word_lookup_key(&module.language.tag, &word.to_lowercase());
                    let entry = flags.entry(key).or_default();
                    entry.0 |= kinds.contains(&NoSuggest);
                    entry.1 |= kinds.contains(&Offensive);
                }
                self.flagged.insert(info.id.clone(), flags);
                self.dictionaries
                    .insert(info.id.clone(), Dictionary::new(&module));
                module.dictionary.words = HashMap::new();
                Pack::Dictionary(module)
            }
            other => other,
        };
        self.packs.insert(info.id.clone(), pack);
        Ok(info)
    }

    pub fn remove(&mut self, id: &str) {
        self.packs.remove(id);
        self.transliterators.remove(id);
        self.dictionaries.remove(id);
        self.flagged.remove(id);
    }

    pub fn get(&self, id: &str) -> Option<&Pack> {
        self.packs.get(id)
    }

    /// Render a complete pack for clients, restoring dictionary words from the lookup index.
    /// Dictionaries containing canonicalized spellings export those indexed spellings and counts.
    /// This is a runtime projection; keep the original source for content-addressed reloading.
    pub fn pack_json(&self, id: &str) -> Option<String> {
        let pack = self.packs.get(id)?;
        match pack {
            Pack::Dictionary(header) => {
                let mut module = header.clone();
                module.dictionary.words = self.dictionaries.get(id)?.export_words();
                Some(Pack::Dictionary(module).to_json())
            }
            other => Some(other.to_json()),
        }
    }

    pub fn list(&self) -> Vec<PackInfo> {
        let mut all: Vec<PackInfo> = self.packs.values().map(Pack::info).collect();
        all.sort_by(|a, b| a.id.cmp(&b.id));
        all
    }

    /// Ids an input method needs that aren't loaded.
    pub fn missing_dependencies(&self, input_method_id: &str) -> Vec<String> {
        match self.packs.get(input_method_id) {
            Some(Pack::InputMethod(m)) => m
                .dependencies()
                .into_iter()
                .filter(|d| !self.packs.contains_key(*d))
                .map(String::from)
                .collect(),
            _ => vec![input_method_id.to_string()],
        }
    }

    /// Every character used in the inputs of a transliteration pack. Apps send these keys to the
    /// transliterator and type anything else directly.
    pub fn input_alphabet(&self, transliteration_id: &str) -> String {
        let Some(Pack::Transliteration(m)) = self.packs.get(transliteration_id) else {
            return String::new();
        };
        let s = &m.schema;
        let mut chars: Vec<char> = [
            &s.consonants,
            &s.vowels,
            &s.vowel_marks,
            &s.special_char,
            &s.digits,
        ]
        .into_iter()
        .flat_map(|map| map.values().flatten())
        .chain(s.exceptions.special_combinations.keys())
        .flat_map(|input| input.chars())
        .collect();
        chars.sort_unstable();
        chars.dedup();
        chars.into_iter().collect()
    }

    pub fn clear(&mut self) {
        self.packs.clear();
        self.transliterators.clear();
        self.dictionaries.clear();
        self.flagged.clear();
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
        let Some(Pack::InputMethod(im)) = self.packs.get(input_method_id) else {
            return text.to_string();
        };
        let Some(transliteration) = im.input_method.transliteration.as_deref() else {
            return text.to_string();
        };
        if text.contains('`') {
            // Text between backticks stays as typed; the rest is converted.
            return text
                .split('`')
                .enumerate()
                .map(|(i, part)| {
                    if i % 2 == 1 {
                        part.to_string()
                    } else {
                        self.convert(input_method_id, part)
                    }
                })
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
            let core_end = word.rfind(in_alphabet).map_or(core_start, |i| {
                i + word[i..].chars().next().map_or(0, char::len_utf8)
            });
            let (lead, core, trail) = (
                &word[..core_start],
                &word[core_start..core_end],
                &word[core_end..],
            );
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

    /// Prefix predictions for a Latin dictionary, without correcting or switching styles.
    pub fn latin_predictions(&self, method: &str, typed: &str, limit: usize) -> Vec<String> {
        if !(2..=40).contains(&typed.len())
            || !typed.bytes().all(|c| c.is_ascii_alphabetic() || c == 39)
        {
            return vec![];
        }
        let Some(Pack::InputMethod(im)) = self.packs.get(method) else {
            return vec![];
        };
        if im.input_method.transliteration.is_some()
            || !im.language.script.eq_ignore_ascii_case("Latn")
        {
            return vec![];
        }
        let Some(dict) = im
            .input_method
            .dictionary
            .as_deref()
            .and_then(|id| self.dictionaries.get(id))
        else {
            return vec![];
        };
        let key = typed.to_ascii_lowercase();
        let mut words: Vec<_> = dict.count(&key).map(|_| key.clone()).into_iter().collect();
        words.extend(
            dict.completions(&key, limit.saturating_sub(words.len()))
                .into_iter()
                .map(|(word, _)| word.to_string()),
        );
        words.truncate(limit);
        words
    }

    pub fn prefer_adjacent_letter(
        &self,
        method: &str,
        prefix: &str,
        primary: char,
        alternate: char,
    ) -> bool {
        let Some(Pack::InputMethod(im)) = self.packs.get(method) else {
            return false;
        };
        if im.input_method.transliteration.is_some()
            || !im.language.script.eq_ignore_ascii_case("Latn")
        {
            return false;
        }
        im.input_method
            .dictionary
            .as_deref()
            .and_then(|id| self.dictionaries.get(id))
            .is_some_and(|dict| {
                crate::correction::prefer_adjacent(dict, prefix, primary, alternate)
            })
    }

    /// A high-confidence correction for a Latin input method, not a completion.
    pub fn latin_correction(&self, method: &str, typed: &str) -> Option<String> {
        let Some(Pack::InputMethod(im)) = self.packs.get(method) else {
            return None;
        };
        if im.input_method.transliteration.is_some() {
            return None;
        }
        let dict = self
            .dictionaries
            .get(im.input_method.dictionary.as_deref()?)?;
        crate::correction::latin(dict, typed)
    }

    /// Correct a probable repeated key or adjacent transposition without changing known readings.
    pub fn phonetic_correction(&self, method: &str, typed: &str) -> Option<String> {
        if !(4..=24).contains(&typed.len()) || !typed.bytes().all(|c| c.is_ascii_alphabetic()) {
            return None;
        }
        let Some(Pack::InputMethod(im)) = self.packs.get(method) else {
            return None;
        };
        let (transliterator, model) = self
            .transliterators
            .get(im.input_method.transliteration.as_deref()?)?;
        let dict = self
            .dictionaries
            .get(im.input_method.dictionary.as_deref()?)?;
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

    /// Policy affects suggestions, not conversion or typing. Unflagged legacy packs still load.
    pub fn blocked_word(&self, method: &str, word: &str, block_offensive: bool) -> bool {
        let Some(Pack::InputMethod(im)) = self.packs.get(method) else {
            return false;
        };
        let key = word_lookup_key(
            &im.language.tag,
            &word.trim_matches(['\'', '’']).to_lowercase(),
        );
        // A small explicit baseline for unannotated English packs; other languages rely on pack flags.
        if block_offensive
            && im.language.tag.split('-').next() == Some("en")
            && matches!(
                key.as_str(),
                "fuck" | "fucking" | "fucker" | "shit" | "bullshit" | "motherfucker"
            )
        {
            return true;
        }
        im.input_method
            .dictionary
            .as_deref()
            .and_then(|id| self.flagged.get(id))
            .and_then(|flags| flags.get(&key))
            .is_some_and(|&(never, offensive)| never || (block_offensive && offensive))
    }

    /// Rank pack and local pair counts without modifying either source.
    pub fn next_words(
        &self,
        method: &str,
        previous: &str,
        learned: &[(String, u32)],
        limit: usize,
    ) -> Vec<String> {
        let mut scores: HashMap<String, u64> = HashMap::new();
        if let Some(Pack::InputMethod(im)) = self.packs.get(method) {
            if let Some(Pack::Dictionary(dict)) = im
                .input_method
                .dictionary
                .as_deref()
                .and_then(|id| self.packs.get(id))
            {
                let key = word_lookup_key(&dict.language.tag, &previous.to_lowercase());
                if let Some(pairs) = dict
                    .dictionary
                    .bigrams
                    .get(previous)
                    .or_else(|| dict.dictionary.bigrams.get(&key))
                {
                    scores.extend(pairs.iter().map(|(word, count)| (word.clone(), *count)));
                }
            }
        }
        for (word, count) in learned.iter().filter(|(_, count)| *count > 0) {
            let score = scores.entry(word.clone()).or_default();
            *score = score.saturating_add(u64::from(*count) * 3);
        }
        let mut ranked: Vec<_> = scores.into_iter().collect();
        ranked.sort_unstable_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        ranked
            .into_iter()
            .take(limit)
            .map(|(word, _)| word)
            .collect()
    }

    /// Ranked candidates for what was typed with an input method: dictionary words, the exact
    /// transliteration, completions and the input itself. See [`CandidateModel::candidates`].
    pub fn candidates(&self, input_method_id: &str, input: &str, limit: usize) -> Vec<Candidate> {
        let Some(Pack::InputMethod(im)) = self.packs.get(input_method_id) else {
            return vec![];
        };
        let Some((transliterator, model)) = im
            .input_method
            .transliteration
            .as_deref()
            .and_then(|id| self.transliterators.get(id))
        else {
            return vec![];
        };
        let dictionary = im
            .input_method
            .dictionary
            .as_deref()
            .and_then(|id| self.dictionaries.get(id));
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
}

#[cfg(test)]
mod tests {
    #[test]
    fn secondary_latin_completion_is_ranked_and_does_not_modify_primary_conversion() {
        let mut store = PackStore::new();
        store
            .load(include_bytes!("../../modules/languages/en/input-en.json"))
            .unwrap();
        store
            .load(include_bytes!("../../modules/languages/en/dictionary.json"))
            .unwrap();
        let method = "in.unsigned.input.en";
        assert!(store
            .latin_predictions(method, "heLL", 20)
            .iter()
            .any(|word| word == "hello"));
        assert!(store.latin_predictions(method, "h", 20).is_empty());
        assert_eq!(store.convert(method, "heLL"), "heLL");
    }

    #[test]
    fn dictionary_flags_default_to_safe_and_do_not_change_literal_output() {
        let mut store = PackStore::new();
        store
            .load(include_bytes!("../../modules/languages/en/input-en.json"))
            .unwrap();
        let mut pack: serde_json::Value =
            serde_json::from_slice(include_bytes!("../../modules/languages/en/dictionary.json"))
                .unwrap();
        pack["dictionary"] = serde_json::json!({"words":{"hello":50,"there":30,"world":20}, "flags":{"hello":["offensive"],"world":["no_suggest"]}});
        store.load(pack.to_string().as_bytes()).unwrap();
        let method = "in.unsigned.input.en";
        assert!(store.blocked_word(method, "Hello", true));
        assert!(!store.blocked_word(method, "Hello", false));
        assert!(store.blocked_word(method, "World", false));
        assert_eq!(store.convert(method, "Hello World"), "Hello World");
        pack["dictionary"]["flags"]["there"] = serde_json::json!(["unrecognized"]);
        assert!(store.load(pack.to_string().as_bytes()).is_err());
    }

    #[test]
    fn optional_bigrams_rank_with_local_counts_and_round_trip() {
        let mut store = PackStore::new();
        store
            .load(include_bytes!("../../modules/languages/en/input-en.json"))
            .unwrap();
        let mut pack: serde_json::Value =
            serde_json::from_slice(include_bytes!("../../modules/languages/en/dictionary.json"))
                .unwrap();
        let method = "in.unsigned.input.en";
        store.load(pack.to_string().as_bytes()).unwrap();
        assert!(store.next_words(method, "hello", &[], 3).is_empty());
        pack["dictionary"] = serde_json::json!({"words":{"hello":50,"there":30,"world":20}, "bigrams":{"hello":{"there":8,"world":3}}});
        store.load(pack.to_string().as_bytes()).unwrap();
        assert_eq!(
            store.next_words(method, "Hello", &[], 3),
            ["there", "world"]
        );
        assert_eq!(
            store.next_words(method, "hello", &[("world".into(), 3)], 3),
            ["world", "there"]
        );
        let id = pack["resource"]["id"].as_str().unwrap();
        let json: serde_json::Value = serde_json::from_str(&store.pack_json(id).unwrap()).unwrap();
        assert_eq!(json["dictionary"]["bigrams"], pack["dictionary"]["bigrams"]);
        pack["dictionary"]["bigrams"]["hello"]["missing"] = 1.into();
        assert!(store.load(pack.to_string().as_bytes()).is_err());
    }

    #[test]
    fn phonetic_typos_only_override_unknown_readings() {
        let mut store = PackStore::new();
        for bytes in [
            include_bytes!("../../modules/languages/as/dictionary.json").as_slice(),
            include_bytes!("../../modules/languages/as/input-phonetic.json").as_slice(),
            include_bytes!("../../modules/languages/as/transliteration.json").as_slice(),
        ] {
            store.load(bytes).unwrap();
        }
        let method = "in.unsigned.input.as.phonetic";
        assert_eq!(
            store.phonetic_correction(method, "bhaxaa").as_deref(),
            Some("ভাষা")
        );
        for raw in ["bhaxa", "mo.i", "qqqzz", "'bhaxa'"] {
            assert_eq!(store.phonetic_correction(method, raw), None, "{raw}");
        }
    }

    use super::*;

    const ASSAMESE: &[u8] = include_bytes!("../../modules/languages/as/transliteration.json");

    #[test]
    fn pack_json_includes_all_words_from_the_compact_english_dictionary() {
        let bytes = include_bytes!("../../modules/languages/en/dictionary.json");
        let expected: unsigned_resource_format::DictionaryModule =
            serde_json::from_slice(bytes).unwrap();
        let mut store = PackStore::new();
        let id = store.load(bytes).unwrap().id;
        let Some(Pack::Dictionary(compact)) = store.get(&id) else {
            panic!("expected a dictionary")
        };
        assert!(compact.dictionary.words.is_empty());
        let json = store.pack_json(&id).unwrap();
        let exported =
            unsigned_resource_format::DictionaryModule::from_json_slice(json.as_bytes()).unwrap();
        assert_eq!(exported.dictionary.words, expected.dictionary.words);
        assert_eq!(exported.resource.id, id);
        assert_eq!(exported.resource.version, expected.resource.version);
        store.remove(&id);
        assert!(store.pack_json(&id).is_none());
    }

    #[test]
    fn a_dictionary_id_cannot_be_replaced_by_a_different_resource_kind() {
        let mut store = PackStore::new();
        let mut dictionary: serde_json::Value =
            serde_json::from_slice(include_bytes!("../../modules/languages/as/dictionary.json"))
                .unwrap();
        dictionary["dictionary"]["words"] = serde_json::json!({"নদী": 500});
        let id = store
            .load(&serde_json::to_vec(&dictionary).unwrap())
            .unwrap()
            .id;
        store.load(ASSAMESE).unwrap();
        let method = store
            .load(include_bytes!(
                "../../modules/languages/as/input-phonetic.json"
            ))
            .unwrap()
            .id;
        assert_eq!(store.candidates(&method, "nodi", 8)[0].text, "নদী");

        let mut layout: serde_json::Value =
            serde_json::from_slice(include_bytes!("../../modules/layouts/qwerty/layout.json"))
                .unwrap();
        layout["resource"]["id"] = serde_json::json!(id);
        layout["resource"]["version"] = serde_json::json!("2.0.0");
        let error = store
            .load(&serde_json::to_vec(&layout).unwrap())
            .unwrap_err();
        assert!(error.to_string().contains("different kind of resource"));
        assert!(matches!(store.get(&id), Some(Pack::Dictionary(_))));
        assert_eq!(store.candidates(&method, "nodi", 8)[0].text, "নদী");
    }

    #[test]
    fn built_assamese_bundle_loads_as_single_packs_and_transliterates() {
        let packs: &[&[u8]] = &[
            include_bytes!("../../modules/layouts/qwerty/layout.json"),
            ASSAMESE,
            include_bytes!("../../modules/languages/as/dictionary.json"),
            include_bytes!("../../modules/languages/as/input-phonetic.json"),
        ];
        let resources: Vec<serde_json::Value> = packs
            .iter()
            .map(|bytes| serde_json::from_slice(bytes).unwrap())
            .collect();
        let draft = serde_json::json!({"bundle_version": 1, "resources": resources});
        let built = bundle::build_bundle(&serde_json::to_vec(&draft).unwrap()).unwrap();
        let mut store = PackStore::new();
        for pack in built["resources"].as_array().unwrap() {
            store.load(&serde_json::to_vec(pack).unwrap()).unwrap();
        }
        let id = "in.unsigned.input.as.phonetic";
        assert!(store.missing_dependencies(id).is_empty());
        assert_eq!(store.convert(id, "moi nodi"), "মই নদী");
    }

    #[test]
    fn loads_assamese_without_a_language_specific_core_api() {
        let transliterator = load_transliteration_module(ASSAMESE).unwrap();
        assert_eq!(transliterator.transliterate("nomoskar"), "নমস্কাৰ");
    }

    #[test]
    fn assamese_phonetic_apostrophe_marks_the_vowel() {
        let mut store = PackStore::new();
        let scheme = store.load(ASSAMESE).unwrap().id;
        assert_eq!(store.transliterate(&scheme, "noh'le h'y"), "নহ'লে হ'য়");
        assert_eq!(store.transliterate(&scheme, "s'k"), "চ'ক");
        assert!(store.input_alphabet(&scheme).contains('\''));
    }

    #[test]
    fn assamese_phonetic_quotes_keep_dictionary_ranking() {
        let mut store = PackStore::new();
        store.load(ASSAMESE).unwrap();
        store
            .load(include_bytes!(
                "../../modules/languages/as/input-phonetic.json"
            ))
            .unwrap();
        store
            .load(include_bytes!("../../modules/languages/as/dictionary.json"))
            .unwrap();
        let im = "in.unsigned.input.as.phonetic";
        assert_eq!(store.convert(im, "'nodi' ‘nodi’"), "'নদী' ‘নদী’");
        assert_eq!(store.candidates(im, "'nodi'", 2)[0].text, "'নদী'");
    }

    #[test]
    fn assamese_dictionary_completes_words_with_the_vowel_marker() {
        let mut store = PackStore::new();
        store.load(ASSAMESE).unwrap();
        store
            .load(include_bytes!(
                "../../modules/languages/as/input-phonetic.json"
            ))
            .unwrap();
        store
            .load(include_bytes!("../../modules/languages/as/dictionary.json"))
            .unwrap();
        let im = "in.unsigned.input.as.phonetic";
        assert!(store
            .candidates(im, "noh'l", 8)
            .iter()
            .any(|c| { c.kind == crate::CandidateKind::Completion && c.text == "নহ'লে" }));
        assert_eq!(store.convert(im, "noh'le h'y"), "নহ'লে হ'য়");
    }

    #[test]
    fn assamese_native_vowel_has_an_ascii_marker_long_press() {
        let mut store = PackStore::new();
        let id = store
            .load(include_bytes!(
                "../../modules/languages/as/layout-native.json"
            ))
            .unwrap()
            .id;
        let Some(Pack::KeyboardLayout(module)) = store.get(&id) else {
            panic!("expected a layout")
        };
        assert!(module.layout.pages[0].rows[0].keys.iter().any(|key| {
            key.output.as_deref() == Some("অ") && key.long_press.iter().any(|output| output == "'")
        }));
    }

    #[test]
    fn store_transliterates_by_pack_id_and_keeps_newest_version() {
        let mut store = PackStore::new();
        let info = store.load(ASSAMESE).unwrap();
        assert_eq!(info.id, "in.unsigned.transliteration.as");
        assert_eq!(store.transliterate(&info.id, "nomoskar"), "নমস্কাৰ");

        let older = String::from_utf8(ASSAMESE.to_vec()).unwrap().replacen(
            "\"version\": \"1.0.0\"",
            "\"version\": \"0.9.0\"",
            1,
        );
        assert_eq!(store.load(older.as_bytes()).unwrap().version, "1.0.0");

        assert_eq!(store.transliterate("missing", "abc"), "abc");
        let alphabet = store.input_alphabet(&info.id);
        assert!(alphabet.contains('k') && alphabet.contains('|') && !alphabet.contains(','));
    }

    fn json_files(dir: &std::path::Path, out: &mut Vec<std::path::PathBuf>) {
        for entry in std::fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            if path.is_dir() {
                json_files(&path, out);
            } else if path.extension().is_some_and(|e| e == "json") {
                out.push(path);
            }
        }
    }

    #[test]
    fn indic_languages_offer_distinct_latin_and_native_keyboards() {
        let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../modules");
        let mut files = Vec::new();
        json_files(&root, &mut files);
        let mut store = PackStore::new();
        for file in files {
            store.load(&std::fs::read(file).unwrap()).unwrap();
        }
        for (tag, text, base, vowel, sign, virama, digit) in [
            ("as", "ki kori asa tumi?", "ক", "ই", "ি", "্", None),
            ("bn", "tumi kemon acho?", "ক", "ই", "ি", "্", Some("১")),
            ("hi", "aap kaise hain?", "क", "इ", "ि", "्", Some("१")),
        ] {
            let id = format!("in.unsigned.input.{tag}.latin");
            let Some(Pack::InputMethod(latin)) = store.get(&id) else {
                panic!("missing Latin typing style for {tag}");
            };
            assert_eq!(latin.input_method.layout, "in.unsigned.layout.qwerty");
            assert!(latin.input_method.transliteration.is_none());
            assert!(latin.input_method.dictionary.is_none());
            assert_eq!(store.convert(&id, text), text);

            let id = format!("in.unsigned.input.{tag}.native");
            let Some(Pack::InputMethod(native)) = store.get(&id) else {
                panic!("missing native typing style for {tag}");
            };
            assert!(native.input_method.transliteration.is_none());
            let Some(Pack::KeyboardLayout(layout)) = store.get(&native.input_method.layout) else {
                panic!("missing direct layout for {tag}");
            };
            let keys: Vec<_> = layout
                .layout
                .pages
                .iter()
                .flat_map(|p| &p.rows)
                .flat_map(|r| &r.keys)
                .collect();
            assert!(keys.iter().any(|k| k.output.as_deref() == Some(base)));
            assert!(keys.iter().any(|k| k.output.as_deref() == Some(vowel)
                && k.after_consonant.as_deref() == Some(sign)));
            assert!(keys.iter().any(|k| k.output.as_deref() == Some(virama)));
            if let Some(digit) = digit {
                assert!(keys.iter().any(|k| k.output.as_deref() == Some(digit)));
            }
        }
    }

    #[test]
    fn every_bundled_pack_loads_and_every_input_method_is_complete() {
        let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../modules");
        let mut files = Vec::new();
        json_files(&root, &mut files);
        let mut store = PackStore::new();
        for file in &files {
            store
                .load(&std::fs::read(file).unwrap())
                .unwrap_or_else(|e| panic!("{}: {e}", file.display()));
        }
        let input_methods: Vec<_> = store
            .list()
            .into_iter()
            .filter(|p| p.kind == ResourceKind::InputMethod)
            .collect();
        assert!(input_methods.len() >= 5);
        for im in input_methods {
            assert!(store.missing_dependencies(&im.id).is_empty(), "{}", im.id);
            let Some(Pack::InputMethod(method)) = store.get(&im.id) else {
                panic!("expected input method {}", im.id);
            };
            bundle::validate_input_method_dependencies(method, |id| store.get(id))
                .unwrap_or_else(|e| panic!("{}: {e}", im.id));
        }
        assert_eq!(
            store.convert(
                "in.unsigned.input.as.phonetic",
                "moi nodi, korisil.  mo.i (kotha)"
            ),
            "মই নদী, কৰিছিল.  মই (কথা)"
        );
        assert_eq!(
            store.convert("in.unsigned.input.hi.phonetic", "aap kaise hain?"),
            "आप कैसे हैं?"
        );
        assert!(store
            .get("in.unsigned.layout.as.native")
            .unwrap()
            .to_json()
            .contains("after_consonant"));
    }
}
