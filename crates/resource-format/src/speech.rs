//! `speech_to_text` packs: an upstream whisper.cpp GGML model (`model.bin`) plus the manifest.
//!
//! Models are far larger than typing packs, so platforms never load them into the typing
//! engine. [`open_speech_pack`] streams a pack file from disk: it checks the manifest, every
//! listed file's size and SHA-256 and the GGML header, and reports where the model bytes
//! are inside the ZIP so the native decoder reads them in place, without a second copy.
//! The model entry must be STORED (uncompressed) for that reason.

use std::collections::HashSet;
use std::io::{Read, Seek};

use serde::{Deserialize, Serialize};

use crate::model_pack::verify_model_pack;
use crate::{Manifest, ResourceError, ResourceKind, ValidationError};

/// The only payload file of a speech pack, apart from optional licence/notice files.
pub const MODEL_FILE: &str = "model.bin";
/// The only supported model format: whisper.cpp's GGML file (`ggml-*.bin`).
pub const WHISPER_GGML: &str = "whisper.cpp-ggml";
/// Largest speech pack file (and total uncompressed size) a platform accepts.
pub const MAX_SPEECH_PACK_BYTES: u64 = 192 * 1024 * 1024;
/// Whisper's multilingual vocabulary has 51865 tokens (large-v3: 51866); English-only 51864.
const MULTILINGUAL_VOCAB: i32 = 51865;

/// Manifest section of `speech_to_text` packs.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct SpeechOptions {
    /// Model file format; `whisper.cpp-ggml`.
    pub format: String,
    /// BCP 47 languages the model is offered for, in display order. The author's claim, so
    /// keep it to languages that were actually evaluated.
    pub languages: Vec<String>,
}

impl SpeechOptions {
    pub fn validate(&self) -> Result<(), ValidationError> {
        if self.format != WHISPER_GGML {
            return Err(ValidationError::new("speech_to_text.format", format!("must be {WHISPER_GGML:?}")));
        }
        if self.languages.is_empty() || self.languages.len() > 100 {
            return Err(ValidationError::new("speech_to_text.languages", "must list 1–100 languages"));
        }
        let mut seen = HashSet::new();
        for (i, tag) in self.languages.iter().enumerate() {
            let path = format!("speech_to_text.languages[{i}]");
            crate::validate_language(tag, &path)?;
            // whisper.cpp selects languages by ISO 639-1/-3 code; regions/scripts don't apply.
            if tag.contains('-') || !seen.insert(tag.as_str()) {
                return Err(ValidationError::new(path, "must be a unique bare language subtag such as \"hi\""));
            }
        }
        Ok(())
    }
}

/// The hyper-parameters at the start of a whisper.cpp GGML file.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
pub struct WhisperHeader {
    pub n_vocab: i32,
    pub n_audio_layer: i32,
    pub n_text_layer: i32,
    pub n_mels: i32,
    /// GGML tensor type code (`ftype % 1000`): 0 f32, 1 f16, 2 q4_0, 3 q4_1, 6 q5_0, 7 q5_1, 8 q8_0.
    pub ftype: i32,
    pub multilingual: bool,
}

/// Bytes [`parse_whisper_header`] needs.
pub const HEADER_BYTES: usize = 48;

/// Check the GGML magic and hyper-parameters of a whisper.cpp model, and that an English-only
/// model isn't offered for other languages. This is a format check, not proof the tensors load.
pub fn parse_whisper_header(bytes: &[u8], options: &SpeechOptions) -> Result<WhisperHeader, ValidationError> {
    let path = MODEL_FILE;
    if bytes.len() < HEADER_BYTES || bytes[..4] != 0x6767_6d6cu32.to_le_bytes() {
        return Err(ValidationError::new(path, "is not a whisper.cpp GGML model (bad magic)"));
    }
    let int = |i: usize| i32::from_le_bytes(bytes[4 + i * 4..8 + i * 4].try_into().expect("4 bytes"));
    let (n_vocab, n_audio_ctx, n_audio_state, n_audio_head, n_audio_layer) = (int(0), int(1), int(2), int(3), int(4));
    let (n_text_ctx, n_text_state, n_text_head, n_text_layer, n_mels, ftype) = (int(5), int(6), int(7), int(8), int(9), int(10));
    let plausible = (51864..=51866).contains(&n_vocab)
        && n_audio_ctx == 1500
        && n_text_ctx == 448
        && (1..=64).contains(&n_audio_layer)
        && (1..=64).contains(&n_text_layer)
        && (1..=64).contains(&n_audio_head)
        && (1..=64).contains(&n_text_head)
        && (64..=4096).contains(&n_audio_state)
        && (64..=4096).contains(&n_text_state)
        && matches!(n_mels, 80 | 128)
        && matches!(ftype.rem_euclid(1000), 0 | 1 | 2 | 3 | 6 | 7 | 8);
    if !plausible {
        return Err(ValidationError::new(path, "has whisper hyper-parameters this app can't run"));
    }
    let multilingual = n_vocab >= MULTILINGUAL_VOCAB;
    if !multilingual && options.languages.iter().any(|l| l != "en") {
        return Err(ValidationError::new("speech_to_text.languages", "an English-only model can only list \"en\""));
    }
    Ok(WhisperHeader { n_vocab, n_audio_layer, n_text_layer, n_mels, ftype: ftype.rem_euclid(1000), multilingual })
}

/// A verified speech pack on disk: where its model lies inside the ZIP.
#[derive(Debug, Clone, Serialize)]
pub struct SpeechPack {
    pub manifest: Manifest,
    pub header: WhisperHeader,
    /// Offset of the stored `model.bin` bytes from the start of the pack file.
    pub model_offset: u64,
    pub model_size: u64,
    /// SHA-256 of the whole pack file, the registry's object identity.
    pub sha256: String,
    pub size: u64,
}

/// Stream-verify a speech pack without holding the model in memory. Refuses other kinds,
/// unlisted or compressed model entries, wrong sizes/hashes and invalid GGML headers.
pub fn open_speech_pack<R: Read + Seek>(reader: R) -> Result<SpeechPack, ResourceError> {
    let (verified, _) = verify_model_pack(reader, ResourceKind::SpeechToText, MAX_SPEECH_PACK_BYTES, HEADER_BYTES)?;
    let options = verified.manifest.speech_to_text.clone().expect("validated");
    let model = verified.entries.get(MODEL_FILE).ok_or_else(|| ValidationError::new("files", "needs model.bin"))?;
    let model_offset =
        model.offset.ok_or_else(|| ValidationError::new(MODEL_FILE, "must be stored uncompressed in the ZIP"))?;
    let header = parse_whisper_header(&model.head, &options)?;
    let model_size = model.size;
    Ok(SpeechPack { manifest: verified.manifest, header, model_offset, model_size, sha256: verified.sha256, size: verified.size })
}
