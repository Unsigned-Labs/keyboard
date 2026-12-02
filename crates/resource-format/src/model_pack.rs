//! Stream verification shared by model packs ([`crate::speech`], [`crate::translation`]).
//!
//! Model packs are far larger than typing packs, so platforms never load them into memory.
//! [`verify_model_pack`] reads a pack file from disk once: the manifest, the kind, every listed
//! file's size and SHA-256, no unlisted entries, and where each STORED entry's bytes lie so a
//! native engine can read them in place.

use std::collections::{BTreeMap, HashSet};
use std::io::{Read, Seek};

use sha2::{Digest, Sha256};

use crate::{Manifest, ResourceError, ResourceKind, ValidationError, MANIFEST};

/// Where a listed file lies inside the pack ZIP.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    /// Offset of the file's bytes from the start of the pack file, if STORED.
    pub offset: Option<u64>,
    pub size: u64,
    /// The first bytes of the file (at most the requested header length).
    pub head: Vec<u8>,
}

/// A stream-verified model pack.
#[derive(Debug, Clone)]
pub struct VerifiedPack {
    pub manifest: Manifest,
    pub entries: BTreeMap<String, Entry>,
    /// SHA-256 of the whole pack file, the registry's object identity.
    pub sha256: String,
    pub size: u64,
}

pub(crate) fn archive(message: impl std::fmt::Display) -> ResourceError {
    ResourceError::Archive(message.to_string())
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Verify a `kind` pack of at most `limit` bytes (file and uncompressed total), keeping the
/// first `head_bytes` of every listed file.
pub fn verify_model_pack<R: Read + Seek>(
    mut reader: R,
    kind: ResourceKind,
    limit: u64,
    head_bytes: usize,
) -> Result<(VerifiedPack, zip::ZipArchive<R>), ResourceError> {
    let size = reader.seek(std::io::SeekFrom::End(0)).map_err(archive)?;
    if size > limit {
        return Err(archive(format!("larger than {} MiB", limit >> 20)));
    }
    reader.rewind().map_err(archive)?;
    let mut whole = Sha256::new();
    let mut buffer = vec![0u8; 1 << 16];
    loop {
        let count = reader.read(&mut buffer).map_err(archive)?;
        if count == 0 {
            break;
        }
        whole.update(&buffer[..count]);
    }
    let sha256 = hex(whole.finalize().as_slice());
    reader.rewind().map_err(archive)?;
    let mut zip = zip::ZipArchive::new(reader).map_err(archive)?;
    if zip.len() > crate::container::MAX_PACK_ENTRIES {
        return Err(archive("too many files"));
    }
    let manifest = {
        let mut entry = zip.by_name(MANIFEST).map_err(|_| ValidationError::new(MANIFEST, "missing"))?;
        let mut data = Vec::new();
        entry.by_ref().take(1024 * 1024 + 1).read_to_end(&mut data).map_err(archive)?;
        if data.len() > 1024 * 1024 {
            return Err(ValidationError::new(MANIFEST, "larger than 1 MiB").into());
        }
        Manifest::parse(&data)?
    };
    if manifest.kind != kind {
        let name = serde_json::to_value(kind).ok().and_then(|v| v.as_str().map(str::to_owned)).unwrap_or_default();
        return Err(ValidationError::new("kind", format!("not a {name} pack")).into());
    }
    let listed: HashSet<&str> = manifest.files.iter().map(|f| f.path.as_str()).collect();
    let mut total = 0u64;
    for i in 0..zip.len() {
        let entry = zip.by_index_raw(i).map_err(archive)?;
        let name = entry.name().map_err(archive)?.to_string();
        if entry.is_dir() {
            continue;
        }
        if name != MANIFEST && !listed.contains(name.as_str()) {
            return Err(archive(format!("{name:?} isn't listed in pack.json")));
        }
        total = total.saturating_add(entry.size());
    }
    if total > limit {
        return Err(archive("too large uncompressed"));
    }
    let mut entries = BTreeMap::new();
    for file in &manifest.files {
        let mut entry = zip.by_name(&file.path).map_err(|_| ValidationError::new(&file.path, "listed in pack.json but missing"))?;
        if entry.size() != file.size {
            return Err(ValidationError::new(&file.path, "size doesn't match pack.json").into());
        }
        let offset = if entry.compression() == zip::CompressionMethod::Stored { entry.data_start() } else { None };
        let mut hash = Sha256::new();
        let mut head = Vec::with_capacity(head_bytes);
        let mut read = 0u64;
        loop {
            let count = entry.read(&mut buffer).map_err(archive)?;
            if count == 0 {
                break;
            }
            if head.len() < head_bytes {
                head.extend_from_slice(&buffer[..count.min(head_bytes - head.len())]);
            }
            hash.update(&buffer[..count]);
            read += count as u64;
            if read > file.size {
                break;
            }
        }
        let actual = hex(hash.finalize().as_slice());
        if read != file.size || actual != file.sha256 {
            return Err(ValidationError::new(
                &file.path,
                format!("content doesn't match pack.json (SHA-256 {actual}, {read} bytes): the file is damaged or was changed"),
            )
            .into());
        }
        entries.insert(file.path.clone(), Entry { offset, size: file.size, head });
    }
    Ok((VerifiedPack { manifest, entries, sha256, size }, zip))
}
