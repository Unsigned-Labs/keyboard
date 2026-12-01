//! JNI bindings for `in.unsigned.keyboard.Engine`.
//!
//! One core [`transliterator::Engine`] per process (the keyboard service and the settings screen
//! share it): the app hands it the bundled pack ZIPs from assets, the imported ZIPs and state.json
//! from its files, and saves what it returns. Every rule about packs lives in the core.

use std::collections::BTreeMap;
use std::sync::{Mutex, MutexGuard, OnceLock};

use jni::objects::{JByteArray, JClass, JIntArray, JObjectArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};
use transliterator::clipboard::ClipboardHistory;
use transliterator::dictionary::word_lookup_key;
use transliterator::format::Payload;
use transliterator::text::{self, CapsMode};
use transliterator::{CandidateKind, CandidateModel, Dictionary, Engine, PackStore};
use unicode_segmentation::GraphemeCursor;


/// Return UTF-16 units for InputConnection, or -1 if more left context is needed.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_backspaceLength(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
    complete: jboolean,
) -> jint {
    let text = string(&mut env, &before);
    backspace_utf16_len(&text, complete != 0)
}

fn backspace_utf16_len(text: &str, complete: bool) -> i32 {
    if text.is_empty() {
        return 0;
    }
    // Offset the chunk by one imaginary byte if the real prefix is unknown.
    // GraphemeCursor then refuses boundaries it cannot prove from this suffix.
    let start = usize::from(!complete);
    let end = text.len() + start;
    match GraphemeCursor::new(end, end, true).prev_boundary(text, start) {
        Ok(Some(boundary)) => text[boundary - start..].encode_utf16().count() as jint,
        _ => -1,
    }
}

#[cfg(test)]
mod backspace_tests {
    use super::backspace_utf16_len;

    #[test]
    fn removes_one_extended_grapheme_in_utf16_units() {
        for cluster in ["👍🏽", "👩‍💻", "🇮🇳", "1️⃣", "e\u{301}", "ক্ষা", "क्ष", "क्‍ष"]
        {
            let text = format!("x{cluster}");
            assert_eq!(
                backspace_utf16_len(&text, true),
                cluster.encode_utf16().count() as i32
            );
        }
        assert_eq!(backspace_utf16_len("", true), 0);
    }

    #[test]
    fn requests_more_context_only_when_the_boundary_is_uncertain() {
        assert_eq!(backspace_utf16_len("x👍🏽", false), 4);
        assert_eq!(backspace_utf16_len("👍🏽", false), -1);
        assert_eq!(backspace_utf16_len("🇮🇮🇮", false), -1);
        assert_eq!(backspace_utf16_len("x🇮🇮🇮", true), 2);
        assert_eq!(backspace_utf16_len("x🇮🇮", true), 4);
    }
}

fn string_array(env: &mut JNIEnv, array: &JObjectArray) -> Vec<String> {
    let count = env.get_array_length(array).unwrap_or(0);
    let mut items = Vec::with_capacity(count as usize);
    for index in 0..count {
        let Ok(item) = env.get_object_array_element(array, index) else {
            break;
        };
        let item = JString::from(item);
        items.push(string(env, &item));
        let _ = env.delete_local_ref(item);
    }
    items
}

fn utf16_len(text: &str) -> jint {
    text.encode_utf16().count() as jint
}

fn caps_mode(mode: jint) -> CapsMode {
    match mode {
        1 => CapsMode::Characters,
        2 => CapsMode::Words,
        3 => CapsMode::Sentences,
        _ => CapsMode::None,
    }
}

/// Mode: 0 none, 1 characters, 2 words, 3 sentences.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_autoCapitalize(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
    mode: jint,
) -> jboolean {
    let before = string(&mut env, &before);
    text::auto_capitalize(&before, caps_mode(mode)).into()
}

