//! JNI bindings for `in.unsigned.keyboard.Engine`.
//!
//! The app keeps one pack store per process; the keyboard service and the settings screen share it.

use std::collections::BTreeMap;
use std::sync::{Mutex, MutexGuard, OnceLock};

use jni::objects::{JByteArray, JClass, JIntArray, JObjectArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use serde::de::{Error, IgnoredAny, SeqAccess, Visitor};
use serde::Deserialize;
use serde_json::{json, value::RawValue, Value};
use transliterator::dictionary::word_lookup_key;
use transliterator::clipboard::ClipboardHistory;
use transliterator::emoji::EmojiIndex;
use transliterator::kaomoji::KAOMOJI;
use transliterator::resources::{
    bundle::bundle_report, compare_versions, InputMethodModule, LanguageIdentity,
};
use transliterator::text::{self, CapsMode};
use transliterator::{CandidateKind, CandidateModel, Dictionary, Pack, PackStore};
use unicode_segmentation::GraphemeCursor;
use unsigned_resource_format::LayoutInput;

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

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_autospaceAfterPunctuation(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
    next: JString,
) -> jboolean {
    let before = string(&mut env, &before);
    let next = string(&mut env, &next);
    text::autospace_after_punctuation(&before, &next).into()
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
    active: PackStore,
    staged: Option<PackStore>,
    personal: Option<PersonalCandidates>,
}

fn state() -> MutexGuard<'static, EngineState> {
    static STATE: OnceLock<Mutex<EngineState>> = OnceLock::new();
    STATE
        .get_or_init(|| Mutex::new(EngineState::default()))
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

fn json_result(env: &mut JNIEnv, result: Result<Value, impl std::fmt::Display>) -> jstring {
    match result {
        Ok(value) => java_string(env, value.to_string()),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error.to_string());
            std::ptr::null_mut()
        }
    }
}

/// Validate and report a bundle without changing the active store.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_bundleReport(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jstring {
    let bytes = match env.convert_byte_array(&bytes) {
        Ok(bytes) => bytes,
        Err(_) => return std::ptr::null_mut(),
    };
    json_result(&mut env, bundle_report(&bytes))
}

// Mirror the Kotlin count limit; reject repeats too, before the full bundle validator
// builds its JSON DOM and deserializes every resource.
const MAX_IMPORT_ENTRIES: usize = 128;
const MAX_IMPORT_BYTES: usize = 32 * 1024 * 1024;

#[derive(Deserialize)]
struct ImportEnvelope<'a> {
    #[serde(borrow)]
    bundle_version: Option<&'a RawValue>,
    #[serde(borrow)]
    resources: Option<&'a RawValue>,
}

struct ImportEntries<'a>(Vec<&'a RawValue>);

impl<'de> Deserialize<'de> for ImportEntries<'de> {
    fn deserialize<D: serde::Deserializer<'de>>(de: D) -> Result<Self, D::Error> {
        struct BoundedEntries;
        impl<'de> Visitor<'de> for BoundedEntries {
            type Value = ImportEntries<'de>;

            fn expecting(&self, fmt: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                fmt.write_str("an array of at most 128 resources")
            }

            fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
                let mut entries = Vec::new();
                while entries.len() < MAX_IMPORT_ENTRIES {
                    let Some(entry) = seq.next_element()? else {
                        return Ok(ImportEntries(entries));
                    };
                    entries.push(entry);
                }
                if seq.next_element::<IgnoredAny>()?.is_some() {
                    return Err(A::Error::custom(
                        "At most 128 resource entries can be imported",
                    ));
                }
                Ok(ImportEntries(entries))
            }
        }
        de.deserialize_seq(BoundedEntries)
    }
}

