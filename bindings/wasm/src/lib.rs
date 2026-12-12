//! The core engine for the web app and the browser extension. The page fetches pack ZIPs listed in
//! the packtool `index.json` and hands their bytes over; all checks and decisions are in the core.

use transliterator::authoring::{build_draft, build_themes, open_draft, Draft, ThemeDraft};
use transliterator::format::catalog::{Catalog, LanguageSetup, PackRef};
use transliterator::format::container::write_zip;
use transliterator::format::registry_sig::{verify_catalog_signature, UNSIGNED_REGISTRY_PUBKEY};
use transliterator::{TransliterationSchema, Transliterator as RustTransliterator};
use wasm_bindgen::prelude::*;

fn error(message: impl ToString) -> JsValue {
    JsValue::from_str(&message.to_string())
}

#[wasm_bindgen]
pub struct Transliterator {
    inner: RustTransliterator,
}

#[wasm_bindgen]
impl Transliterator {
    #[wasm_bindgen(constructor)]
    pub fn new(schema: JsValue) -> Result<Transliterator, JsValue> {
        let schema: TransliterationSchema = serde_wasm_bindgen::from_value(schema)?;
        Ok(Transliterator { inner: RustTransliterator::new(schema) })
    }

    pub fn transliterate(&self, input: &str) -> String {
        self.inner.transliterate(input)
    }
}

/// Packs from an editor draft (JSON, see core/src/authoring.rs) as a ZIP of pack ZIPs.
#[wasm_bindgen(js_name = buildDraft)]
pub fn build_draft_packs(draft_json: &str) -> Result<Vec<u8>, JsValue> {
    let draft: Draft = serde_json::from_str(draft_json).map_err(error)?;
    build_draft(&draft).map_err(error)
}

/// Standalone DTCG theme packs from a JSON array of ThemeDraft as a ZIP of pack ZIPs.
#[wasm_bindgen(js_name = buildThemes)]
pub fn build_theme_packs(themes_json: &str) -> Result<Vec<u8>, JsValue> {
    let themes: Vec<ThemeDraft> = serde_json::from_str(themes_json).map_err(error)?;
    build_themes(&themes).map_err(error)
}

/// The draft JSON of a file holding one input method and its parts.
#[wasm_bindgen(js_name = openDraft)]
pub fn open_draft_packs(bytes: &[u8]) -> Result<String, JsValue> {
    let draft = open_draft(bytes).map_err(error)?;
    serde_json::to_string(&draft).map_err(error)
}

/// The pack manager and the packs in use, shared by every input method on the page.
fn parse<T: serde::de::DeserializeOwned>(json: &str) -> Result<T, JsValue> {
    serde_json::from_str(json).map_err(error)
}

fn json(value: &impl serde::Serialize) -> String {
    serde_json::to_string(value).unwrap_or_default()
}

/// The registry catalog: which packs to offer for a language, what to download and what to
/// update. Downloads are imported only after their size and SHA-256 match the catalog.
#[wasm_bindgen]
pub struct Registry {
    catalog: Catalog,
    created_at: f64,
    accepted: Vec<(String, Vec<u8>)>,
}

#[wasm_bindgen]
impl Registry {
    /// A catalog signed with the pinned registry key, no older than `min_created_at`.
    #[wasm_bindgen(js_name = openSigned)]
    pub fn open_signed(catalog: &[u8], signature: &str, min_created_at: f64) -> Result<Registry, JsValue> {
        let verified = verify_catalog_signature(catalog, signature, UNSIGNED_REGISTRY_PUBKEY, min_created_at as u64).map_err(error)?;
        let catalog = Catalog::parse(catalog).map_err(error)?;
        Ok(Registry { catalog, created_at: verified.created_at as f64, accepted: Vec::new() })
    }

    /// A catalog from a local test registry, which has no signature.
    #[wasm_bindgen(js_name = openUnverified)]
    pub fn open_unverified(catalog: &[u8]) -> Result<Registry, JsValue> {
        Ok(Registry { catalog: Catalog::parse(catalog).map_err(error)?, created_at: 0.0, accepted: Vec::new() })
    }

    /// When the verified catalog was signed (0 when unverified), for the next `min_created_at`.
    #[wasm_bindgen(getter, js_name = createdAt)]
    pub fn created_at(&self) -> f64 {
        self.created_at
    }

    /// A language's ways to type, add-ons and extras for its codes, given the installed `{id, version}`s.
    #[wasm_bindgen(js_name = languageSetup)]
    pub fn language_setup(&self, codes_json: &str, installed_json: &str) -> Result<String, JsValue> {
        Ok(json(&self.setup(codes_json, installed_json)?))
    }

