//! The core engine for the web app and the browser extension. The page fetches pack ZIPs listed in
//! the packtool `index.json` and hands their bytes over; all checks and decisions are in the core.

use transliterator::authoring::{build_draft, build_themes, open_draft, Draft, ThemeDraft};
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
    open_draft(bytes).map(|d| serde_json::to_string(&d).unwrap()).map_err(error)
}

/// The pack manager and the packs in use, shared by every input method on the page.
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

    /// Add a bundled pack ZIP (call `rebuild` after adding). Returns its info as JSON.
    #[wasm_bindgen(js_name = addBundled)]
    pub fn add_bundled(&mut self, bytes: Vec<u8>, removable: bool) -> Result<String, JsValue> {
        self.inner.add_bundled(bytes, removable).map_err(error)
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
        serde_json::to_string(&self.inner.store().missing_dependencies(input_method_id)).unwrap()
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
        serde_json::to_string(&self.inner.store().latin_predictions(input_method_id, typed, limit)).unwrap()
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
        serde_json::to_string(&self.inner.store().next_words(input_method_id, previous, &learned, limit)).unwrap()
    }

    /// Emoji groups from an installed emoji pack (JSON array).
    #[wasm_bindgen(js_name = emojiGroups)]
    pub fn emoji_groups(&self) -> String {
        match self.inner.store().emoji() {
            Some(index) => {
                let groups: Vec<_> = index
                    .groups()
                    .iter()
                    .map(|g| {
                        serde_json::json!({
                            "id": g.id,
                            "entries": g.entries.iter().map(|e| serde_json::json!({
                                "emoji": e.emoji,
                                "tones": e.tones,
                            })).collect::<Vec<_>>(),
                        })
                    })
                    .collect();
                serde_json::to_string(&groups).unwrap()
            }
            None => "[]".into(),
        }
    }

    /// Search installed emoji across all annotation languages (JSON array of emoji strings).
    #[wasm_bindgen(js_name = emojiSearch)]
    pub fn emoji_search(&self, query: &str, limit: usize) -> String {
        match self.inner.store().emoji() {
            Some(index) => serde_json::to_string(&index.search(query, limit)).unwrap(),
            None => "[]".into(),
        }
    }

    /// Whole-word emoji suggestions in one language (JSON array of emoji strings).
    #[wasm_bindgen(js_name = emojiSuggestions)]
    pub fn emoji_suggestions(&self, language: &str, word: &str, limit: usize) -> String {
        match self.inner.store().emoji() {
            Some(index) => serde_json::to_string(&index.suggestions(language, word, limit)).unwrap(),
            None => "[]".into(),
        }
    }
}

impl Default for PackStore {
    fn default() -> Self {
        Self::new()
    }
}