fn inspect_import(bytes: &[u8]) -> Result<Value, String> {
    if bytes.len() > MAX_IMPORT_BYTES {
        return Err("Resource file exceeds 32 MiB".into());
    }
    let envelope: ImportEnvelope<'_> = serde_json::from_slice(bytes).map_err(|e| e.to_string())?;
    if envelope.bundle_version.is_some() || envelope.resources.is_some() {
        let resources = envelope.resources.ok_or("Missing resources")?;
        let ImportEntries(entries) =
            serde_json::from_str(resources.get()).map_err(|e| e.to_string())?;
        let report = bundle_report(bytes).map_err(|e| e.to_string())?;
        let ranges: Vec<_> = entries
            .into_iter()
            .map(|entry| {
                let raw = entry.get();
                let start = raw.as_ptr() as usize - bytes.as_ptr() as usize;
                [start, start + raw.len()]
            })
            .collect();
        for entry in report["resources"]
            .as_array()
            .ok_or("Missing resource report")?
        {
            check_import_id(
                entry["id"].as_str().unwrap_or_default(),
                entry["kind"].as_str().unwrap_or_default(),
            )?;
        }
        return Ok(json!({"bundle": true, "report": report, "ranges": ranges}));
    }
    let pack = Pack::from_json_slice(bytes).map_err(|e| e.to_string())?;
    let info = pack.info();
    let kind = json!(info.kind);
    check_import_id(&info.id, kind.as_str().unwrap_or_default())?;
    // Check the exact original JSON, not a Value round trip that drops duplicate keys.
    if info.id.starts_with("sha256.") {
        verify_addressed_pack(bytes)?;
    }
    Ok(
        json!({"bundle": false, "report": {"resources": [{"id": info.id, "kind": kind, "version": info.version}], "warnings": []}, "ranges": [[0, bytes.len()]]}),
    )
}

fn check_import_id(id: &str, kind: &str) -> Result<(), String> {
    if id == "." || id == ".." || id.len() > 65530 {
        return Err("Resource ID cannot be stored".into());
    }
    if id.starts_with("sha256.") && !matches!(kind, "keyboard_layout" | "transliteration") {
        return Err("sha256. IDs are reserved for content-addressed layouts and schemes".into());
    }
    Ok(())
}

fn verify_addressed_pack(bytes: &[u8]) -> Result<(), String> {
    let mut bundle = Vec::with_capacity(bytes.len() + 36);
    bundle.extend_from_slice(b"{\"bundle_version\":1,\"resources\":[");
    bundle.extend_from_slice(bytes);
    bundle.extend_from_slice(b"]}");
    bundle_report(&bundle).map_err(|e| e.to_string())?;
    Ok(())
}