    /// The state of the language's "More word suggestions" switch for the chosen ways to type.
    #[wasm_bindgen(js_name = moreWords)]
    pub fn more_words(&self, codes_json: &str, installed_json: &str, chosen_json: &str) -> Result<String, JsValue> {
        let chosen: Vec<String> = parse(chosen_json)?;
        let chosen: Vec<&str> = chosen.iter().map(String::as_str).collect();
        Ok(json(&self.setup(codes_json, installed_json)?.more_words(&chosen)))
    }

    /// Pack ids to install for the chosen ways to type and extras, with the add-ons when `more_words`.
    #[wasm_bindgen(js_name = installIds)]
    pub fn install_ids(&self, codes_json: &str, installed_json: &str, chosen_json: &str, more_words: bool) -> Result<String, JsValue> {
        let chosen: Vec<String> = parse(chosen_json)?;
        let chosen: Vec<&str> = chosen.iter().map(String::as_str).collect();
        Ok(json(&self.setup(codes_json, installed_json)?.install_ids(&chosen, more_words)))
    }

    /// The catalog entries to download to install the newest versions of `ids`.
    #[wasm_bindgen(js_name = installPlan)]
    pub fn install_plan(&self, ids_json: &str, installed_json: &str) -> Result<String, JsValue> {
        let ids: Vec<String> = parse(ids_json)?;
        let ids: Vec<&str> = ids.iter().map(String::as_str).collect();
        let installed: Vec<PackRef> = parse(installed_json)?;
        Ok(json(&self.catalog.install_plan(&ids, &installed).map_err(error)?))
    }

    /// Installed `{id, version}`s with a newer version: `[{id, installed, latest}]`.
    pub fn updates(&self, installed_json: &str) -> Result<String, JsValue> {
        let installed: Vec<PackRef> = parse(installed_json)?;
        Ok(json(&self.catalog.updates(&installed)))
    }

    /// Keep a downloaded pack for [`Registry::import_into`] once its size and SHA-256 match the catalog.
    pub fn accept(&mut self, id: &str, version: &str, bytes: Vec<u8>) -> Result<(), JsValue> {
        self.catalog.check_download(id, version, &bytes).map_err(error)?;
        self.accepted.push((format!("{id}.zip"), bytes));
        Ok(())
    }

    /// Import every accepted download into `store` as one set; returns the imported ids.
    #[wasm_bindgen(js_name = importInto)]
    pub fn import_into(&mut self, store: &mut PackStore) -> Result<String, JsValue> {
        let files = std::mem::take(&mut self.accepted);
        let set = write_zip(&files).map_err(error)?;
        store.inner.import(&set, true).map_err(error)
    }
}

impl Registry {
    fn setup(&self, codes_json: &str, installed_json: &str) -> Result<LanguageSetup, JsValue> {
        let codes: Vec<String> = parse(codes_json)?;
        let codes: Vec<&str> = codes.iter().map(String::as_str).collect();
        let installed: Vec<PackRef> = parse(installed_json)?;
        Ok(self.catalog.language_setup(&codes, &installed))
    }
}

#[wasm_bindgen]
pub struct PackStore {
    inner: transliterator::Engine,
}

#[wasm_bindgen]
impl PackStore {
    #[wasm_bindgen(constructor)]
    pub fn new() -> PackStore {
        PackStore { inner: transliterator::Engine::new() }
    }

    /// Add a bundled pack ZIP with its `index.json` entry as JSON (call `rebuild` after adding).
    /// Returns its info as JSON; a pack file that can't be read is listed with its problem.
    #[wasm_bindgen(js_name = addBundled)]
    pub fn add_bundled(&mut self, entry: &str, bytes: Vec<u8>) -> Result<String, JsValue> {
        self.inner.add_bundled_entry(entry, bytes).map_err(error)
    }

    #[wasm_bindgen(js_name = addImported)]
    pub fn add_imported(&mut self, bytes: Vec<u8>) -> Result<String, JsValue> {
        self.inner.add_imported(bytes).map_err(error)
    }

    /// Saved `state.json` (removed and switched-off packs); "" for none.
    #[wasm_bindgen(js_name = setState)]
    pub fn set_state(&mut self, json: &str) -> Result<(), JsValue> {
        self.inner.set_state(json).map_err(error)
    }

    pub fn state(&self) -> String {
        self.inner.state()
    }

    pub fn rebuild(&mut self) {
        self.inner.rebuild()
    }

    /// Every pack as JSON: origin, removable, disabled, removed, active, problem.
    pub fn list(&self) -> String {
        self.inner.list()
    }

    pub fn dependents(&self, id: &str) -> String {
        self.inner.dependents(id)
    }