/// `{"length": <UTF-16 units to replace>, "text": <replacement>}`, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_capitalizedWord(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
    complete: jboolean,
    words: JObjectArray,
) -> jstring {
    let before = string(&mut env, &before);
    let words = string_array(&mut env, &words);
    match text::capitalized_word(&before, complete != 0, &words) {
        Some((start, fixed)) => java_string(
            &mut env,
            json!({"length": utf16_len(&before[start..]), "text": fixed}).to_string(),
        ),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_doubleSpaceFullStop(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
) -> jboolean {
    let before = string(&mut env, &before);
    text::double_space_full_stop(&before).into()
}

/// The input method's `autospace_after` punctuation, or Unicode Terminal_Punctuation.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_autospaceAfterPunctuation(
    mut env: JNIEnv,
    _class: JClass,
    input_method_id: JString,
    before: JString,
    next: JString,
) -> jboolean {
    let id = string(&mut env, &input_method_id);
    let before = string(&mut env, &before);
    let next = string(&mut env, &next);
    let state = state();
    let marks = match state.engine.store().get(&id).map(|p| &p.payload) {
        Some(Payload::InputMethod(method)) => method.autospace_after.clone(),
        _ => None,
    };
    drop(state);
    text::autospace_after_punctuation(&before, &next, marks.as_deref()).into()
}

/// UTF-16 lengths from the starts of up to `limit` word deletions to the end of `before`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_wordDeleteLengths<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass,
    before: JString,
    limit: jint,
) -> JIntArray<'local> {
    let before = string(&mut env, &before);
    let lengths: Vec<jint> = text::previous_word_starts(&before, limit.max(0) as usize)
        .into_iter()
        .map(|start| utf16_len(&before[start..]))
        .collect();
    let Ok(array) = env.new_int_array(lengths.len() as jint) else {
        return JIntArray::default();
    };
    let _ = env.set_int_array_region(&array, 0, &lengths);
    array
}

/// UTF-16 units of `count` grapheme clusters at the start of `text` (`forward`) or at its end.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_graphemeLength(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    forward: jboolean,
    count: jint,
) -> jint {
    let text = string(&mut env, &text);
    let forward = forward != 0;
    let bytes = text::grapheme_steps(&text, forward, count.max(0) as usize);
    utf16_len(if forward { &text[..bytes] } else { &text[text.len() - bytes..] })
}


#[derive(Default)]
struct EngineState {
    engine: Engine,
    personal: Option<PersonalCandidates>,
}

fn state() -> MutexGuard<'static, EngineState> {
    static STATE: OnceLock<Mutex<EngineState>> = OnceLock::new();
    STATE
        .get_or_init(|| Mutex::new(EngineState { engine: Engine::new(), personal: None }))
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn string(env: &mut JNIEnv, value: &JString) -> String {
    env.get_string(value).map(Into::into).unwrap_or_default()
}

fn java_string(env: &mut JNIEnv, value: impl AsRef<str>) -> jstring {
    env.new_string(value.as_ref())
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn optional_string(env: &mut JNIEnv, value: Option<impl AsRef<str>>) -> jstring {
    value.map_or(std::ptr::null_mut(), |v| java_string(env, v))
}

/// The value, or an IllegalArgumentException with the core's message.
fn result_string(env: &mut JNIEnv, result: Result<String, String>) -> jstring {
    match result {
        Ok(value) => java_string(env, value),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

fn result_unit(env: &mut JNIEnv, result: Result<(), String>) {
    if let Err(error) = result {
        let _ = env.throw_new("java/lang/IllegalArgumentException", error);
    }
}

fn bytes(env: &mut JNIEnv, array: &JByteArray) -> Vec<u8> {
    env.convert_byte_array(array).unwrap_or_default()
}

/// Validate a backup's complete imported set without changing the live engine.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_validateRestore(
    mut env: JNIEnv, _class: JClass, packs: JObjectArray, json: JString,
) -> jstring {
    let mut imports = Vec::new();
    let count = env.get_array_length(&packs).unwrap_or(0);
    if count > 128 { return result_string(&mut env, Err("too many imported packs".into())); }
    for i in 0..count {
        let Ok(item) = env.get_object_array_element(&packs, i) else { return std::ptr::null_mut(); };
        let item = JByteArray::from(item);
        imports.push(bytes(&mut env, &item));
        let _ = env.delete_local_ref(item);
    }
    let json = string(&mut env, &json);
    let result = state().engine.manager.validate_restore(imports, &json)
        .map(|infos| serde_json::to_string(&infos).expect("pack info serializes"));
    result_string(&mut env, result)
}

/// Forget every pack (before loading them again).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_reset(_env: JNIEnv, _class: JClass) {
    let mut state = state();
    state.engine = Engine::new();
    state.personal = None;
}

/// Add a pack the APK ships (call rebuild after adding). Returns its info as JSON.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_addBundled(
    mut env: JNIEnv,
    _class: JClass,
    pack: JByteArray,
    removable: jboolean,
) -> jstring {
    let pack = bytes(&mut env, &pack);
    let result = state().engine.add_bundled(pack, removable != 0);
    result_string(&mut env, result)
}

