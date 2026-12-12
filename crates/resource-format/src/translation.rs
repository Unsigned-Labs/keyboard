//! `translation` packs: a CTranslate2 sequence-to-sequence model plus its SentencePiece models.
//!
//! The payloads keep their upstream formats: the CTranslate2 model directory files
//! (`model.bin`, `config.json`, `source_vocabulary.json`, `target_vocabulary.json`) and the
//! SentencePiece models (`source.spm`, `target.spm`). The manifest section names the model
//! format, the text pre/post-processing the model was trained with, and the languages offered.
//! Like speech packs, translation packs are never loaded into the typing engine:
//! [`open_translation_pack`] stream-verifies a pack on disk and reports where each STORED file
//! lies inside the ZIP, so the native engine reads them in place.

use std::collections::{BTreeMap, HashSet};
use std::io::{Read, Seek};

use serde::{Deserialize, Serialize};

use crate::model_pack::{archive, verify_model_pack};
use crate::{Manifest, ResourceError, ResourceKind, ValidationError};

pub const MODEL_FILE: &str = "model.bin";
pub const CONFIG_FILE: &str = "config.json";
pub const SOURCE_VOCABULARY: &str = "source_vocabulary.json";
pub const TARGET_VOCABULARY: &str = "target_vocabulary.json";
pub const SOURCE_SPM: &str = "source.spm";
pub const TARGET_SPM: &str = "target.spm";
/// Files the engine reads; each must be STORED so it can be read in place.
pub const ENGINE_FILES: [&str; 6] = [MODEL_FILE, CONFIG_FILE, SOURCE_VOCABULARY, TARGET_VOCABULARY, SOURCE_SPM, TARGET_SPM];
/// The only supported model format: a CTranslate2 model directory.
pub const CTRANSLATE2: &str = "ctranslate2";
/// IndicTrans2 text processing (see `transliterator::translation`).
pub const INDICTRANS2: &str = "indictrans2";
/// Largest translation pack file (and total uncompressed size) a platform accepts.
pub const MAX_TRANSLATION_PACK_BYTES: u64 = 256 * 1024 * 1024;
/// Largest config/vocabulary file read into memory for checks.
const MAX_METADATA_BYTES: u64 = 16 * 1024 * 1024;
/// CTranslate2 binary model versions this engine reads (CTranslate2 4.x writes 6).
const CT2_BINARY_VERSIONS: std::ops::RangeInclusive<u32> = 1..=6;

/// Languages IndicTrans2 processing supports here, with the model's FLORES-200 style tags.
pub const INDICTRANS2_TAGS: [(&str, &str); 4] = [("en", "eng_Latn"), ("as", "asm_Beng"), ("bn", "ben_Beng"), ("hi", "hin_Deva")];

pub fn indictrans2_tag(language: &str) -> Option<&'static str> {
    INDICTRANS2_TAGS.iter().find(|(l, _)| *l == language).map(|(_, t)| *t)
}

/// Manifest section of `translation` packs.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct TranslationOptions {
    /// Model format; `ctranslate2`.
    pub format: String,
    /// Text processing the model was trained with; `indictrans2`.
    pub preprocessing: String,
    /// BCP 47 languages the model is offered to translate from, in display order.
    pub source_languages: Vec<String>,
    /// BCP 47 languages it is offered to translate into. Every source/target pair of different
    /// languages is offered, so list only evaluated directions.
    pub target_languages: Vec<String>,
    /// Offered directions published as a preview: measured clearly weaker and awaiting review.
    /// They stay available and apps label them; empty when every direction is final.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub preview_directions: Vec<TranslationDirection>,
}

/// One translation direction, e.g. `{"source": "en", "target": "as"}`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Hash)]
#[serde(deny_unknown_fields)]
pub struct TranslationDirection {
    pub source: String,
    pub target: String,
}