fn same_pack_content(first: &[u8], second: &[u8]) -> bool {
    fn json_equal(first: &str, second: &str, depth: usize) -> Option<bool> {
        if first == second {
            return Some(true);
        }
        if depth == 128 {
            return Some(false);
        }
        Some(
            match (first.as_bytes().first()?, second.as_bytes().first()?) {
                (b'{', b'{') => {
                    let first: BTreeMap<String, &RawValue> = serde_json::from_str(first).ok()?;
                    let second: BTreeMap<String, &RawValue> = serde_json::from_str(second).ok()?;
                    first.len() == second.len()
                        && first.iter().zip(&second).all(|((a, av), (b, bv))| {
                            a == b && json_equal(av.get(), bv.get(), depth + 1) == Some(true)
                        })
                }
                (b'[', b'[') => {
                    let first: Vec<&RawValue> = serde_json::from_str(first).ok()?;
                    let second: Vec<&RawValue> = serde_json::from_str(second).ok()?;
                    first.len() == second.len()
                        && first
                            .iter()
                            .zip(&second)
                            .all(|(a, b)| json_equal(a.get(), b.get(), depth + 1) == Some(true))
                }
                (b'"', b'"') => {
                    serde_json::from_str::<String>(first).ok()?
                        == serde_json::from_str::<String>(second).ok()?
                }
                // Preserve numeric tokens rather than rounding unknown extension fields to f64.
                _ => false,
            },
        )
    }

    #[derive(Deserialize)]
    struct Header {
        resource: Id,
    }
    #[derive(Deserialize)]
    struct Id {
        id: String,
        kind: String,
    }

    first == second
        || (|| -> Option<bool> {
            let a: &RawValue = serde_json::from_slice(first).ok()?;
            let b: &RawValue = serde_json::from_slice(second).ok()?;
            if json_equal(a.get(), b.get(), 0)? {
                return Some(true);
            }

            // A verified shared ID defines equality across RFC 8785 representations too.
            // Don't exempt unrelated legacy files just because their ID looks like a hash.
            let a: Header = serde_json::from_slice(first).ok()?;
            let b: Header = serde_json::from_slice(second).ok()?;
            Some(
                matches!(
                    a.resource.kind.as_str(),
                    "keyboard_layout" | "transliteration"
                ) && a.resource.kind == b.resource.kind
                    && a.resource.id.starts_with("sha256.")
                    && a.resource.id == b.resource.id
                    && verify_addressed_pack(first).is_ok()
                    && verify_addressed_pack(second).is_ok(),
            )
        })() == Some(true)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_samePackContent(
    env: JNIEnv,
    _class: JClass,
    first: JByteArray,
    second: JByteArray,
) -> jni::sys::jboolean {
    let (Ok(first), Ok(second)) = (
        env.convert_byte_array(&first),
        env.convert_byte_array(&second),
    ) else {
        return 0;
    };
    same_pack_content(&first, &second).into()
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inspectImport(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return std::ptr::null_mut();
    };
    json_result(&mut env, inspect_import(&bytes))
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_compareVersions(
    mut env: JNIEnv,
    _class: JClass,
    incoming: JString,
    installed: JString,
) -> jint {
    let incoming = string(&mut env, &incoming);
    let installed = string(&mut env, &installed);
    match compare_versions(&incoming, &installed) {
        std::cmp::Ordering::Less => -1,
        std::cmp::Ordering::Equal => 0,
        std::cmp::Ordering::Greater => 1,
    }
}

/// Build a replacement store without exposing partial loads to the keyboard or spell checker.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_beginStaging(_env: JNIEnv, _class: JClass) {
    state().staged = Some(PackStore::new());
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_stagePack(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return std::ptr::null_mut();
    };
    let result = state()
        .staged
        .as_mut()
        .ok_or_else(|| "No resource transaction is active".to_string())
        .and_then(|staged| staged.load(&bytes).map_err(|error| error.to_string()))
        .map(|info| json!(info));
    json_result(&mut env, result)
}

fn same_language(first: &LanguageIdentity, second: &LanguageIdentity) -> bool {
    first.tag.eq_ignore_ascii_case(&second.tag) && first.script.eq_ignore_ascii_case(&second.script)
}

fn method_issues(store: &PackStore, method: &InputMethodModule) -> Vec<&'static str> {
    let mut issues = Vec::new();
    let definition = &method.input_method;
    let layout = match store.get(&definition.layout) {
        Some(Pack::KeyboardLayout(layout)) => Some(layout),
        _ => {
            issues.push("requires an installed keyboard layout");
            None
        }
    };
    if let Some(id) = definition.transliteration.as_deref() {
        if layout.is_some_and(|layout| layout.layout.input == LayoutInput::Direct) {
            issues.push("a direct layout cannot use a scheme");
        }
        match store.get(id) {
            Some(Pack::Transliteration(scheme)) => {
                if !same_language(&method.language, &scheme.language) {
                    issues.push("scheme language/script does not match the input method");
                }
            }
            _ => issues.push("requires an installed transliteration scheme"),
        }
    } else if let Some(layout) = layout {
        match layout.layout.input {
            LayoutInput::Direct => {
                if layout
                    .language
                    .as_ref()
                    .is_some_and(|language| !same_language(&method.language, language))
                {
                    issues.push("direct layout language/script does not match the input method");
                }
            }
            LayoutInput::Latin if !method.language.script.eq_ignore_ascii_case("Latn") => {
                issues.push("a Latin layout without a scheme must use Latin script");
            }
            LayoutInput::Latin => {}
        }
    }
    // A user can remove their dictionary without disabling an input method. But
    // an installed pack under the referenced ID must actually be compatible.
    if let Some(pack) = definition
        .dictionary
        .as_deref()
        .and_then(|id| store.get(id))
    {
        match pack {
            Pack::Dictionary(dictionary)
                if same_language(&method.language, &dictionary.language) => {}
            Pack::Dictionary(_) => {
                issues.push("dictionary language/script does not match the input method")
            }
            _ => issues.push("the dictionary ID refers to a different resource kind"),
        }
    }
    issues
}

