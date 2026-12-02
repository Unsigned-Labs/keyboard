//! `index.json`: the catalogue of packs an app bundles, written by `packtool build`.
//!
//! Apps read it to know which bundled packs exist, which may be removed, and which input method
//! to start with, without opening every pack.

use serde::{Deserialize, Serialize};

use crate::{Manifest, Requirement, ResourceKind};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Index {
    pub format_version: u32,
    pub platform: String,
    /// The input method a fresh install starts with.
    pub default_input_method: String,
    pub packs: Vec<IndexEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct IndexEntry {
    pub id: String,
    pub kind: ResourceKind,
    pub version: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub language: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub script: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub requires: Vec<Requirement>,
    /// File name of the pack next to `index.json`.
    pub file: String,
    pub size: u64,
    pub sha256: String,
    /// False for the packs every install keeps (base QWERTY, symbols, editor pads, themes, emoji
    /// catalogue, CLDR data). Decided by the app's catalogue, never by a pack itself.
    pub removable: bool,
}

impl IndexEntry {
    pub fn new(manifest: &Manifest, file: String, size: u64, sha256: String, removable: bool) -> Self {
        Self {
            id: manifest.id.clone(),
            kind: manifest.kind,
            version: manifest.version.clone(),
            name: manifest.name.clone(),
            language: manifest.language.clone(),
            script: manifest.script.clone(),
            requires: manifest.requires.clone(),
            file,
            size,
            sha256,
            removable,
        }
    }
}

impl Index {
    /// `id` and every pack it needs (optional ones included), dependencies first.
    pub fn closure(&self, id: &str) -> Vec<&IndexEntry> {
        let mut out: Vec<&IndexEntry> = Vec::new();
        fn visit<'a>(index: &'a Index, id: &str, out: &mut Vec<&'a IndexEntry>, depth: usize) {
            if depth > 16 || out.iter().any(|e| e.id == id) {
                return;
            }
            let Some(entry) = index.packs.iter().find(|e| e.id == id) else {
                return;
            };
            for requirement in &entry.requires {
                visit(index, &requirement.id, out, depth + 1);
            }
            if !out.iter().any(|e| e.id == id) {
                out.push(entry);
            }
        }
        visit(self, id, &mut out, 0);
        out
    }
}