/// Add a pack the user imported earlier. Damaged files are refused (and can be skipped).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_addImported(
    mut env: JNIEnv,
    _class: JClass,
    pack: JByteArray,
) -> jstring {
    let pack = bytes(&mut env, &pack);
    let result = state().engine.add_imported(pack);
    result_string(&mut env, result)
}

/// The saved state.json ("" for none).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_setState(mut env: JNIEnv, _class: JClass, json: JString) {
    let json = string(&mut env, &json);
    let result = state().engine.set_state(&json);
    result_unit(&mut env, result)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_state(mut env: JNIEnv, _class: JClass) -> jstring {
    let json = state().engine.state();
    java_string(&mut env, json)
}

/// Load the packs in use again.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_rebuild(_env: JNIEnv, _class: JClass) {
    let mut state = state();
    state.engine.rebuild();
    state.personal = None;
}

/// Every pack: info plus origin, removable, disabled, removed, active, problem.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_listPacks(mut env: JNIEnv, _class: JClass) -> jstring {
    let list = state().engine.list();
    java_string(&mut env, list)
}

/// Packs in use that need `id`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_dependents(mut env: JNIEnv, _class: JClass, id: JString) -> jstring {
    let id = string(&mut env, &id);
    let list = state().engine.dependents(&id);
    java_string(&mut env, list)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_setDisabled(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    disabled: jboolean,
) {
    let id = string(&mut env, &id);
    let result = {
        let mut state = state();
        state.personal = None;
        state.engine.set_disabled(&id, disabled != 0)
    };
    result_unit(&mut env, result)
}

/// Returns "imported" (delete its file) or "bundled" (hidden until restored).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_removePack(mut env: JNIEnv, _class: JClass, id: JString) -> jstring {
    let id = string(&mut env, &id);
    let result = {
        let mut state = state();
        state.personal = None;
        state.engine.remove(&id)
    };
    result_string(&mut env, result)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_restorePack(mut env: JNIEnv, _class: JClass, id: JString) {
    let id = string(&mut env, &id);
    let result = state().engine.restore(&id);
    result_unit(&mut env, result)
}

/// What importing a file would do: {"packs":[{info…, status, replaces}], "needs_confirmation"}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_planImport(mut env: JNIEnv, _class: JClass, file: JByteArray) -> jstring {
    let file = bytes(&mut env, &file);
    let result = state().engine.plan_import(&file);
    result_string(&mut env, result)
}

/// Import a file; returns the ids (JSON array) whose bytes the app must save.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_importPacks(
    mut env: JNIEnv,
    _class: JClass,
    file: JByteArray,
    confirmed: jboolean,
) -> jstring {
    let file = bytes(&mut env, &file);
    let result = {
        let mut state = state();
        state.personal = None;
        state.engine.import(&file, confirmed != 0)
    };
    result_string(&mut env, result)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_importedBytes(mut env: JNIEnv, _class: JClass, id: JString) -> jbyteArray {
    let id = string(&mut env, &id);
    let Some(data) = state().engine.imported_bytes(&id) else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&data).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Stream-verify a speech model pack file on disk (sizes, SHA-256s, GGML header) without
/// loading it or touching the typing engine. Returns its manifest and the stored model region.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_speechPack(mut env: JNIEnv, _class: JClass, path: JString) -> jstring {
    let path = string(&mut env, &path);
    let result = std::fs::File::open(&path)
        .map_err(|e| format!("voice model file: {e}"))
        .and_then(|file| transliterator::format::speech::open_speech_pack(std::io::BufReader::new(file)).map_err(|e| e.to_string()))
        .map(|pack| {
            let speech = pack.manifest.speech_to_text.as_ref().expect("validated");
            json!({
                "id": pack.manifest.id, "version": pack.manifest.version, "name": pack.manifest.name,
                "license": pack.manifest.license, "attribution": pack.manifest.attribution,
                "languages": speech.languages, "format": speech.format,
                "multilingual": pack.header.multilingual, "ftype": pack.header.ftype,
                "model_offset": pack.model_offset, "model_size": pack.model_size,
                "sha256": pack.sha256, "size": pack.size,
            })
            .to_string()
        });
    result_string(&mut env, result)
}