fn validate_installation(
    active: &PackStore,
    staged: &PackStore,
    changed: &[&str],
) -> Result<(), String> {
    let changed: std::collections::HashSet<_> = changed.iter().copied().collect();
    for &id in &changed {
        let next = staged
            .get(id)
            .ok_or_else(|| format!("Resource was not staged: {id}"))?;
        if let (Some(Pack::Dictionary(previous)), Pack::Dictionary(next)) = (active.get(id), next) {
            if !same_language(&previous.language, &next.language) {
                return Err(format!(
                    "{id}: replacement dictionary must keep the installed language/script"
                ));
            }
        }
    }
    for info in staged.list() {
        let Some(Pack::InputMethod(method)) = staged.get(&info.id) else {
            continue;
        };
        let strict = changed.contains(info.id.as_str());
        if !strict
            && !method
                .dependencies()
                .into_iter()
                .any(|id| changed.contains(id))
        {
            continue;
        }
        let previous_issues = match active.get(&info.id) {
            Some(Pack::InputMethod(previous)) if !strict => method_issues(active, previous),
            _ => Vec::new(),
        };
        if let Some(issue) = method_issues(staged, method)
            .into_iter()
            .find(|issue| !previous_issues.contains(issue))
        {
            return Err(format!("{}: {issue}", info.id));
        }
    }
    Ok(())
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_validateStaging(
    mut env: JNIEnv,
    _class: JClass,
    changed_ids: JObjectArray,
) {
    let result = (|| {
        let count = env
            .get_array_length(&changed_ids)
            .map_err(|error| error.to_string())?;
        let mut ids = Vec::with_capacity(count as usize);
        for index in 0..count {
            let id = JString::from(
                env.get_object_array_element(&changed_ids, index)
                    .map_err(|error| error.to_string())?,
            );
            ids.push(string(&mut env, &id));
            env.delete_local_ref(id)
                .map_err(|error| error.to_string())?;
        }
        let state = state();
        let staged = state
            .staged
            .as_ref()
            .ok_or("No resource transaction is active")?;
        validate_installation(
            &state.active,
            staged,
            &ids.iter().map(String::as_str).collect::<Vec<_>>(),
        )
    })();
    if let Err(error) = result {
        let _ = env.throw_new("java/lang/IllegalArgumentException", error);
    }
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_finishStaging(
    _env: JNIEnv,
    _class: JClass,
    commit: jni::sys::jboolean,
) {
    let mut state = state();
    if let Some(staged) = state.staged.take() {
        if commit != 0 {
            state.active = staged;
            state.personal = None;
        }
    }
}

/// All loaded packs as a JSON array.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_listPacks(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let list = serde_json::to_string(&state().active.list()).unwrap();
    java_string(&mut env, list)
}

/// A loaded pack as JSON with defaults filled in, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_packJson(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    let id = string(&mut env, &id);
    let json = state().active.pack_json(&id);
    match json {
        Some(json) => java_string(&mut env, json),
        None => std::ptr::null_mut(),
    }
}

