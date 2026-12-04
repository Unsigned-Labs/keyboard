//! Personal dictionary, predictions, corrections, spell-check, and next-word JNI exports.

use std::collections::BTreeMap;

use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use serde_json::json;
use transliterator::dictionary::word_lookup_key;
use transliterator::format::Payload;
use transliterator::{CandidateKind, CandidateModel, Dictionary, PackStore};

use crate::jni_helpers::{java_string, jni_catch, optional_string, string, string_array};
use crate::{read_state, write_state};

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_latinCorrection(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let typed = string(env, &typed);
        let word = read_state().engine.store().latin_correction(&id, &typed);
        optional_string(env, word)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_phoneticCorrection(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let typed = string(env, &typed);
        let word = read_state().engine.store().phonetic_correction(&id, &typed);
        optional_string(env, word)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_nextWords(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    previous: JString,
    learned: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let previous = string(env, &previous);
        let raw = string(env, &learned);
        let learned: Vec<(String, u32)> = serde_json::from_str(&raw).unwrap_or_default();
        let words = read_state().engine.store().next_words(
            &id,
            &previous,
            &learned,
            limit.clamp(0, 32) as usize,
        );
        let json = serde_json::to_string(&words).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_isBlockedWord(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    word: JString,
    offensive: jboolean,
) -> jboolean {
    jni_catch(&mut env, 0, |env| {
        let id = string(env, &id);
        let word = string(env, &word);
        read_state()
            .engine
            .store()
            .blocked_word(&id, &word, offensive != 0)
            .into()
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_preferAdjacentLetter(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    prefix: JString,
    primary: jint,
    alternate: jint,
) -> jboolean {
    jni_catch(&mut env, 0, |env| {
        let id = string(env, &id);
        let prefix = string(env, &prefix);
        let (Some(primary), Some(alternate)) =
            (char::from_u32(primary as u32), char::from_u32(alternate as u32))
        else {
            return 0;
        };
        read_state()
            .engine
            .store()
            .prefer_adjacent_letter(&id, &prefix, primary, alternate)
            .into()
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_latinPredictions(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let typed = string(env, &typed);
        let words = read_state()
            .engine
            .store()
            .latin_predictions(&id, &typed, limit.clamp(0, 32) as usize);
        let json = serde_json::to_string(&words).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_acceptsLatinComposition(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    composing: jboolean,
) -> jboolean {
    jni_catch(&mut env, 0, |env| {
        transliterator::latin::accepts_composition(&string(env, &text), composing != 0).into()
    })
}

/// The suggestion strip for a Latin input method: typed text, completions, corrections.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_latinCompose(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let typed = string(env, &typed);
        let words = read_state()
            .engine
            .store()
            .latin_compose(&id, &typed, limit.clamp(0, 32) as usize);
        let json = serde_json::to_string(&words).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
}

/// System spell checker: {"status": "neutral"|"in_dictionary"|"typo", "suggestions": [...]}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_spell(
    mut env: JNIEnv,
    _class: JClass,
    locale: JString,
    text: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let locale = string(env, &locale);
        let text = string(env, &text);
        let result = read_state()
            .engine
            .store()
            .spell(&locale, &text, limit.clamp(0, 8) as usize);
        let json = serde_json::to_string(&result)
            .unwrap_or_else(|_| "{\"status\":\"neutral\",\"suggestions\":[]}".into());
        java_string(env, json)
    })
}

// Reuse the engine's loose-reading and prefix matching, without adding personal words to
// PackStore or displacing the first (automatically committed) normal candidate.
pub(crate) struct PersonalCandidates {
    pub(crate) scheme: String,
    model: CandidateModel,
    dictionary: Dictionary,
    original_spellings: BTreeMap<String, String>,
    apostrophe: bool,
}

impl PersonalCandidates {
    pub(crate) fn new(store: &PackStore, scheme: String, words: Vec<String>) -> Option<Self> {
        let pack = store.get(&scheme)?;
        let Payload::Transliteration(schema) = &pack.payload else {
            return None;
        };
        let apostrophe = schema
            .vowel_marks
            .get("'")
            .is_some_and(|inputs| inputs.iter().any(|s| s == "'"));
        // Where the scheme types ' inside words, ’ and ʼ there are the same letter.
        let canonical = pack
            .manifest
            .script
            .as_deref()
            .filter(|_| apostrophe)
            .and_then(transliterator::unicode::script_from_code);
        let mut original_spellings = BTreeMap::new();
        for word in words {
            original_spellings
                .entry(word_lookup_key(canonical, &word))
                .or_insert(word);
        }
        Some(Self {
            scheme,
            model: CandidateModel::new(schema),
            dictionary: Dictionary::from_words(
                original_spellings.keys().map(|word| (word.clone(), 1)),
            ),
            original_spellings,
            apostrophe,
        })
    }

    pub(crate) fn find(&self, store: &PackStore, input: &str, limit: usize) -> Vec<String> {
        let unquoted = if self.apostrophe {
            input.trim_start_matches('\'')
        } else {
            input
        };
        let core = if self.apostrophe {
            unquoted.trim_end_matches('\'')
        } else {
            input
        };
        if core.is_empty() {
            return vec![];
        }
        let exact = store.transliterate(&self.scheme, core);
        let lead = &input[..input.len() - unquoted.len()];
        let trail = &unquoted[core.len()..];
        self.model
            .candidates(
                core,
                &exact,
                Some(&self.dictionary),
                limit.saturating_add(2),
            )
            .into_iter()
            .filter(|candidate| candidate.kind != CandidateKind::Latin)
            .filter_map(|candidate| self.original_spellings.get(&candidate.text))
            .take(limit)
            .map(|word| format!("{lead}{word}{trail}"))
            .collect()
    }
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_setPersonalWords(
    mut env: JNIEnv,
    _class: JClass,
    scheme: JString,
    words: JObjectArray,
) {
    jni_catch(&mut env, (), |env| {
        let scheme = string(env, &scheme);
        let entries = string_array(env, &words);
        let mut state = write_state();
        state.personal = if entries.is_empty() {
            None
        } else {
            PersonalCandidates::new(state.engine.store(), scheme, entries)
        };
    });
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_personalCandidates(
    mut env: JNIEnv,
    _class: JClass,
    scheme: JString,
    input: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let scheme = string(env, &scheme);
        let input = string(env, &input);
        let matches = {
            let state = read_state();
            state
                .personal
                .as_ref()
                .filter(|personal| personal.scheme == scheme)
                .map(|personal| personal.find(state.engine.store(), &input, limit.max(0) as usize))
                .unwrap_or_default()
        };
        java_string(env, json!(matches).to_string())
    })
}

#[cfg(test)]
mod fixture_tests {
    use super::*;
    use transliterator::format::container::write_zip;
    use transliterator::format::{Manifest, MANIFEST};

    /// A committed synthetic fixture pack (fixtures/packs; not language data).
    fn fixture(id: &str) -> Vec<u8> {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../fixtures/packs")
            .join(id);
        let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap();
        let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
        let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
        for file in &manifest.files {
            files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
        }
        write_zip(&files).unwrap()
    }

    #[test]
    fn personal_words_complete_from_phonetic_input() {
        let mut store = PackStore::new();
        store
            .load(&fixture("org.example.transliteration.toy"))
            .unwrap();
        let scheme = "org.example.transliteration.toy".to_string();
        let personal =
            PersonalCandidates::new(&store, scheme, vec!["कमन".into(), "नोक".into()]).unwrap();
        assert_eq!(personal.find(&store, "kam", 8), ["कमन"]);
        assert_eq!(personal.find(&store, "nok", 8), ["नोक"]);
        assert!(personal.find(&store, "dit", 8).is_empty());
    }
}

/// Personal-word matching pinned to the real Assamese scheme (`--features pack-sources`).
#[cfg(all(test, feature = "pack-sources"))]
mod tests {
    use super::*;
    use transliterator::format::container::write_zip;
    use transliterator::format::{Manifest, MANIFEST};

    fn pack(id: &str) -> Vec<u8> {
        let dir = transliterator::format::sources::default_packs()
            .unwrap_or_else(|e| panic!("{e}"))
            .join(id);
        let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap();
        let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
        let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
        for file in &manifest.files {
            files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
        }
        write_zip(&files).unwrap()
    }

    fn assamese() -> PackStore {
        let mut store = PackStore::new();
        store.load(&pack("in.unsigned.transliteration.as")).unwrap();
        store
    }

    #[test]
    fn assamese_personal_words_with_curly_apostrophes_match_ascii_phonetic_input() {
        let store = assamese();
        let personal = PersonalCandidates::new(
            &store,
            "in.unsigned.transliteration.as".into(),
            vec!["নহ’লে".into()],
        )
        .unwrap();
        assert_eq!(personal.find(&store, "noh'le", 8), ["নহ’লে"]);
        assert_eq!(personal.find(&store, "noh'l", 8), ["নহ’লে"]);
    }

    #[test]
    fn phonetic_personal_words_use_loose_readings_and_completions() {
        let store = assamese();
        let scheme = "in.unsigned.transliteration.as".to_string();
        let personal = PersonalCandidates::new(
            &store,
            scheme.clone(),
            vec!["নদী".into(), "কথাবোৰ".into()],
        )
        .unwrap();
        assert_ne!(store.transliterate(&scheme, "nodi"), "নদী");
        assert_eq!(personal.find(&store, "nodi", 8), ["নদী"]);
        assert_eq!(personal.find(&store, "kotha", 8), ["কথাবোৰ"]);
        assert_eq!(personal.find(&store, "'nodi'", 8), ["'নদী'"]);
    }
}
