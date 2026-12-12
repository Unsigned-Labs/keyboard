//! The core engine for Node (the CLI). Pack ZIP bytes in, JSON out; see core/src/engine.rs.

use napi::bindgen_prelude::Buffer;
use napi_derive::napi;
use transliterator::{TransliterationSchema, Transliterator as RustTransliterator};

fn error(message: impl ToString) -> napi::Error {
    napi::Error::from_reason(message.to_string())
}

/// A transliterator for a scheme given as JSON (a transliteration pack's `scheme.json`).
#[napi]
pub struct Transliterator {
    inner: RustTransliterator,
}

#[napi]
impl Transliterator {
    #[napi(constructor)]
    pub fn new(scheme_json: String) -> napi::Result<Self> {
        let schema: TransliterationSchema = serde_json::from_str(&scheme_json).map_err(error)?;
        Ok(Self { inner: RustTransliterator::new(schema) })
    }

    #[napi]
    pub fn transliterate(&self, input: String) -> String {
        self.inner.transliterate(&input)
    }
}

/// The pack manager and the packs in use.
#[napi]
pub struct PackStore {
    inner: transliterator::Engine,
}

#[napi]
impl PackStore {
    #[napi(constructor)]
    pub fn new() -> Self {
        Self { inner: transliterator::Engine::new() }
    }

    /// Add a bundled pack ZIP with its `index.json` entry as JSON (call `rebuild` after adding).
    /// Returns its info as JSON; a pack file that can't be read is listed with its problem.
    #[napi]
    pub fn add_bundled(&mut self, entry: String, bytes: Buffer) -> napi::Result<String> {
        self.inner.add_bundled_entry(&entry, bytes.to_vec()).map_err(error)
    }

    #[napi]
    pub fn add_imported(&mut self, bytes: Buffer) -> napi::Result<String> {
        self.inner.add_imported(bytes.to_vec()).map_err(error)
    }

    /// Saved `state.json`; "" for none.
    #[napi]
    pub fn set_state(&mut self, json: String) -> napi::Result<()> {
        self.inner.set_state(&json).map_err(error)
    }

    #[napi]
    pub fn state(&self) -> String {
        self.inner.state()
    }

    #[napi]
    pub fn rebuild(&mut self) {
        self.inner.rebuild()
    }

    #[napi]
    pub fn list(&self) -> String {
        self.inner.list()
    }

    #[napi]
    pub fn dependents(&self, id: String) -> String {
        self.inner.dependents(&id)
    }

    #[napi]
    pub fn set_disabled(&mut self, id: String, disabled: bool) -> napi::Result<()> {
        self.inner.set_disabled(&id, disabled).map_err(error)
    }

    #[napi]
    pub fn remove(&mut self, id: String) -> napi::Result<String> {
        self.inner.remove(&id).map_err(error)
    }

    #[napi]
    pub fn restore(&mut self, id: String) -> napi::Result<()> {
        self.inner.restore(&id).map_err(error)
    }

    #[napi]
    pub fn plan_import(&self, bytes: Buffer) -> napi::Result<String> {
        self.inner.plan_import(&bytes).map_err(error)
    }

    #[napi]
    pub fn import(&mut self, bytes: Buffer, confirmed: bool) -> napi::Result<String> {
        self.inner.import(&bytes, confirmed).map_err(error)
    }

    #[napi]
    pub fn imported_bytes(&self, id: String) -> Option<Buffer> {
        self.inner.imported_bytes(&id).map(Buffer::from)
    }

    #[napi]
    pub fn pack_json(&self, id: String) -> Option<String> {
        self.inner.pack_json(&id)
    }

    #[napi]
    pub fn direct_edit(&self, id: String, before: String, context: String, input: String, backspace: bool) -> napi::Result<String> {
        self.inner.direct_edit(&id, &before, &context, &input, backspace).map_err(error)
    }

    #[napi]
    pub fn gesture(&self, id: String, request: String) -> napi::Result<String> {
        self.inner.gesture(&id, &request).map_err(error)
    }

    #[napi]
    pub fn layout(&self, id: String) -> Option<String> {
        self.inner.layout(&id)
    }

    #[napi]
    pub fn missing_dependencies(&self, input_method_id: String) -> String {
        serde_json::to_string(&self.inner.store().missing_dependencies(&input_method_id))
            .unwrap_or_else(|_| "[]".into())
    }

    #[napi]
    pub fn transliterate(&self, transliteration_id: String, input: String) -> String {
        self.inner.store().transliterate(&transliteration_id, &input)
    }

    /// Converts a whole text word by word, taking each word's best candidate.
    #[napi]
    pub fn convert(&self, input_method_id: String, text: String) -> String {
        self.inner.store().convert(&input_method_id, &text)
    }

    /// Ranked candidates as a JSON array of {text, kind}; the first is what space commits.
    #[napi]
    pub fn candidates(&self, input_method_id: String, input: String, limit: u32) -> String {
        self.inner.candidates(&input_method_id, &input, limit.max(1) as usize)
    }
}

impl Default for PackStore {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::PackStore;

    #[test]
    fn empty_pack_store_behaves_consistently() {
        let store = PackStore::new();
        assert_eq!(store.list(), "[]");
        assert_eq!(store.missing_dependencies("none".into()), "[\"none\"]");
        assert_eq!(store.candidates("none".into(), "abc".into(), 1), "[]");
        assert_eq!(store.transliterate("none".into(), "abc".into()), "abc");
    }
}