    /// What removing a JSON array of pack ids takes with it: `{order, blocked_by}`.
    #[wasm_bindgen(js_name = removalPlan)]
    pub fn removal_plan(&self, ids_json: &str) -> Result<String, JsValue> {
        self.inner.removal_plan(ids_json).map_err(error)
    }

    #[wasm_bindgen(js_name = setDisabled)]
    pub fn set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), JsValue> {
        self.inner.set_disabled(id, disabled).map_err(error)
    }

    pub fn remove(&mut self, id: &str) -> Result<String, JsValue> {
        self.inner.remove(id).map_err(error)
    }

    pub fn restore(&mut self, id: &str) -> Result<(), JsValue> {
        self.inner.restore(id).map_err(error)
    }

    #[wasm_bindgen(js_name = planImport)]
    pub fn plan_import(&self, bytes: &[u8]) -> Result<String, JsValue> {
        self.inner.plan_import(bytes).map_err(error)
    }

    pub fn import(&mut self, bytes: &[u8], confirmed: bool) -> Result<String, JsValue> {
        self.inner.import(bytes, confirmed).map_err(error)
    }

    #[wasm_bindgen(js_name = importedBytes)]
    pub fn imported_bytes(&self, id: &str) -> Option<Vec<u8>> {
        self.inner.imported_bytes(id)
    }

    #[wasm_bindgen(js_name = packJson)]
    pub fn pack_json(&self, id: &str) -> Option<String> {
        self.inner.pack_json(id)
    }

    pub fn layout(&self, id: &str) -> Option<String> {
        self.inner.layout(id)
    }

    #[wasm_bindgen(js_name = gesture)]
    pub fn gesture(&self, id: &str, request: &str) -> Result<String, JsValue> {
        self.inner.gesture(id, request).map_err(error)
    }

    #[wasm_bindgen(js_name = directEdit)]
    pub fn direct_edit(&self, id: &str, before: &str, context: &str, input: &str, backspace: bool) -> Result<String, JsValue> {
        self.inner.direct_edit(id, before, context, input, backspace).map_err(error)
    }

    #[wasm_bindgen(js_name = missingDependencies)]
    pub fn missing_dependencies(&self, input_method_id: &str) -> String {
        serde_json::to_string(&self.inner.store().missing_dependencies(input_method_id))
            .unwrap_or_else(|_| "[]".into())
    }

    pub fn transliterate(&self, transliteration_id: &str, input: &str) -> String {
        self.inner.store().transliterate(transliteration_id, input)
    }

    #[wasm_bindgen(js_name = inputAlphabet)]
    pub fn input_alphabet(&self, transliteration_id: &str) -> String {
        self.inner.store().input_alphabet(transliteration_id)
    }

    /// Converts a whole text word by word, taking each word's best candidate.
    pub fn convert(&self, input_method_id: &str, text: &str) -> String {
        self.inner.store().convert(input_method_id, text)
    }

    /// Ranked candidates as a JSON array of {text, kind}; the first is what space commits.
    pub fn candidates(&self, input_method_id: &str, input: &str, limit: usize) -> String {
        self.inner.candidates(input_method_id, input, limit)
    }

    /// Theme colours (token -> ARGB u32) and dimensions for "light" or "dark".
    pub fn theme(&self, appearance: &str) -> Option<String> {
        self.inner.theme(appearance)
    }

    /// Kaomoji categories from installed kaomoji packs.
    pub fn kaomoji(&self) -> String {
        self.inner.kaomoji()
    }

    /// Prefix predictions for a Latin-script input method (JSON array of strings).
    #[wasm_bindgen(js_name = latinPredictions)]
    pub fn latin_predictions(&self, input_method_id: &str, typed: &str, limit: usize) -> String {
        serde_json::to_string(&self.inner.store().latin_predictions(input_method_id, typed, limit))
            .unwrap_or_else(|_| "[]".into())
    }

    /// High-confidence autocorrect for a Latin-script input method.
    #[wasm_bindgen(js_name = latinCorrection)]
    pub fn latin_correction(&self, input_method_id: &str, typed: &str) -> Option<String> {
        self.inner.store().latin_correction(input_method_id, typed)
    }

    /// High-confidence autocorrect for a phonetic input method.
    #[wasm_bindgen(js_name = phoneticCorrection)]
    pub fn phonetic_correction(&self, input_method_id: &str, typed: &str) -> Option<String> {
        self.inner.store().phonetic_correction(input_method_id, typed)
    }

    /// Whether a word is suppressed from suggestions (not_a_word or offensive).
    #[wasm_bindgen(js_name = blockedWord)]
    pub fn blocked_word(&self, input_method_id: &str, word: &str, block_offensive: bool) -> bool {
        self.inner.store().blocked_word(input_method_id, word, block_offensive)
    }

    /// Next-word predictions combining pack bigrams and local learned `[word, count]` JSON pairs.
    #[wasm_bindgen(js_name = nextWords)]
    pub fn next_words(&self, input_method_id: &str, previous: &str, learned_json: &str, limit: usize) -> String {
        let learned: Vec<(String, u32)> = if learned_json.trim().is_empty() {
            Vec::new()
        } else {
            serde_json::from_str(learned_json).unwrap_or_default()
        };
        serde_json::to_string(&self.inner.store().next_words(input_method_id, previous, &learned, limit))
            .unwrap_or_else(|_| "[]".into())
    }

    /// Emoji groups from an installed emoji pack (JSON array).
    #[wasm_bindgen(js_name = emojiGroups)]
    pub fn emoji_groups(&self) -> String {
        match self.inner.store().emoji() {
            Some(index) => serialize_emoji_groups(index.groups()),
            None => "[]".into(),
        }
    }

    /// Search installed emoji across all annotation languages (JSON array of emoji strings).
    #[wasm_bindgen(js_name = emojiSearch)]
    pub fn emoji_search(&self, query: &str, limit: usize) -> String {
        match self.inner.store().emoji() {
            Some(index) => serde_json::to_string(&index.search(query, limit))
                .unwrap_or_else(|_| "[]".into()),
            None => "[]".into(),
        }
    }

    /// Whole-word emoji suggestions in one language (JSON array of emoji strings).
    #[wasm_bindgen(js_name = emojiSuggestions)]
    pub fn emoji_suggestions(&self, language: &str, word: &str, limit: usize) -> String {
        match self.inner.store().emoji() {
            Some(index) => serde_json::to_string(&index.suggestions(language, word, limit))
                .unwrap_or_else(|_| "[]".into()),
            None => "[]".into(),
        }
    }
}