/// Stream-verify a translation model pack file on disk (sizes, SHA-256s, CTranslate2 header,
/// vocabulary tags) without loading it. Returns its manifest, directions and the stored
/// region of every engine file.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_translationPack(mut env: JNIEnv, _class: JClass, path: JString) -> jstring {
    let path = string(&mut env, &path);
    let result = std::fs::File::open(&path)
        .map_err(|e| format!("translation model file: {e}"))
        .and_then(|file| {
            transliterator::format::translation::open_translation_pack(std::io::BufReader::new(file)).map_err(|e| e.to_string())
        })
        .map(|pack| {
            let options = pack.manifest.translation.as_ref().expect("validated");
            let regions: serde_json::Map<String, serde_json::Value> =
                pack.regions.iter().map(|(name, r)| (name.clone(), json!([r.offset, r.size]))).collect();
            json!({
                "id": pack.manifest.id, "version": pack.manifest.version, "name": pack.manifest.name,
                "license": pack.manifest.license, "attribution": pack.manifest.attribution,
                "format": options.format, "preprocessing": options.preprocessing,
                "source_languages": options.source_languages, "target_languages": options.target_languages,
                "regions": regions, "sha256": pack.sha256, "size": pack.size,
            })
            .to_string()
        });
    result_string(&mut env, result)
}

/// IndicTrans2 input for `text`: JSON {source_tag, target_tag, target, segments:[{source,…}]}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_translationPrepare(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    source: JString,
    target: JString,
) -> jstring {
    let (text, source, target) = (string(&mut env, &text), string(&mut env, &source), string(&mut env, &target));
    let result = transliterator::translation::prepare(&text, &source, &target)
        .map_err(|e| e.to_string())
        .and_then(|prepared| serde_json::to_string(&prepared).map_err(|e| e.to_string()));
    result_string(&mut env, result)
}

/// Text from raw engine outputs (one per segment of `prepared`).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_translationFinish(
    mut env: JNIEnv,
    _class: JClass,
    prepared: JString,
    outputs: JObjectArray,
) -> jstring {
    let prepared = string(&mut env, &prepared);
    let mut raw = Vec::new();
    let count = env.get_array_length(&outputs).unwrap_or(0);
    for i in 0..count {
        let item = env.get_object_array_element(&outputs, i).map(JString::from);
        match item {
            Ok(item) => raw.push(string(&mut env, &item)),
            Err(e) => return result_string(&mut env, Err(e.to_string())),
        }
    }
    let result = serde_json::from_str::<transliterator::translation::Prepared>(&prepared)
        .map_err(|e| e.to_string())
        .and_then(|prepared| transliterator::translation::finish(&prepared, &raw).map_err(|e| e.to_string()));
    result_string(&mut env, result)
}

/// A pack in use as JSON (info plus its projection), or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_packJson(mut env: JNIEnv, _class: JClass, id: JString) -> jstring {
    let id = string(&mut env, &id);
    let json = state().engine.pack_json(&id);
    optional_string(&mut env, json)
}

/// An input method in use: {"id","language","script","input_method":{…}}, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inputMethodJson(mut env: JNIEnv, _class: JClass, id: JString) -> jstring {
    let id = string(&mut env, &id);
    let json = state().engine.store().input_method_json(&id).map(|v| v.to_string());
    optional_string(&mut env, json)
}

/// The layout projection with CLDR digits, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_directEdit(
    mut env: JNIEnv, _class: JClass, id: JString, before: JString, context: JString, input: JString, backspace: jboolean,
) -> jstring {
    let id = string(&mut env, &id);
    let before = string(&mut env, &before);
    let context = string(&mut env, &context);
    let input = string(&mut env, &input);
    let result = state().engine.direct_edit(&id, &before, &context, &input, backspace != 0);
    match result {
        Ok(json) => java_string(&mut env, &json),
        Err(message) => { let _ = env.throw_new("java/lang/IllegalArgumentException", message); std::ptr::null_mut() }
    }
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_gesture(mut env: JNIEnv, _class: JClass, id: JString, request: JString) -> jstring {
    let id = string(&mut env, &id);
    let request = string(&mut env, &request);
    match state().engine.gesture(&id, &request) {
        Ok(json) => java_string(&mut env, &json),
        Err(message) => { let _ = env.throw_new("java/lang/IllegalArgumentException", message); std::ptr::null_mut() }
    }
}

/// The layout projection with CLDR digits, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_layout(mut env: JNIEnv, _class: JClass, id: JString) -> jstring {
    let id = string(&mut env, &id);
    let json = state().engine.layout(&id);
    optional_string(&mut env, json)
}

