//! The ZIP container: reading with limits, writing deterministically, and multi-pack files.

use std::collections::HashMap;
use std::io::{Cursor, Read, Write};

use sha2::{Digest, Sha256};

use crate::{Manifest, Pack, PackFile, ResourceError, ValidationError, MANIFEST};

/// A pack file may not be larger than this, compressed or not.
pub const MAX_PACK_BYTES: u64 = 32 * 1024 * 1024;
/// A pack may not hold more files than this.
pub const MAX_PACK_ENTRIES: usize = 64;
/// A file holding several packs may not hold more than this.
pub const MAX_PACKS_PER_FILE: usize = 64;

pub fn sha256_hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

fn archive(message: impl std::fmt::Display) -> ResourceError {
    ResourceError::Archive(message.to_string())
}

/// Every file in a pack ZIP by path. Refuses archives that are too big, have too many entries,
/// unsafe paths or duplicate names.
pub fn read_zip(bytes: &[u8]) -> Result<HashMap<String, Vec<u8>>, ResourceError> {
    if bytes.len() as u64 > MAX_PACK_BYTES {
        return Err(archive("larger than 32 MiB"));
    }
    let mut zip = zip::ZipArchive::new(Cursor::new(bytes)).map_err(archive)?;
    if zip.len() > MAX_PACK_ENTRIES {
        return Err(archive(format!("more than {MAX_PACK_ENTRIES} files")));
    }
    let mut files = HashMap::new();
    let mut total = 0u64;
    for i in 0..zip.len() {
        let mut entry = zip.by_index(i).map_err(archive)?;
        if entry.is_dir() {
            continue;
        }
        let name = entry.name().map_err(archive)?.to_string();
        if name.starts_with('/') || name.split('/').any(|p| p == ".." || p.is_empty()) {
            return Err(archive(format!("unsafe path {name:?}")));
        }
        total = total.saturating_add(entry.size());
        if total > MAX_PACK_BYTES {
            return Err(archive("more than 32 MiB uncompressed"));
        }
        let mut data = Vec::with_capacity(entry.size() as usize);
        entry.by_ref().take(MAX_PACK_BYTES).read_to_end(&mut data).map_err(archive)?;
        if files.insert(name.clone(), data).is_some() {
            return Err(archive(format!("duplicate entry {name}")));
        }
    }
    Ok(files)
}

/// The packs in a file: the file itself if it is a pack (has `pack.json`), otherwise every `.zip`
/// inside it (a download that bundles several packs).
pub fn split_packs(bytes: &[u8]) -> Result<Vec<Vec<u8>>, ResourceError> {
    let files = read_zip(bytes)?;
    if files.contains_key(MANIFEST) {
        return Ok(vec![bytes.to_vec()]);
    }
    if files.contains_key("backup.json") {
        return Err(archive("this is a keyboard backup; use Backup and restore, not content-pack import"));
    }
    let mut nested: Vec<(String, Vec<u8>)> = files.into_iter().filter(|(name, _)| name.ends_with(".zip")).collect();
    if nested.is_empty() {
        return Err(archive("no pack.json and no packs inside"));
    }
    if nested.len() > MAX_PACKS_PER_FILE {
        return Err(archive(format!("more than {MAX_PACKS_PER_FILE} packs")));
    }
    nested.sort_by(|a, b| a.0.cmp(&b.0));
    Ok(nested.into_iter().map(|(_, bytes)| bytes).collect())
}

fn options() -> zip::write::SimpleFileOptions {
    zip::write::SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .last_modified_time(zip::DateTime::default())
}

/// Write files into a ZIP in the given order with fixed timestamps, so equal input gives equal
/// bytes.
pub fn write_zip(files: &[(String, Vec<u8>)]) -> Result<Vec<u8>, ResourceError> {
    write_zip_storing(files, &[])
}

/// [`write_zip`], but the named entries are STORED uncompressed, so readers can use their bytes
/// in place (a speech pack's `model.bin`, see [`crate::speech`]).
pub fn write_zip_storing(files: &[(String, Vec<u8>)], stored: &[&str]) -> Result<Vec<u8>, ResourceError> {
    let mut zip = zip::ZipWriter::new(Cursor::new(Vec::new()));
    for (name, data) in files {
        let mut options = options();
        if stored.contains(&name.as_str()) {
            options = options.compression_method(zip::CompressionMethod::Stored).large_file(data.len() as u64 >= u32::MAX as u64);
        }
        zip.start_file(name.as_str(), options).map_err(archive)?;
        zip.write_all(data).map_err(archive)?;
    }
    Ok(zip.finish().map_err(archive)?.into_inner())
}

/// Fill in the manifest's file list (size, SHA-256) for the payload, then write and re-read the
/// pack so only valid packs come out.
pub fn build_pack(mut manifest: Manifest, payload: Vec<(String, Vec<u8>)>) -> Result<(Manifest, Vec<u8>), ResourceError> {
    manifest.files = payload
        .iter()
        .map(|(path, data)| PackFile { path: path.clone(), sha256: sha256_hex(data), size: data.len() as u64 })
        .collect();
    let json = manifest_json(&manifest)?;
    let mut files = vec![(MANIFEST.to_string(), json.into_bytes())];
    files.extend(payload);
    let bytes = write_zip(&files)?;
    Pack::from_zip(&bytes)?;
    Ok((manifest, bytes))
}

/// `pack.json` as written by tools: pretty, two-space indent, trailing newline.
pub fn manifest_json(manifest: &Manifest) -> Result<String, ResourceError> {
    let mut json = serde_json::to_string_pretty(manifest).map_err(archive)?;
    json.push('\n');
    Ok(json)
}

/// A pack's id and version without reading its payload (for listings of large packs).
pub fn peek_manifest(bytes: &[u8]) -> Result<Manifest, ResourceError> {
    let mut zip = zip::ZipArchive::new(Cursor::new(bytes)).map_err(archive)?;
    let mut entry = zip.by_name(MANIFEST).map_err(|_| ValidationError::new(MANIFEST, "missing"))?;
    let mut data = Vec::new();
    entry.by_ref().take(1024 * 1024).read_to_end(&mut data).map_err(archive)?;
    Ok(Manifest::parse(&data)?)
}