impl Default for PackStore {
    fn default() -> Self {
        Self::new()
    }
}

fn push_json_str(out: &mut String, s: &str) {
    out.push('\"');
    for ch in s.chars() {
        match ch {
            '\"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\x08' => out.push_str("\\b"),
            '\x0c' => out.push_str("\\f"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write;
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('\"');
}

fn serialize_emoji_groups(groups: &[transliterator::emoji::EmojiGroup]) -> String {
    let entry_count: usize = groups.iter().map(|g| g.entries.len()).sum();
    let mut out = String::with_capacity(groups.len() * 32 + entry_count * 40 + 2);
    out.push('[');
    for (gi, group) in groups.iter().enumerate() {
        if gi > 0 {
            out.push(',');
        }
        out.push_str("{\"id\":");
        push_json_str(&mut out, &group.id);
        out.push_str(",\"entries\":[");
        for (ei, entry) in group.entries.iter().enumerate() {
            if ei > 0 {
                out.push(',');
            }
            out.push_str("{\"emoji\":");
            push_json_str(&mut out, &entry.emoji);
            out.push_str(",\"tones\":[");
            for (ti, tone) in entry.tones.iter().enumerate() {
                if ti > 0 {
                    out.push(',');
                }
                push_json_str(&mut out, tone);
            }
            out.push_str("]}");
        }
        out.push_str("]}");
    }
    out.push(']');
    out
}

#[cfg(test)]
mod tests {
    use super::{serialize_emoji_groups, PackStore};
    use serde_json::{json, Value};
    use transliterator::emoji::{EmojiEntry, EmojiGroup};

    #[test]
    fn empty_pack_store_returns_empty_collections() {
        let store = PackStore::new();
        assert_eq!(store.list(), "[]");
        assert_eq!(store.emoji_groups(), "[]");
        assert_eq!(store.emoji_search("smile", 5), "[]");
        assert_eq!(store.emoji_suggestions("en", "smile", 5), "[]");
        assert_eq!(store.missing_dependencies("none"), "[\"none\"]");
        assert_eq!(store.latin_predictions("none", "ab", 5), "[]");
        assert_eq!(store.next_words("none", "hi", "", 5), "[]");
    }

    #[test]
    fn serialize_emoji_groups_matches_expected_json() {
        let groups = vec![EmojiGroup {
            id: "smileys".into(),
            entries: vec![EmojiEntry {
                emoji: "👍".into(),
                tones: vec!["👍🏻".into()],
            }],
        }];
        let parsed: Value = serde_json::from_str(&serialize_emoji_groups(&groups)).expect("valid json");
        assert_eq!(
            parsed,
            json!([{"id": "smileys", "entries": [{"emoji": "👍", "tones": ["👍🏻"]}]}])
        );
    }
}