/// The layout pack for a role (symbols, numeric, numeric_signed, decimal, decimal_signed, tel,
/// email, url, password), or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_layoutForRole(mut env: JNIEnv, _class: JClass, role: JString) -> jstring {
    let role = string(&mut env, &role);
    let id = state().engine.layout_for_role(&role);
    optional_string(&mut env, id)
}

/// Theme tokens for "light" or "dark": {"colors":{token: ARGB}, "dimensions":{…}}, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_theme(mut env: JNIEnv, _class: JClass, appearance: JString) -> jstring {
    let appearance = string(&mut env, &appearance);
    let json = state().engine.theme(&appearance);
    optional_string(&mut env, json)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_transliterate(
    mut env: JNIEnv,
    _class: JClass,
    transliteration_id: JString,
    input: JString,
) -> jstring {
    let id = string(&mut env, &transliteration_id);
    let input = string(&mut env, &input);
    let output = state().engine.store().transliterate(&id, &input);
    java_string(&mut env, output)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inputAlphabet(
    mut env: JNIEnv,
    _class: JClass,
    transliteration_id: JString,
) -> jstring {
    let id = string(&mut env, &transliteration_id);
    let alphabet = state().engine.store().input_alphabet(&id);
    java_string(&mut env, alphabet)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_latinCorrection(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
) -> jstring {
    let id = string(&mut env, &id);
    let typed = string(&mut env, &typed);
    let word = state().engine.store().latin_correction(&id, &typed);
    optional_string(&mut env, word)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_phoneticCorrection(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
) -> jstring {
    let id = string(&mut env, &id);
    let typed = string(&mut env, &typed);
    let word = state().engine.store().phonetic_correction(&id, &typed);
    optional_string(&mut env, word)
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
    let id = string(&mut env, &id);
    let previous = string(&mut env, &previous);
    let raw = string(&mut env, &learned);
    let learned: Vec<(String, u32)> = serde_json::from_str(&raw).unwrap_or_default();
    let words = state().engine.store().next_words(&id, &previous, &learned, limit.clamp(0, 32) as usize);
    java_string(&mut env, serde_json::to_string(&words).unwrap())
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_isBlockedWord(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    word: JString,
    offensive: jboolean,
) -> jboolean {
    let id = string(&mut env, &id);
    let word = string(&mut env, &word);
    state().engine.store().blocked_word(&id, &word, offensive != 0).into()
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
    let id = string(&mut env, &id);
    let prefix = string(&mut env, &prefix);
    let (Some(primary), Some(alternate)) = (char::from_u32(primary as u32), char::from_u32(alternate as u32)) else {
        return 0;
    };
    state().engine.store().prefer_adjacent_letter(&id, &prefix, primary, alternate).into()
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_latinPredictions(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    typed: JString,
    limit: jint,
) -> jstring {
    let id = string(&mut env, &id);
    let typed = string(&mut env, &typed);
    let words = state().engine.store().latin_predictions(&id, &typed, limit.clamp(0, 32) as usize);
    java_string(&mut env, serde_json::to_string(&words).unwrap())
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_acceptsLatinComposition(
    mut env: JNIEnv, _class: JClass, text: JString, composing: jboolean,
) -> jboolean {
    transliterator::latin::accepts_composition(&string(&mut env, &text), composing != 0).into()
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
    let id = string(&mut env, &id);
    let typed = string(&mut env, &typed);
    let words = state().engine.store().latin_compose(&id, &typed, limit.clamp(0, 32) as usize);
    java_string(&mut env, serde_json::to_string(&words).unwrap())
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
    let locale = string(&mut env, &locale);
    let text = string(&mut env, &text);
    let result = state().engine.store().spell(&locale, &text, limit.clamp(0, 8) as usize);
    java_string(&mut env, serde_json::to_string(&result).unwrap())
}

/// Ranked candidates for an input method's composing text, as a JSON array of {text, kind}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_candidates(
    mut env: JNIEnv,
    _class: JClass,
    input_method_id: JString,
    input: JString,
    limit: jint,
) -> jstring {
    let id = string(&mut env, &input_method_id);
    let input = string(&mut env, &input);
    let json = state().engine.candidates(&id, &input, limit.max(1) as usize);
    java_string(&mut env, json)
}

// Reuse the engine's loose-reading and prefix matching, without adding personal words to
// PackStore or displacing the first (automatically committed) normal candidate.
struct PersonalCandidates {
    scheme: String,
    model: CandidateModel,
    dictionary: Dictionary,
    original_spellings: BTreeMap<String, String>,
    apostrophe: bool,
}

impl PersonalCandidates {
    fn new(store: &PackStore, scheme: String, words: Vec<String>) -> Option<Self> {
        let pack = store.get(&scheme)?;
        let Payload::Transliteration(schema) = &pack.payload else {
            return None;
        };
        let apostrophe = schema.vowel_marks.get("'").is_some_and(|inputs| inputs.iter().any(|s| s == "'"));
        // Where the scheme types ' inside words, ’ and ʼ there are the same letter.
        let canonical = pack
            .manifest
            .script
            .as_deref()
            .filter(|_| apostrophe)
            .and_then(transliterator::unicode::script_from_code);
        let mut original_spellings = BTreeMap::new();
        for word in words {
            original_spellings.entry(word_lookup_key(canonical, &word)).or_insert(word);
        }
        Some(Self {
            scheme,
            model: CandidateModel::new(schema),
            dictionary: Dictionary::from_words(original_spellings.keys().map(|word| (word.clone(), 1))),
            original_spellings,
            apostrophe,
        })
    }

    fn find(&self, store: &PackStore, input: &str, limit: usize) -> Vec<String> {
        let unquoted = if self.apostrophe { input.trim_start_matches('\'') } else { input };
        let core = if self.apostrophe { unquoted.trim_end_matches('\'') } else { input };
        if core.is_empty() {
            return vec![];
        }
        let exact = store.transliterate(&self.scheme, core);
        let lead = &input[..input.len() - unquoted.len()];
        let trail = &unquoted[core.len()..];
        self.model
            .candidates(core, &exact, Some(&self.dictionary), limit.saturating_add(2))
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
    let scheme = string(&mut env, &scheme);
    let entries = string_array(&mut env, &words);
    let mut state = state();
    state.personal = if entries.is_empty() {
        None
    } else {
        PersonalCandidates::new(state.engine.store(), scheme, entries)
    };
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_personalCandidates(
    mut env: JNIEnv,
    _class: JClass,
    scheme: JString,
    input: JString,
    limit: jint,
) -> jstring {
    let scheme = string(&mut env, &scheme);
    let input = string(&mut env, &input);
    let state = state();
    let matches = state
        .personal
        .as_ref()
        .filter(|personal| personal.scheme == scheme)
        .map(|personal| personal.find(state.engine.store(), &input, limit.max(0) as usize))
        .unwrap_or_default();
    drop(state);
    java_string(&mut env, json!(matches).to_string())
}

/// Emoji groups in Unicode order: {"groups":[{"id","emoji":[{"e","n","t":[five tones]}]}]}, with
/// Unicode group names as ids (smileys_emotion…). Names are in `language` when an annotation pack
/// for it is in use, else English. No groups when the emoji pack isn't loaded.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiCatalog(mut env: JNIEnv, _class: JClass, language: JString) -> jstring {
    let language = string(&mut env, &language);
    let state = state();
    let groups: Vec<Value> = match state.engine.store().emoji() {
        None => vec![],
        Some(index) => index
            .groups()
            .iter()
            .map(|group| {
                let emoji: Vec<Value> = group
                    .entries
                    .iter()
                    .map(|entry| {
                        let name = index
                            .name(&entry.emoji, &language)
                            .or_else(|| index.name(&entry.emoji, "en"))
                            .unwrap_or_default();
                        json!({"e": entry.emoji, "n": name, "t": entry.tones})
                    })
                    .collect();
                json!({"id": group.id, "emoji": emoji})
            })
            .collect(),
    };
    drop(state);
    java_string(&mut env, json!({ "groups": groups }).to_string())
}

/// Emoji matching a search box query in any annotation language in use, best first.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiSearch(mut env: JNIEnv, _class: JClass, query: JString, limit: jint) -> jstring {
    let query = string(&mut env, &query);
    let found = state().engine.store().emoji().map(|i| i.search(&query, limit.clamp(0, 500) as usize)).unwrap_or_default();
    java_string(&mut env, serde_json::to_string(&found).unwrap())
}

/// Emoji for a whole typed word in the style's language, as a JSON array.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiSuggestions(
    mut env: JNIEnv,
    _class: JClass,
    language: JString,
    word: JString,
    limit: jint,
) -> jstring {
    let language = string(&mut env, &language);
    let word = string(&mut env, &word);
    let found = state()
        .engine
        .store()
        .emoji()
        .map(|i| i.suggestions(&language, &word, limit.clamp(0, 8) as usize))
        .unwrap_or_default();
    java_string(&mut env, serde_json::to_string(&found).unwrap())
}

/// Kaomoji categories from the kaomoji packs in use: [{"id","items":[...]}].
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_kaomojiCatalog(mut env: JNIEnv, _class: JClass) -> jstring {
    let json = state().engine.kaomoji();
    java_string(&mut env, json)
}

/// Applies one edit to a stored clipboard history and returns the new JSON.
/// `op`: add, pin, unpin, remove, clear (unpinned), expire (unpinned older than `max_age_ms`).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_clipboardEdit(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    op: JString,
    text: JString,
    now: jlong,
    max_age_ms: jlong,
) -> jstring {
    let state = string(&mut env, &state);
    let op = string(&mut env, &op);
    let text = string(&mut env, &text);
    let mut history = ClipboardHistory::from_json(&state);
    let now = now.max(0) as u64;
    match op.as_str() {
        "add" => history.add(&text, now),
        "pin" => history.set_pinned(&text, true),
        "unpin" => history.set_pinned(&text, false),
        "remove" => history.remove(&text),
        "clear" => history.clear_unpinned(),
        "expire" => history.expire(now, max_age_ms.max(0) as u64),
        _ => false,
    };
    java_string(&mut env, history.to_json())
}

/// Clips matching a query (every word, any case), pinned first, as a JSON array of clips.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_clipboardSearch(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    query: JString,
) -> jstring {
    let state = string(&mut env, &state);
    let query = string(&mut env, &query);
    let history = ClipboardHistory::from_json(&state);
    java_string(&mut env, serde_json::to_string(&history.search(&query)).unwrap())
}

#[cfg(test)]
mod fixture_tests {
    use super::*;
    use transliterator::format::container::write_zip;
    use transliterator::format::{Manifest, MANIFEST};

    /// A committed synthetic fixture pack (fixtures/packs; not language data).
    fn fixture(id: &str) -> Vec<u8> {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../fixtures/packs").join(id);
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
        store.load(&fixture("org.example.transliteration.toy")).unwrap();
        let scheme = "org.example.transliteration.toy".to_string();
        let personal = PersonalCandidates::new(&store, scheme, vec!["कमन".into(), "नोक".into()]).unwrap();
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
        let dir = transliterator::format::sources::default_packs().unwrap_or_else(|e| panic!("{e}")).join(id);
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
        let personal = PersonalCandidates::new(&store, "in.unsigned.transliteration.as".into(), vec!["নহ’লে".into()]).unwrap();
        assert_eq!(personal.find(&store, "noh'le", 8), ["নহ’লে"]);
        assert_eq!(personal.find(&store, "noh'l", 8), ["নহ’লে"]);
    }

    #[test]
    fn phonetic_personal_words_use_loose_readings_and_completions() {
        let store = assamese();
        let scheme = "in.unsigned.transliteration.as".to_string();
        let personal = PersonalCandidates::new(&store, scheme.clone(), vec!["নদী".into(), "কথাবোৰ".into()]).unwrap();
        assert_ne!(store.transliterate(&scheme, "nodi"), "নদী");
        assert_eq!(personal.find(&store, "nodi", 8), ["নদী"]);
        assert_eq!(personal.find(&store, "kotha", 8), ["কথাবোৰ"]);
        assert_eq!(personal.find(&store, "'nodi'", 8), ["'নদী'"]);
    }
}
