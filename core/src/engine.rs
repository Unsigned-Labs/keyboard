//! The pack manager and the store it builds, behind one JSON-in/JSON-out surface so the JNI,
//! wasm and Node bindings stay thin and identical.

use serde_json::json;

use crate::manager::{PackManager, PackManagerError};
use crate::store::PackStore;

/// Structured errors returned by [`Engine`] operations.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineError {
    GestureRequestTooLarge,
    InvalidJson(String),
    PackManager(PackManagerError),
    Resource(String),
    LayoutNotActive,
    NotDirectLayout,
    DirectEdit(String),
    Serialization(String),
}

impl std::fmt::Display for EngineError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::GestureRequestTooLarge => write!(f, "Gesture request too large"),
            Self::InvalidJson(msg) | Self::Resource(msg) | Self::DirectEdit(msg) | Self::Serialization(msg) => {
                write!(f, "{msg}")
            }
            Self::PackManager(err) => write!(f, "{err}"),
            Self::LayoutNotActive => write!(f, "layout is not active"),
            Self::NotDirectLayout => write!(f, "direct edits require a direct layout"),
        }
    }
}

impl std::error::Error for EngineError {}

impl From<PackManagerError> for EngineError {
    fn from(err: PackManagerError) -> Self {
        Self::PackManager(err)
    }
}

impl From<unsigned_resource_format::ResourceError> for EngineError {
    fn from(err: unsigned_resource_format::ResourceError) -> Self {
        Self::Resource(err.to_string())
    }
}

impl From<serde_json::Error> for EngineError {
    fn from(err: serde_json::Error) -> Self {
        Self::InvalidJson(err.to_string())
    }
}

impl From<EngineError> for String {
    fn from(err: EngineError) -> Self {
        err.to_string()
    }
}

/// Explicit synchronization state between `manager` and `store`.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
enum StoreSync {
    #[default]
    Clean,
    Dirty,
}

#[derive(Default)]
pub struct Engine {
    pub manager: PackManager,
    store: PackStore,
    sync: StoreSync,
}

fn to_json<T: serde::Serialize>(value: &T) -> String {
    serde_json::to_string(value).unwrap_or_else(|_| "null".to_string())
}

fn try_to_json<T: serde::Serialize>(value: &T) -> Result<String, EngineError> {
    serde_json::to_string(value).map_err(|e| EngineError::Serialization(e.to_string()))
}

impl Engine {
    pub fn new() -> Self {
        Self { manager: PackManager::new(), store: PackStore::new(), sync: StoreSync::Clean }
    }

    pub fn manager(&self) -> &PackManager {
        &self.manager
    }

    pub fn store(&self) -> &PackStore {
        &self.store
    }

    /// Whether `add_bundled_entry`, `add_imported`, or `set_state` has mutated pack selection since the
    /// last [`Self::rebuild`].
    pub fn is_store_dirty(&self) -> bool {
        self.sync == StoreSync::Dirty
    }

    /// Bounded JSON bridge shared by JNI, wasm and Node. Invalid requests are errors.
    pub fn gesture(&self, id: &str, request: &str) -> Result<String, String> {
        self.try_gesture(id, request).map_err(Into::into)
    }

    /// Typed variant of [`Self::gesture`].
    pub fn try_gesture(&self, id: &str, request: &str) -> Result<String, EngineError> {
        if request.len() > 256_000 {
            return Err(EngineError::GestureRequestTooLarge);
        }
        let request: crate::gesture::GestureRequest = serde_json::from_str(request)?;
        try_to_json(&self.store.gesture(id, &request))
    }

    /// Synchronize the active pack store after adding packs or changing the state.
    /// Unchanged packs are reused incrementally instead of re-parsing every ZIP.
    pub fn rebuild(&mut self) {
        self.manager.sync_store(&mut self.store);
        self.sync = StoreSync::Clean;
    }

