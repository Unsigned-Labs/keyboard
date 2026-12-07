//! Shared JNI conversion, error-handling, and panic-guard helpers.

use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JByteArray, JObjectArray, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;

/// Run a JNI handler inside `catch_unwind` so Rust panics never unwind across `extern "C"`.
/// On panic, throws a `java/lang/RuntimeException` (if none is already pending) and returns `default`.
pub(crate) fn jni_catch<'local, T>(
    env: &mut JNIEnv<'local>,
    default: T,
    f: impl FnOnce(&mut JNIEnv<'local>) -> T,
) -> T {
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(value) => value,
        Err(payload) => {
            let msg = if let Some(s) = payload.downcast_ref::<&str>() {
                format!("native panic: {s}")
            } else if let Some(s) = payload.downcast_ref::<String>() {
                format!("native panic: {s}")
            } else {
                "native panic".to_string()
            };
            if !env.exception_check().unwrap_or(true) {
                let _ = env.throw_new("java/lang/RuntimeException", msg);
            }
            default
        }
    }
}

pub(crate) fn string(env: &mut JNIEnv, value: &JString) -> String {
    env.get_string(value).map(Into::into).unwrap_or_default()
}

pub(crate) fn string_array(env: &mut JNIEnv, array: &JObjectArray) -> Vec<String> {
    let count = env.get_array_length(array).unwrap_or(0).max(0);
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

pub(crate) fn utf16_len(text: &str) -> jint {
    text.encode_utf16().count() as jint
}

pub(crate) fn java_string(env: &mut JNIEnv, value: impl AsRef<str>) -> jstring {
    env.new_string(value.as_ref())
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

pub(crate) fn optional_string(env: &mut JNIEnv, value: Option<impl AsRef<str>>) -> jstring {
    value.map_or(std::ptr::null_mut(), |v| java_string(env, v))
}

/// Return `value` as a Java string, or throw `IllegalArgumentException` with the core's message.
pub(crate) fn result_string(env: &mut JNIEnv, result: Result<String, String>) -> jstring {
    match result {
        Ok(value) => java_string(env, value),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

pub(crate) fn result_unit(env: &mut JNIEnv, result: Result<(), String>) {
    if let Err(error) = result {
        let _ = env.throw_new("java/lang/IllegalArgumentException", error);
    }
}

pub(crate) fn bytes(env: &mut JNIEnv, array: &JByteArray) -> Vec<u8> {
    env.convert_byte_array(array).unwrap_or_default()
}

/// Append a JSON-escaped string (with surrounding quotes) to `out` per RFC 8259.
pub(crate) fn push_json_str(out: &mut String, s: &str) {
    out.push('\"');
    for ch in s.chars() {
        match ch {
            '\"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\x08' => out.push_str("\\b"),
            '\x0c' => out.push_str("\\f"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write;
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('\"');
}

#[cfg(test)]
mod tests {
    use super::{push_json_str, utf16_len};

    #[test]
    fn utf16_len_handles_bmp_and_surrogate_pairs() {
        assert_eq!(utf16_len(""), 0);
        assert_eq!(utf16_len("abc"), 3);
        assert_eq!(utf16_len("👍"), 2);
        assert_eq!(utf16_len("👍🏽"), 4);
    }

    #[test]
    fn push_json_str_escapes_special_and_control_chars() {
        let mut out = String::new();
        push_json_str(&mut out, "a\"b\\c\nd\x01👍");
        let parsed: String = serde_json::from_str(&out).expect("valid json string");
        assert_eq!(parsed, "a\"b\\c\nd\x01👍");
    }
}
