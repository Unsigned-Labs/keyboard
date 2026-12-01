//! Test helpers: packs as ZIP bytes.
//!
//! - `fixture*`: the small synthetic packs committed in `fixtures/packs` (not language data), for
//!   behaviour that doesn't depend on real content.
//! - `pack*`: the repo's real bundled packs, for tests that pin real typing output.

use std::path::{Path, PathBuf};

use unsigned_resource_format::container::write_zip;
use unsigned_resource_format::{Manifest, MANIFEST};

/// A pack directory zipped the way packtool does it.
pub fn zip_dir(dir: &Path) -> Vec<u8> {
    let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap_or_else(|e| panic!("{}: {e}", dir.display()));
    let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
    let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
    for file in &manifest.files {
        files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
    }
    write_zip(&files).unwrap()
}

/// Every pack id in a directory of pack directories, sorted.
fn ids_in(root: &Path) -> Vec<String> {
    let mut ids: Vec<String> = std::fs::read_dir(root)
        .unwrap_or_else(|e| panic!("{}: {e}", root.display()))
        .filter_map(|e| e.ok())
        .filter(|e| e.path().join(MANIFEST).is_file())
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .collect();
    ids.sort();
    ids
}

pub fn fixtures_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../fixtures/packs")
}

/// A synthetic fixture pack.
pub fn fixture(id: &str) -> Vec<u8> {
    zip_dir(&fixtures_dir().join(id))
}

/// Every fixture pack id, sorted.
pub fn fixture_ids() -> Vec<String> {
    ids_in(&fixtures_dir())
}

/// The real packs the apps bundle.
pub fn packs_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../packs")
}

/// The real optional packs.
pub fn extras_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../extras/packs")
}

/// A real default pack.
pub fn pack(id: &str) -> Vec<u8> {
    zip_dir(&packs_dir().join(id))
}

/// Every real default pack id, sorted.
pub fn all_ids() -> Vec<String> {
    ids_in(&packs_dir())
}
