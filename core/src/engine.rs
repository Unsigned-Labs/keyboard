//! The pack manager and the store it builds, behind one JSON-in/JSON-out surface so the JNI,
//! wasm and Node bindings stay thin and identical.

use serde_json::json;

use crate::manager::PackManager;
use crate::store::PackStore;

#[derive(Default)]
pub struct Engine {
    pub manager: PackManager,
    store: PackStore,
}

fn to_json<T: serde::Serialize>(value: &T) -> String {
    serde_json::to_string(value).expect("serializes")
}

impl Engine {
    pub fn new() -> Self {
        Self { manager: PackManager::new(), store: PackStore::new() }
    }

    pub fn store(&self) -> &PackStore {
        &self.store
    }

    /// Bounded JSON bridge shared by JNI, wasm and Node. Invalid requests are errors.
    pub fn gesture(&self, id: &str, request: &str) -> Result<String, String> {
        if request.len() > 256_000 { return Err("Gesture request too large".into()); }
        let request: crate::gesture::GestureRequest = serde_json::from_str(request).map_err(|e|e.to_string())?;
        Ok(to_json(&self.store.gesture(id, &request)))
    }

    /// Load the packs in use again after adding packs or changing the state.
    pub fn rebuild(&mut self) {
        self.store = self.manager.build_store();
    }

    pub fn add_bundled(&mut self, bytes: Vec<u8>, removable: bool) -> Result<String, String> {
        self.manager.add_bundled(bytes, removable).map(|i| to_json(&i)).map_err(|e| e.to_string())
    }

    pub fn add_imported(&mut self, bytes: Vec<u8>) -> Result<String, String> {
        self.manager.add_imported(bytes).map(|i| to_json(&i)).map_err(|e| e.to_string())
    }

    /// `state.json` as saved by the platform; an empty string means no changes yet.
    pub fn set_state(&mut self, json: &str) -> Result<(), String> {
        if json.trim().is_empty() {
            self.manager.set_state(crate::PackState::new());
            return Ok(());
        }
        self.manager.set_state_json(json)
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

    pub fn set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), String> {
        self.manager.set_disabled(id, disabled)?;
        self.rebuild();
        Ok(())
    }

    /// Returns `"imported"` (delete its file) or `"bundled"` (hidden until restored).
    pub fn remove(&mut self, id: &str) -> Result<String, String> {
        let origin = self.manager.remove(id)?;
        self.rebuild();
        Ok(json!(origin).as_str().expect("string").to_string())
    }

    pub fn restore(&mut self, id: &str) -> Result<(), String> {
        self.manager.restore(id)?;
        self.rebuild();
        Ok(())
    }

    pub fn plan_import(&self, bytes: &[u8]) -> Result<String, String> {
        self.manager.plan_import(bytes).map(|p| to_json(&p))
    }

    /// Imports and returns the ids (JSON array) whose bytes the platform must save.
    pub fn import(&mut self, bytes: &[u8], confirmed: bool) -> Result<String, String> {
        let ids = self.manager.import(bytes, confirmed)?;
        self.rebuild();
        Ok(to_json(&ids))
    }

    pub fn imported_bytes(&self, id: &str) -> Option<Vec<u8>> {
        self.manager.imported_bytes(id).map(<[u8]>::to_vec)
    }

    pub fn pack_json(&self, id: &str) -> Option<String> {
        self.store.pack_json(id)
    }

    pub fn layout(&self, id: &str) -> Option<String> {
        self.store.layout(id).map(|l| to_json(&l))
    }

    /// Shared suffix edit for a direct CLDR layout. Context is opaque and editor-local.
    pub fn direct_edit(&self, id: &str, before: &str, context: &str, input: &str, backspace: bool) -> Result<String, String> {
        let layout = self.store.layout(id).ok_or("layout is not active")?;
        if layout.input != unsigned_resource_format::LayoutInput::Direct {
            return Err("direct edits require a direct layout".into());
        }
        crate::direct::edit(id, &layout, before, context, input, backspace).map(|e| to_json(&e))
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
    use crate::testing::{fixture, fixture_ids};

    #[test]
    fn bindings_see_the_same_json_for_themes_removal_and_candidates() {
        let mut engine = Engine::new();
        for id in fixture_ids() {
            engine.add_bundled(fixture(&id), id != "org.example.layout.letters").unwrap();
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
}

/// The same JSON with the real default packs (`--features pack-sources`).
#[cfg(all(test, feature = "pack-sources"))]
mod source_tests {
    use super::*;
    use crate::testing::{all_ids, pack};

    #[test]
    fn bindings_see_the_same_json_for_layouts_roles_themes_and_removal() {
        let mut engine = Engine::new();
        for id in all_ids() {
            engine.add_bundled(pack(&id), id != "in.unsigned.layout.qwerty").unwrap();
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
