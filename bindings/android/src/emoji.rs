//! Theme, kaomoji, and emoji JNI exports.

use jni::objects::{JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use transliterator::emoji::EmojiIndex;

use crate::jni_helpers::{java_string, jni_catch, optional_string, push_json_str, string};
use crate::read_state;

/// Serialize `{"groups":[{"id","emoji":[{"e","n","t":[...]}]}]}` directly without
/// building an intermediate `serde_json::Value` tree.
pub(crate) fn serialize_emoji_catalog(index: Option<&EmojiIndex>, language: &str) -> String {
    let Some(index) = index else {
        return "{\"groups\":[]}".into();
    };
    let groups = index.groups();
    let entry_count: usize = groups.iter().map(|g| g.entries.len()).sum();
    let mut out = String::with_capacity(groups.len() * 32 + entry_count * 64 + 16);
    out.push_str("{\"groups\":[");
    for (gi, group) in groups.iter().enumerate() {
        if gi > 0 {
            out.push(',');
        }
        out.push_str("{\"id\":");
        push_json_str(&mut out, &group.id);
        out.push_str(",\"emoji\":[");
        for (ei, entry) in group.entries.iter().enumerate() {
            if ei > 0 {
                out.push(',');
            }
            let name = index
                .name(&entry.emoji, language)
                .or_else(|| index.name(&entry.emoji, "en"))
                .unwrap_or_default();
            out.push_str("{\"e\":");
            push_json_str(&mut out, &entry.emoji);
            out.push_str(",\"n\":");
            push_json_str(&mut out, name);
            out.push_str(",\"t\":[");
            for (ti, tone) in entry.tones.iter().enumerate() {
                if ti > 0 {
                    out.push(',');
                }
                push_json_str(&mut out, tone);
            }
            out.push_str("]}");
        }
        out.push_str("]}");
    }
    out.push_str("]}");
    out
}

/// Theme tokens for "light" or "dark": {"colors":{token: ARGB}, "dimensions":{…}}, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_theme(
    mut env: JNIEnv,
    _class: JClass,
    appearance: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let appearance = string(env, &appearance);
        let json = read_state().engine.theme(&appearance);
        optional_string(env, json)
    })
}

/// Emoji groups in Unicode order: {"groups":[{"id","emoji":[{"e","n","t":[five tones]}]}]}, with
/// Unicode group names as ids (smileys_emotion…). Names are in `language` when an annotation pack
/// for it is in use, else English. No groups when the emoji pack isn't loaded.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiCatalog(
    mut env: JNIEnv,
    _class: JClass,
    language: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let language = string(env, &language);
        let json = {
            let state = read_state();
            serialize_emoji_catalog(state.engine.store().emoji(), &language)
        };
        java_string(env, json)
    })
}

/// Emoji matching a search box query in any annotation language in use, best first.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_emojiSearch(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    limit: jint,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let query = string(env, &query);
        let found = read_state()
            .engine
            .store()
            .emoji()
            .map(|i| i.search(&query, limit.clamp(0, 500) as usize))
            .unwrap_or_default();
        let json = serde_json::to_string(&found).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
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
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let language = string(env, &language);
        let word = string(env, &word);
        let found = read_state()
            .engine
            .store()
            .emoji()
            .map(|i| i.suggestions(&language, &word, limit.clamp(0, 8) as usize))
            .unwrap_or_default();
        let json = serde_json::to_string(&found).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
}

/// Kaomoji categories from the kaomoji packs in use: [{"id","items":[...]}].
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_kaomojiCatalog(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let json = read_state().engine.kaomoji();
        java_string(env, json)
    })
}

#[cfg(test)]
mod tests {
    use super::serialize_emoji_catalog;

    #[test]
    fn serialize_emoji_catalog_handles_none() {
        assert_eq!(serialize_emoji_catalog(None, "en"), "{\"groups\":[]}");
    }
}