impl TranslationOptions {
    pub fn validate(&self) -> Result<(), ValidationError> {
        if self.format != CTRANSLATE2 {
            return Err(ValidationError::new("translation.format", format!("must be {CTRANSLATE2:?}")));
        }
        if self.preprocessing != INDICTRANS2 {
            return Err(ValidationError::new("translation.preprocessing", format!("must be {INDICTRANS2:?}")));
        }
        for (field, languages) in [("source_languages", &self.source_languages), ("target_languages", &self.target_languages)] {
            if languages.is_empty() || languages.len() > 50 {
                return Err(ValidationError::new(format!("translation.{field}"), "must list 1–50 languages"));
            }
            let mut seen = HashSet::new();
            for (i, tag) in languages.iter().enumerate() {
                let path = format!("translation.{field}[{i}]");
                crate::validate_language(tag, &path)?;
                if tag.contains('-') || !seen.insert(tag.as_str()) {
                    return Err(ValidationError::new(path, "must be a unique bare language subtag such as \"hi\""));
                }
                if indictrans2_tag(tag).is_none() {
                    return Err(ValidationError::new(path, "isn't a language this app's IndicTrans2 processing supports"));
                }
            }
        }
        let directions = self.directions();
        if directions.is_empty() {
            return Err(ValidationError::new("translation", "needs at least one direction between different languages"));
        }
        let mut seen = HashSet::new();
        for (i, preview) in self.preview_directions.iter().enumerate() {
            let path = format!("translation.preview_directions[{i}]");
            if !directions.iter().any(|(s, t)| *s == preview.source && *t == preview.target) {
                return Err(ValidationError::new(path, "must be a direction this pack offers (its source and target languages)"));
            }
            if !seen.insert(preview) {
                return Err(ValidationError::new(path, "is listed twice"));
            }
        }
        Ok(())
    }

    /// Offered (source, target) pairs.
    pub fn directions(&self) -> Vec<(String, String)> {
        let mut pairs = Vec::new();
        for s in &self.source_languages {
            for t in &self.target_languages {
                if s != t {
                    pairs.push((s.clone(), t.clone()));
                }
            }
        }
        pairs
    }
}

/// The start of a CTranslate2 `model.bin`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Ct2Header {
    pub binary_version: u32,
    pub spec: String,
}

/// Bytes [`parse_ct2_header`] needs.
pub const HEADER_BYTES: usize = 64;

/// Check the CTranslate2 binary version and that the model is an encoder-decoder Transformer.
/// This is a format check, not proof the variables load.
pub fn parse_ct2_header(bytes: &[u8]) -> Result<Ct2Header, ValidationError> {
    let bad = || ValidationError::new(MODEL_FILE, "is not a CTranslate2 Transformer model");
    if bytes.len() < 7 {
        return Err(bad());
    }
    let binary_version = u32::from_le_bytes(bytes[..4].try_into().expect("4 bytes"));
    if !CT2_BINARY_VERSIONS.contains(&binary_version) {
        return Err(ValidationError::new(MODEL_FILE, format!("has CTranslate2 binary version {binary_version}, which this app can't read")));
    }
    let length = u16::from_le_bytes([bytes[4], bytes[5]]) as usize;
    if length < 2 || bytes.len() < 6 + length || bytes[5 + length] != 0 {
        return Err(bad());
    }
    let spec = std::str::from_utf8(&bytes[6..5 + length]).map_err(|_| bad())?.to_string();
    if spec != "TransformerSpec" {
        return Err(ValidationError::new(MODEL_FILE, format!("is a {spec}, not a TransformerSpec translation model")));
    }
    Ok(Ct2Header { binary_version, spec })
}

