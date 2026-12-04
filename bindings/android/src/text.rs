//! Text editing, grapheme segmentation, and auto-capitalization JNI exports.

use jni::objects::{JClass, JIntArray, JObjectArray, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use serde_json::json;
use transliterator::format::Payload;
use transliterator::text::{self, CapsMode};
use unicode_segmentation::GraphemeCursor;

use crate::jni_helpers::{java_string, jni_catch, string, string_array, utf16_len};
use crate::read_state;

/// Return UTF-16 units for InputConnection, or -1 if more left context is needed.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_backspaceLength(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
    complete: jboolean,
) -> jint {
    jni_catch(&mut env, 0, |env| {
        let text = string(env, &before);
        backspace_utf16_len(&text, complete != 0)
    })
}

pub(crate) fn backspace_utf16_len(text: &str, complete: bool) -> i32 {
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

pub(crate) fn caps_mode(mode: jint) -> CapsMode {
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
    jni_catch(&mut env, 0, |env| {
        let before = string(env, &before);
        text::auto_capitalize(&before, caps_mode(mode)).into()
    })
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
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let before = string(env, &before);
        let words = string_array(env, &words);
        match text::capitalized_word(&before, complete != 0, &words) {
            Some((start, fixed)) => java_string(
                env,
                json!({"length": utf16_len(&before[start..]), "text": fixed}).to_string(),
            ),
            None => std::ptr::null_mut(),
        }
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_doubleSpaceFullStop(
    mut env: JNIEnv,
    _class: JClass,
    before: JString,
) -> jboolean {
    jni_catch(&mut env, 0, |env| {
        let before = string(env, &before);
        text::double_space_full_stop(&before).into()
    })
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
    jni_catch(&mut env, 0, |env| {
        let id = string(env, &input_method_id);
        let before = string(env, &before);
        let next = string(env, &next);
        let marks = {
            let state = read_state();
            match state.engine.store().get(&id).map(|p| &p.payload) {
                Some(Payload::InputMethod(method)) => method.autospace_after.clone(),
                _ => None,
            }
        };
        text::autospace_after_punctuation(&before, &next, marks.as_deref()).into()
    })
}

/// UTF-16 lengths from the starts of up to `limit` word deletions to the end of `before`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_wordDeleteLengths<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass,
    before: JString,
    limit: jint,
) -> JIntArray<'local> {
    jni_catch(&mut env, JIntArray::default(), |env| {
        let before = string(env, &before);
        let lengths: Vec<jint> = text::previous_word_starts(&before, limit.max(0) as usize)
            .into_iter()
            .map(|start| utf16_len(&before[start..]))
            .collect();
        let Ok(array) = env.new_int_array(lengths.len() as jint) else {
            return JIntArray::default();
        };
        let _ = env.set_int_array_region(&array, 0, &lengths);
        array
    })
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
    jni_catch(&mut env, 0, |env| {
        let text = string(env, &text);
        let forward = forward != 0;
        let bytes = text::grapheme_steps(&text, forward, count.max(0) as usize);
        utf16_len(if forward {
            &text[..bytes]
        } else {
            &text[text.len() - bytes..]
        })
    })
}

#[cfg(test)]
mod tests {
    use super::{backspace_utf16_len, caps_mode};
    use transliterator::text::CapsMode;

    #[test]
    fn removes_one_extended_grapheme_in_utf16_units() {
        for cluster in ["👍🏽", "👩‍💻", "🇮🇳", "1️⃣", "e\u{301}", "ক্ষা", "क्ष", "क्‍ष"] {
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

    #[test]
    fn caps_mode_maps_valid_and_unknown_values() {
        assert!(matches!(caps_mode(0), CapsMode::None));
        assert!(matches!(caps_mode(1), CapsMode::Characters));
        assert!(matches!(caps_mode(2), CapsMode::Words));
        assert!(matches!(caps_mode(3), CapsMode::Sentences));
        assert!(matches!(caps_mode(-1), CapsMode::None));
        assert!(matches!(caps_mode(99), CapsMode::None));
    }
}
