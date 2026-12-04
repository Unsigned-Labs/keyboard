//! Clipboard history JNI exports — pure state transforms backed by `transliterator::clipboard`.

use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use transliterator::clipboard::ClipboardHistory;

use crate::jni_helpers::{java_string, jni_catch, string};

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
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let state = string(env, &state);
        let op = string(env, &op);
        let text = string(env, &text);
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
        java_string(env, history.to_json())
    })
}

/// Clips matching a query (every word, any case), pinned first, as a JSON array of clips.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_clipboardSearch(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    query: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let state = string(env, &state);
        let query = string(env, &query);
        let history = ClipboardHistory::from_json(&state);
        let json = serde_json::to_string(&history.search(&query)).unwrap_or_else(|_| "[]".into());
        java_string(env, json)
    })
}