    /// Add a pack the app ships with its `index.json` entry (JSON). A pack file that can't be read is
    /// listed with its problem instead of failing; only an unreadable entry is an error.
    pub fn add_bundled_entry(&mut self, entry: &str, bytes: Vec<u8>) -> Result<String, String> {
        self.try_add_bundled_entry(entry, bytes).map_err(Into::into)
    }

    pub fn try_add_bundled_entry(&mut self, entry: &str, bytes: Vec<u8>) -> Result<String, EngineError> {
        let entry: crate::format::index::IndexEntry =
            serde_json::from_str(entry).map_err(|e| EngineError::InvalidJson(format!("index.json entry: {e}")))?;
        try_to_json(&self.add_bundled_index_entry(&entry, bytes))
    }

    /// Typed variant of [`Self::add_bundled_entry`] for Rust apps that read `index.json` themselves.
    pub fn add_bundled_index_entry(&mut self, entry: &crate::format::index::IndexEntry, bytes: Vec<u8>) -> crate::format::PackInfo {
        let info = self.manager.add_bundled_entry(entry, bytes);
        self.sync = StoreSync::Dirty;
        info
    }

    pub fn add_imported(&mut self, bytes: Vec<u8>) -> Result<String, String> {
        self.try_add_imported(bytes).map_err(Into::into)
    }

    pub fn try_add_imported(&mut self, bytes: Vec<u8>) -> Result<String, EngineError> {
        let info = self.manager.add_imported(bytes)?;
        self.sync = StoreSync::Dirty;
        try_to_json(&info)
    }

    /// `state.json` as saved by the platform; an empty string means no changes yet.
    pub fn set_state(&mut self, json: &str) -> Result<(), String> {
        self.try_set_state(json).map_err(Into::into)
    }

    pub fn try_set_state(&mut self, json: &str) -> Result<(), EngineError> {
        if json.trim().is_empty() {
            self.manager.set_state(crate::PackState::new());
            self.sync = StoreSync::Dirty;
            return Ok(());
        }
        self.manager.try_set_state_json(json)?;
        self.sync = StoreSync::Dirty;
        Ok(())
    }

    pub fn state(&self) -> String {
        self.manager.state_json()
    }

    /// Every pack with origin, removable, disabled, removed, active and problem.
    pub fn list(&self) -> String {
        to_json(&self.manager.list())
    }

    pub fn dependents(&self, id: &str) -> String {
        to_json(&self.manager.dependents(id))
    }

    /// [`PackManager::removal_plan`] for a JSON array of pack ids.
    pub fn removal_plan(&self, ids_json: &str) -> Result<String, String> {
        let ids: Vec<String> = serde_json::from_str(ids_json).map_err(|e| e.to_string())?;
        Ok(to_json(&self.manager.removal_plan(&ids)))
    }