/// Ids an input method needs that aren't loaded, as a JSON array.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_missingDependencies(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    let id = string(&mut env, &id);
    let missing = serde_json::to_string(&state().active.missing_dependencies(&id)).unwrap();
    java_string(&mut env, missing)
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
    let output = state().active.transliterate(&id, &input);
    java_string(&mut env, output)
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inputAlphabet(
    mut env: JNIEnv,
    _class: JClass,
    transliteration_id: JString,
) -> jstring {
    let id = string(&mut env, &transliteration_id);
    let alphabet = state().active.input_alphabet(&id);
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
    state()
        .active
        .latin_correction(&id, &typed)
        .map_or(std::ptr::null_mut(), |word| java_string(&mut env, word))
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
    state()
        .active
        .phonetic_correction(&id, &typed)
        .map_or(std::ptr::null_mut(), |word| java_string(&mut env, word))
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
    let words = state()
        .active
        .next_words(&id, &previous, &learned, limit.clamp(0, 32) as usize);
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
    state()
        .active
        .blocked_word(&id, &word, offensive != 0)
        .into()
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
    let (Some(primary), Some(alternate)) = (
        char::from_u32(primary as u32),
        char::from_u32(alternate as u32),
    ) else {
        return 0;
    };
    state()
        .active
        .prefer_adjacent_letter(&id, &prefix, primary, alternate)
        .into()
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
    let words = state()
        .active
        .latin_predictions(&id, &typed, limit.clamp(0, 32) as usize);
    java_string(&mut env, serde_json::to_string(&words).unwrap())
}

