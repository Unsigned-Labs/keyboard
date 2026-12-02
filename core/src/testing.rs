//! Test helpers: the repo's bundled packs as ZIP bytes.

use std::path::{Path, PathBuf};

use unsigned_resource_format::container::write_zip;
use unsigned_resource_format::{Manifest, MANIFEST};

pub fn packs_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../packs")
}

/// A pack directory zipped the way packtool does it.
pub fn zip_dir(dir: &Path) -> Vec<u8> {
    let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap();
    let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
    let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
    for file in &manifest.files {
        files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
    }
    write_zip(&files).unwrap()
}

pub fn pack(id: &str) -> Vec<u8> {
    zip_dir(&packs_dir().join(id))
}

/// Every bundled pack id, sorted.
pub fn all_ids() -> Vec<String> {
    let mut ids: Vec<String> = std::fs::read_dir(packs_dir())
        .unwrap()
        .filter_map(|e| e.ok())
        .filter(|e| e.path().join(MANIFEST).is_file())
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .collect();
    ids.sort();
    ids
}