    pub fn set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), String> {
        self.try_set_disabled(id, disabled).map_err(Into::into)
    }

    pub fn try_set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), EngineError> {
        self.manager.try_set_disabled(id, disabled)?;
        self.rebuild();
        Ok(())
    }

    /// Returns `"imported"` (delete its file) or `"bundled"` (hidden until restored).
    pub fn remove(&mut self, id: &str) -> Result<String, String> {
        self.try_remove(id).map_err(Into::into)
    }

    pub fn try_remove(&mut self, id: &str) -> Result<String, EngineError> {
        let origin = self.manager.try_remove(id)?;
        self.rebuild();
        Ok(origin.as_str().to_string())
    }

    pub fn restore(&mut self, id: &str) -> Result<(), String> {
        self.try_restore(id).map_err(Into::into)
    }

    pub fn try_restore(&mut self, id: &str) -> Result<(), EngineError> {
        self.manager.try_restore(id)?;
        self.rebuild();
        Ok(())
    }

    pub fn plan_import(&self, bytes: &[u8]) -> Result<String, String> {
        self.try_plan_import(bytes).map_err(Into::into)
    }

    pub fn try_plan_import(&self, bytes: &[u8]) -> Result<String, EngineError> {
        let plan = self.manager.try_plan_import(bytes)?;
        try_to_json(&plan)
    }

    /// Imports and returns the ids (JSON array) whose bytes the platform must save.
    pub fn import(&mut self, bytes: &[u8], confirmed: bool) -> Result<String, String> {
        self.try_import(bytes, confirmed).map_err(Into::into)
    }

    pub fn try_import(&mut self, bytes: &[u8], confirmed: bool) -> Result<String, EngineError> {
        let ids = self.manager.try_import(bytes, confirmed)?;
        self.rebuild();
        try_to_json(&ids)
    }

    pub fn validate_restore(&self, imports: Vec<Vec<u8>>, state_json: &str) -> Result<Vec<unsigned_resource_format::PackInfo>, String> {
        self.manager.validate_restore(imports, state_json)
    }

    pub fn imported_bytes(&self, id: &str) -> Option<Vec<u8>> {
        self.manager.imported_bytes(id).map(<[u8]>::to_vec)
    }

    /// A pack as JSON: the loaded pack with its runtime projection, or for an installed pack that
    /// is switched off or can't load, its manifest facts with `"active": false`.
    pub fn pack_json(&self, id: &str) -> Option<String> {
        self.store.pack_json(id).or_else(|| {
            self.manager.installed_manifest(id).map(|m| crate::store::manifest_facts(m, false).to_string())
        })
    }

    pub fn layout(&self, id: &str) -> Option<String> {
        self.store.layout(id).map(|l| to_json(&l))
    }

    /// Shared suffix edit for a direct CLDR layout. Context is opaque and editor-local.
    pub fn direct_edit(&self, id: &str, before: &str, context: &str, input: &str, backspace: bool) -> Result<String, String> {
        self.try_direct_edit(id, before, context, input, backspace).map_err(Into::into)
    }

    pub fn try_direct_edit(&self, id: &str, before: &str, context: &str, input: &str, backspace: bool) -> Result<String, EngineError> {
        let layout = self.store.layout(id).ok_or(EngineError::LayoutNotActive)?;
        if layout.input != unsigned_resource_format::LayoutInput::Direct {
            return Err(EngineError::NotDirectLayout);
        }
        let edit = crate::direct::edit(id, &layout, before, context, input, backspace)
            .map_err(EngineError::DirectEdit)?;
        try_to_json(&edit)
    }

    /// The layout pack id for a role (`symbols`, `numeric`, `email`…).
    pub fn layout_for_role(&self, role: &str) -> Option<String> {
        let role = serde_json::from_value(json!(role)).ok()?;
        self.store.layout_for_role(role).map(str::to_string)
    }

    /// Theme colours (token name → ARGB) and dimensions for `light` or `dark`.
    pub fn theme(&self, appearance: &str) -> Option<String> {
        let appearance = serde_json::from_value(json!(appearance)).ok()?;
        self.store.theme(appearance).map(to_json)
    }

    pub fn kaomoji(&self) -> String {
        to_json(&self.store.kaomoji())
    }

    pub fn candidates(&self, input_method: &str, input: &str, limit: usize) -> String {
        to_json(&self.store.candidates(input_method, input, limit))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{fixture, fixture_ids, index_entry_json};

    #[test]
    fn bindings_see_the_same_json_for_themes_removal_and_candidates() {
        let mut engine = Engine::new();
        for id in fixture_ids() {
            let bytes = fixture(&id);
            engine.add_bundled_entry(&index_entry_json(&bytes, id != "org.example.layout.letters"), bytes).unwrap();
        }
        engine.set_state("").unwrap();
        engine.rebuild();
        assert_eq!(engine.layout_for_role("nonsense"), None);
        let theme: serde_json::Value = serde_json::from_str(&engine.theme("dark").unwrap()).unwrap();
        assert_eq!(theme["colors"]["md.sys.color.surface-container"], 0xFF111111_u32);
        assert_eq!(engine.remove("org.example.kaomoji").unwrap(), "bundled");
        assert_eq!(engine.kaomoji(), "[]");
        let state: serde_json::Value = serde_json::from_str(&engine.state()).unwrap();
        assert_eq!(state["removed"], json!(["org.example.kaomoji"]));
        engine.restore("org.example.kaomoji").unwrap();
        assert_eq!(engine.kaomoji(), r#"[{"id":"fixture","items":["(o_o)","(-_-)"]}]"#);
        let candidates: serde_json::Value = serde_json::from_str(&engine.candidates("org.example.input.toy", "kaman", 1)).unwrap();
        assert_eq!(candidates[0]["text"], "कमन");
    }

    #[test]
    fn bundled_entries_list_an_unreadable_file_and_refuse_only_an_unreadable_entry() {
        let mut engine = Engine::new();
        let entry = json!({
            "id": "org.example.kaomoji", "kind": "kaomoji", "version": "1.0.0", "name": "Kaomoji (fixture)",
            "file": "org.example.kaomoji.zip", "size": 9, "sha256": "", "removable": true
        });
        let info: serde_json::Value = serde_json::from_str(&engine.add_bundled_entry(&entry.to_string(), b"not a zip".to_vec()).unwrap()).unwrap();
        assert_eq!(info["id"], "org.example.kaomoji");
        assert!(engine.add_bundled_entry("{}", fixture("org.example.kaomoji")).unwrap_err().starts_with("index.json entry:"));
        engine.rebuild();
        let list: serde_json::Value = serde_json::from_str(&engine.list()).unwrap();
        assert_eq!(list.as_array().unwrap().len(), 1);
        assert_eq!(list[0]["active"], false);
        assert!(list[0]["problem"].as_str().unwrap().starts_with("not a pack file:"));
        assert_eq!(engine.kaomoji(), "[]");
    }

    #[test]
    fn pack_json_shows_manifest_facts_for_loaded_and_switched_off_packs() {
        let mut engine = Engine::new();
        for id in fixture_ids() {
            let bytes = fixture(&id);
            engine.add_bundled_entry(&index_entry_json(&bytes, id != "org.example.layout.letters"), bytes).unwrap();
        }
        engine.rebuild();
        let read = |engine: &Engine, id: &str| -> serde_json::Value { serde_json::from_str(&engine.pack_json(id).unwrap()).unwrap() };
        let toy = read(&engine, "org.example.input.toy");
        assert_eq!(toy["active"], true);
        assert_eq!(toy["script"], "Deva");
        assert_eq!(toy["description"], "Type Latin letters and get toy Devanagari (fixture).");
        assert_eq!(toy["input_method"]["example"], json!({"input": "kaman", "output": "कमन"}));
        assert_eq!(toy["input_method"]["transliteration"], "org.example.transliteration.toy");
        assert_eq!(toy["requires"][2], json!({"id": "org.example.dictionary.toy", "version": "^1.0.0", "optional": true}));
        let dictionary = read(&engine, "org.example.dictionary.toy");
        assert!(dictionary["dictionary"]["words"].as_u64().unwrap() > 0);
        assert!(dictionary["dictionary"].get("extends").is_none());
        let theme = read(&engine, "org.example.theme.dark");
        assert!(theme["theme"]["colors"].is_object() && theme.get("description").is_none());

        engine.set_disabled("org.example.input.toy", true).unwrap();
        let off = read(&engine, "org.example.input.toy");
        assert_eq!(off["active"], false);
        assert_eq!(off["input_method"], toy["input_method"]);
        assert_eq!((&off["description"], &off["requires"], &off["dependencies"]), (&toy["description"], &toy["requires"], &toy["dependencies"]));
        let mut files = unsigned_resource_format::container::read_zip(&fixture("org.example.dictionary.toy")).unwrap();
        let mut manifest: unsigned_resource_format::Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
        manifest.id = "org.example.dictionary.toy.extra".into();
        manifest.requires = vec![unsigned_resource_format::Requirement { id: "org.example.dictionary.toy".into(), version: "^1.0.0".into(), optional: false }];
        manifest.dictionary.as_mut().unwrap().extends = Some("org.example.dictionary.toy".into());
        let payload = files.into_iter().collect();
        engine.add_imported(unsigned_resource_format::container::build_pack(manifest, payload).unwrap().1).unwrap();
        engine.rebuild();
        let extra = read(&engine, "org.example.dictionary.toy.extra");
        assert_eq!((&extra["active"], &extra["dictionary"]["extends"]), (&json!(true), &json!("org.example.dictionary.toy")));
        assert!(extra["dictionary"]["words"].as_u64().unwrap() > 0);
        engine.set_disabled("org.example.dictionary.toy.extra", true).unwrap();
        assert_eq!(read(&engine, "org.example.dictionary.toy.extra")["dictionary"], json!({"extends": "org.example.dictionary.toy"}));
        engine.remove("org.example.kaomoji").unwrap();
        assert_eq!(engine.pack_json("org.example.kaomoji"), None, "removed packs are not installed");
        assert_eq!(engine.pack_json("org.example.unknown"), None);
    }

    #[test]
    fn engine_tracks_dirty_sync_and_returns_typed_errors() {
        let mut engine = Engine::new();
        assert!(!engine.is_store_dirty());
        for id in fixture_ids() {
            let bytes = fixture(&id);
            engine.add_bundled_entry(&index_entry_json(&bytes, id != "org.example.layout.letters"), bytes).unwrap();
        }
        assert!(engine.is_store_dirty());
        engine.rebuild();
        assert!(!engine.is_store_dirty());

        let oversized = " ".repeat(256_001);
        assert_eq!(engine.try_gesture("org.example.input.toy", &oversized), Err(EngineError::GestureRequestTooLarge));
        assert_eq!(
            engine.try_direct_edit("missing.layout", "", "", "a", false),
            Err(EngineError::LayoutNotActive)
        );
        assert_eq!(
            engine.try_restore("org.example.kaomoji"),
            Err(EngineError::PackManager(PackManagerError::NotRemoved("org.example.kaomoji".into())))
        );
    }
}

/// The same JSON with the real default packs (`--features pack-sources`).
#[cfg(all(test, feature = "pack-sources"))]
mod source_tests {
    use super::*;
    use crate::testing::{all_ids, index_entry_json, pack};

    #[test]
    fn bindings_see_the_same_json_for_layouts_roles_themes_and_removal() {
        let mut engine = Engine::new();
        for id in all_ids() {
            let bytes = pack(&id);
            engine.add_bundled_entry(&index_entry_json(&bytes, id != "in.unsigned.layout.qwerty"), bytes).unwrap();
        }
        engine.set_state("").unwrap();
        engine.rebuild();
        assert_eq!(engine.layout_for_role("email").as_deref(), Some("in.unsigned.layout.email"));
        assert_eq!(engine.layout_for_role("nonsense"), None);
        let theme: serde_json::Value = serde_json::from_str(&engine.theme("dark").unwrap()).unwrap();
        assert_eq!(theme["colors"]["md.sys.color.surface-container"], 0xFF121212_u32);
        assert_eq!(engine.remove("in.unsigned.kaomoji").unwrap(), "bundled");
        assert_eq!(engine.kaomoji(), "[]");
        let state: serde_json::Value = serde_json::from_str(&engine.state()).unwrap();
        assert_eq!(state["removed"], json!(["in.unsigned.kaomoji"]));
        engine.restore("in.unsigned.kaomoji").unwrap();
        assert_ne!(engine.kaomoji(), "[]");
        let candidates: serde_json::Value = serde_json::from_str(&engine.candidates("in.unsigned.input.hi.phonetic", "bharat", 1)).unwrap();
        assert_eq!(candidates[0]["text"], "भारत");
    }
}