/// Ranked candidates for an input method's composing text, as a JSON array of {text, kind}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_candidates(
    mut env: JNIEnv,
    _class: JClass,
    input_method_id: JString,
    input: JString,
    limit: jni::sys::jint,
) -> jstring {
    let id = string(&mut env, &input_method_id);
    let input = string(&mut env, &input);
    let candidates = state()
        .active
        .candidates(&id, &input, limit.max(1) as usize);
    java_string(&mut env, serde_json::to_string(&candidates).unwrap())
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
        let Some(Pack::Transliteration(pack)) = store.get(&scheme) else {
            return None;
        };
        let apostrophe = pack
            .schema
            .vowel_marks
            .get("'")
            .is_some_and(|inputs| inputs.iter().any(|s| s == "'"));
        let mut original_spellings = BTreeMap::new();
        for word in words {
            original_spellings
                .entry(word_lookup_key(&pack.language.tag, &word))
                .or_insert(word);
        }
        Some(Self {
            scheme,
            model: CandidateModel::new(&pack.schema),
            dictionary: Dictionary::from_words(
                original_spellings.keys().map(|word| (word.clone(), 1)),
            ),
            original_spellings,
            apostrophe,
        })
    }

    fn find(&self, store: &PackStore, input: &str, limit: usize) -> Vec<String> {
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
    let scheme = string(&mut env, &scheme);
    let Ok(count) = env.get_array_length(&words) else {
        return;
    };
    let mut entries = Vec::with_capacity(count as usize);
    for index in 0..count {
        let Ok(word) = env.get_object_array_element(&words, index) else {
            return;
        };
        let word = JString::from(word);
        entries.push(string(&mut env, &word));
        let _ = env.delete_local_ref(word);
    }
    let mut state = state();
    state.personal = if entries.is_empty() {
        None
    } else {
        PersonalCandidates::new(&state.active, scheme, entries)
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
        .map(|personal| personal.find(&state.active, &input, limit.max(0) as usize))
        .unwrap_or_default();
    java_string(&mut env, json!(matches).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const ASSAMESE: &[u8] = include_bytes!("../../../modules/languages/as/transliteration.json");
    const ENGLISH: &[u8] = include_bytes!("../../../modules/languages/en/dictionary.json");

    #[test]
    fn single_import_preserves_full_unsigned_dictionary_counts() {
        let mut dictionary: Value = serde_json::from_slice(ENGLISH).unwrap();
        dictionary["dictionary"]["words"] = json!({"example": u64::MAX});
        let document = dictionary.to_string();
        let inspected = inspect_import(document.as_bytes()).unwrap();
        assert_eq!(inspected["bundle"], false);
        assert!(
            inspected.get("packs").is_none(),
            "report must not carry pack bodies"
        );
        let range = inspected["ranges"][0].as_array().unwrap();
        let start = range[0].as_u64().unwrap() as usize;
        let end = range[1].as_u64().unwrap() as usize;
        let bytes = &document.as_bytes()[start..end];
        let mut store = PackStore::new();
        let id = store.load(bytes).unwrap().id;
        let full: Value = serde_json::from_str(&store.pack_json(&id).unwrap()).unwrap();
        assert_eq!(full["dictionary"]["words"]["example"], u64::MAX);
    }

    #[test]
    fn bundle_report_rejects_modified_content_address() {
        let scheme: Value = serde_json::from_slice(ASSAMESE).unwrap();
        let draft = json!({"bundle_version": 1, "resources": [scheme]});
        let mut bundle =
            transliterator::resources::bundle::build_bundle(draft.to_string().as_bytes()).unwrap();
        let inspected = inspect_import(bundle.to_string().as_bytes()).unwrap();
        assert_eq!(inspected["bundle"], true);
        assert_eq!(
            inspected["report"]["resources"][0]["id"],
            bundle["resources"][0]["resource"]["id"]
        );
        bundle["resources"][0]["resource"]["attribution"] = json!("Different publisher");
        assert!(inspect_import(bundle.to_string().as_bytes()).is_err());
        assert!(inspect_import(bundle["resources"][0].to_string().as_bytes()).is_err());
    }

    #[test]
    fn factory_dictionary_update_preserves_the_installed_language_and_script_without_consumers() {
        let mut dictionary: Value = serde_json::from_slice(ENGLISH).unwrap();
        dictionary["dictionary"]["words"] = json!({"before": 5});
        let mut active = PackStore::new();
        let id = active.load(dictionary.to_string().as_bytes()).unwrap().id;
        let mut staged = PackStore::new();
        dictionary["resource"]["version"] = json!("2.0.0");
        dictionary["dictionary"]["words"] = json!({"after": 6});
        staged.load(dictionary.to_string().as_bytes()).unwrap();
        assert!(validate_installation(&active, &staged, &[&id]).is_ok());
        for (key, value) in [("tag", "es"), ("script", "Cyrl")] {
            let mut changed = dictionary.clone();
            changed["language"][key] = json!(value);
            staged.load(changed.to_string().as_bytes()).unwrap();
            assert!(validate_installation(&active, &staged, &[&id])
                .unwrap_err()
                .contains("language/script"));
        }
    }

    #[test]
    fn standalone_layout_or_scheme_update_cannot_break_an_installed_method() {
        const METHOD: &[u8] = include_bytes!("../../../modules/languages/as/input-phonetic.json");
        const QWERTY: &[u8] = include_bytes!("../../../modules/layouts/qwerty/layout.json");
        let mut active = PackStore::new();
        let layout = active.load(QWERTY).unwrap().id;
        let scheme = active.load(ASSAMESE).unwrap().id;
        let method = active.load(METHOD).unwrap().id; // Removed dictionary is optional.
        assert!(validate_installation(&PackStore::new(), &active, &[&method]).is_ok());
        for (bytes, key, field, value, id, reason) in [
            (
                QWERTY,
                "layout",
                "input",
                "direct",
                &layout,
                "direct layout",
            ),
            (
                ASSAMESE,
                "language",
                "tag",
                "bn",
                &scheme,
                "scheme language/script",
            ),
        ] {
            let mut staged = PackStore::new();
            for bytes in [QWERTY, ASSAMESE, METHOD] {
                staged.load(bytes).unwrap();
            }
            let mut changed: Value = serde_json::from_slice(bytes).unwrap();
            changed[key][field] = json!(value);
            staged.load(changed.to_string().as_bytes()).unwrap();
            assert!(validate_installation(&active, &staged, &[id])
                .unwrap_err()
                .contains(reason));
        }
        let mut incomplete = PackStore::new();
        incomplete.load(METHOD).unwrap();
        assert!(validate_installation(&active, &incomplete, &[&method])
            .unwrap_err()
            .contains("layout"));
    }

    #[test]
    fn no_op_comparison_preserves_large_numeric_extensions() {
        assert!(same_pack_content(
            br#"{ "a": 1, "b": "text" }"#,
            br#"{"b":"text","a":1}"#
        ));
        assert!(!same_pack_content(
            br#"{"unknown":18446744073709551616}"#,
            br#"{"unknown":18446744073709551617}"#
        ));
    }

    #[test]
    fn bundle_ranges_preserve_utf8_entry_bodies_and_verified_shared_identity() {
        let mut scheme: Value = serde_json::from_slice(ASSAMESE).unwrap();
        scheme["unrecognized"] = json!(1);
        let draft = json!({"bundle_version": 1, "resources": [scheme]});
        let bundle =
            transliterator::resources::bundle::build_bundle(draft.to_string().as_bytes()).unwrap();
        let pack = serde_json::to_string_pretty(&bundle["resources"][0]).unwrap();
        let second = pack.replace("\"unrecognized\": 1", "\"unrecognized\": 1.0");
        assert_ne!(pack, second);
        let source = format!(
            r#"{{"bundle_version": 1, "description": "অসমীয়া", "resources": [{pack}, {second}]}}"#
        );
        let inspected = inspect_import(source.as_bytes()).unwrap();
        let extracted: Vec<_> = inspected["ranges"]
            .as_array()
            .unwrap()
            .iter()
            .map(|range| {
                &source.as_bytes()
                    [range[0].as_u64().unwrap() as usize..range[1].as_u64().unwrap() as usize]
            })
            .collect();
        assert_eq!(extracted, [pack.as_bytes(), second.as_bytes()]);
        assert!(same_pack_content(extracted[0], extracted[1]));
    }

    #[test]
    fn oversized_bundle_entry_count_is_rejected_before_pack_validation() {
        let bundle =
            json!({"bundle_version": 1, "resources": vec![json!({}); MAX_IMPORT_ENTRIES + 1]});
        assert!(inspect_import(bundle.to_string().as_bytes())
            .unwrap_err()
            .contains("At most 128"));
    }

    #[test]
    fn assamese_personal_words_with_curly_apostrophes_match_ascii_phonetic_input() {
        let mut store = PackStore::new();
        let scheme = store.load(ASSAMESE).unwrap().id;
        let personal = PersonalCandidates::new(&store, scheme, vec!["নহ’লে".into()]).unwrap();
        assert_eq!(personal.find(&store, "noh'le", 8), ["নহ’লে"]);
        assert_eq!(personal.find(&store, "noh'l", 8), ["নহ’লে"]);
    }

    #[test]
    fn phonetic_personal_words_use_loose_readings_and_completions() {
        let mut store = PackStore::new();
        let scheme = store.load(ASSAMESE).unwrap().id;
        let personal =
            PersonalCandidates::new(&store, scheme.clone(), vec!["নদী".into(), "কথাবোৰ".into()])
                .unwrap();
        assert_ne!(store.transliterate(&scheme, "nodi"), "নদী");
        assert_eq!(personal.find(&store, "nodi", 8), ["নদী"]);
        assert_eq!(personal.find(&store, "kotha", 8), ["কথাবোৰ"]);
        assert_eq!(personal.find(&store, "'nodi'", 8), ["'নদী'"]);
    }
}

/// Emoji groups in Unicode order: {"groups":[{"id","emoji":[{"e","n","t":[five tones]}]}]}.
/// Names are in `language` when CLDR has it, else English.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiCatalog(
    mut env: JNIEnv,
    _class: JClass,
    language: JString,
) -> jstring {
    let language = string(&mut env, &language);
    let index = EmojiIndex::bundled();
    let groups: Vec<Value> = index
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
        .collect();
    java_string(&mut env, json!({ "groups": groups }).to_string())
}

/// Emoji matching a search box query in any bundled language, best first, as a JSON array.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiSearch(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    limit: jint,
) -> jstring {
    let query = string(&mut env, &query);
    let found = EmojiIndex::bundled().search(&query, limit.clamp(0, 500) as usize);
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
    let found = EmojiIndex::bundled().suggestions(&language, &word, limit.clamp(0, 8) as usize);
    java_string(&mut env, serde_json::to_string(&found).unwrap())
}

/// Kaomoji categories: [{"id","items":[...]}].
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_kaomojiCatalog(mut env: JNIEnv, _class: JClass) -> jstring {
    let categories: Vec<Value> = KAOMOJI
        .iter()
        .map(|c| json!({"id": c.id, "items": c.items}))
        .collect();
    java_string(&mut env, Value::Array(categories).to_string())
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