/// Check `config.json`, the vocabularies and the language tags against the manifest.
pub fn check_model_metadata(
    options: &TranslationOptions,
    config: &[u8],
    source_vocabulary: &[u8],
    target_vocabulary: &[u8],
) -> Result<(), ValidationError> {
    let config: serde_json::Value =
        serde_json::from_slice(config).map_err(|e| ValidationError::new(CONFIG_FILE, format!("isn't JSON: {e}")))?;
    // IndicTrans2 appends </s> to the source and starts decoding from </s>.
    if config.get("add_source_eos") != Some(&serde_json::Value::Bool(true))
        || config.get("decoder_start_token").and_then(|v| v.as_str()) != Some("</s>")
    {
        return Err(ValidationError::new(CONFIG_FILE, "doesn't match IndicTrans2 (add_source_eos, decoder_start_token </s>)"));
    }
    let vocabulary = |bytes: &[u8], name: &str| -> Result<HashSet<String>, ValidationError> {
        let tokens: Vec<String> =
            serde_json::from_slice(bytes).map_err(|_| ValidationError::new(name, "must be a JSON array of tokens"))?;
        if tokens.len() < 4 || !tokens.iter().any(|t| t == "</s>") || !tokens.iter().any(|t| t == "<unk>") {
            return Err(ValidationError::new(name, "lacks the special tokens </s> and <unk>"));
        }
        Ok(tokens.into_iter().collect())
    };
    let source = vocabulary(source_vocabulary, SOURCE_VOCABULARY)?;
    vocabulary(target_vocabulary, TARGET_VOCABULARY)?;
    // Both language tags are source tokens in IndicTrans2.
    for language in options.source_languages.iter().chain(&options.target_languages) {
        let tag = indictrans2_tag(language).expect("validated");
        if !source.contains(tag) {
            return Err(ValidationError::new(SOURCE_VOCABULARY, format!("has no {tag} tag, so the model can't handle {language:?}")));
        }
    }
    Ok(())
}

/// Where an engine file lies inside the pack ZIP.
#[derive(Debug, Clone, Copy, Serialize, PartialEq, Eq)]
pub struct Region {
    pub offset: u64,
    pub size: u64,
}

/// A verified translation pack on disk.
#[derive(Debug, Clone, Serialize)]
pub struct TranslationPack {
    pub manifest: Manifest,
    pub header: Ct2Header,
    /// Regions of [`ENGINE_FILES`] inside the pack file.
    pub regions: BTreeMap<String, Region>,
    /// SHA-256 of the whole pack file, the registry's object identity.
    pub sha256: String,
    pub size: u64,
}

/// Stream-verify a translation pack without holding the model in memory. Refuses other kinds,
/// unlisted or compressed engine files, wrong sizes/hashes, non-Transformer models and
/// vocabularies without the offered languages' tags.
pub fn open_translation_pack<R: Read + Seek>(reader: R) -> Result<TranslationPack, ResourceError> {
    let (verified, mut zip) = verify_model_pack(reader, ResourceKind::Translation, MAX_TRANSLATION_PACK_BYTES, HEADER_BYTES)?;
    let options = verified.manifest.translation.clone().expect("validated");
    let mut regions = BTreeMap::new();
    for name in ENGINE_FILES {
        let entry = verified.entries.get(name).ok_or_else(|| ValidationError::new("files", format!("needs {name}")))?;
        let offset = entry.offset.ok_or_else(|| ValidationError::new(name, "must be stored uncompressed in the ZIP"))?;
        regions.insert(name.to_string(), Region { offset, size: entry.size });
    }
    let header = parse_ct2_header(&verified.entries[MODEL_FILE].head)?;
    let mut read = |name: &str| -> Result<Vec<u8>, ResourceError> {
        let entry = zip.by_name(name).map_err(archive)?;
        if entry.size() > MAX_METADATA_BYTES {
            return Err(ValidationError::new(name, "larger than 16 MiB").into());
        }
        let mut data = Vec::new();
        entry.take(MAX_METADATA_BYTES).read_to_end(&mut data).map_err(archive)?;
        Ok(data)
    };
    let (config, source, target) = (read(CONFIG_FILE)?, read(SOURCE_VOCABULARY)?, read(TARGET_VOCABULARY)?);
    check_model_metadata(&options, &config, &source, &target)?;
    Ok(TranslationPack { manifest: verified.manifest, header, regions, sha256: verified.sha256, size: verified.size })
}
