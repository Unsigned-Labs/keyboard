//! Pack management, layout, transliteration, gesture, and direct-edit JNI exports.

use jni::objects::{JByteArray, JClass, JObjectArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jstring};
use jni::JNIEnv;
use transliterator::Engine;

use crate::jni_helpers::{
    bytes, java_string, jni_catch, optional_string, result_string, result_unit, string,
};
use crate::{read_state, write_state};

/// Validate a backup's complete imported set without changing the live engine.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_validateRestore(
    mut env: JNIEnv,
    _class: JClass,
    packs: JObjectArray,
    json: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let count = env.get_array_length(&packs).unwrap_or(0).max(0);
        if count > 128 {
            return result_string(env, Err("too many imported packs".into()));
        }
        let mut imports = Vec::with_capacity(count as usize);
        for i in 0..count {
            let Ok(item) = env.get_object_array_element(&packs, i) else {
                return std::ptr::null_mut();
            };
            let item = JByteArray::from(item);
            imports.push(bytes(env, &item));
            let _ = env.delete_local_ref(item);
        }
        let json = string(env, &json);
        let result = read_state()
            .engine
            .manager
            .validate_restore(imports, &json)
            .and_then(|infos| serde_json::to_string(&infos).map_err(|e| e.to_string()));
        result_string(env, result)
    })
}

/// Forget every pack (before loading them again).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_reset(mut env: JNIEnv, _class: JClass) {
    jni_catch(&mut env, (), |_| {
        let mut state = write_state();
        state.engine = Engine::new();
        state.personal = None;
    });
}

/// Add a pack the APK ships with its index.json entry (call rebuild after adding). Returns its info
/// as JSON; a pack file that can't be read is listed with its problem.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_addBundled(
    mut env: JNIEnv,
    _class: JClass,
    entry: JString,
    pack: JByteArray,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let entry = string(env, &entry);
        let pack = bytes(env, &pack);
        let result = write_state().engine.add_bundled_entry(&entry, pack);
        result_string(env, result)
    })
}

/// Add a pack the user imported earlier. Damaged files are refused (and can be skipped).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_addImported(
    mut env: JNIEnv,
    _class: JClass,
    pack: JByteArray,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let pack = bytes(env, &pack);
        let result = write_state().engine.add_imported(pack);
        result_string(env, result)
    })
}

/// The saved state.json ("" for none).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_setState(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) {
    jni_catch(&mut env, (), |env| {
        let json = string(env, &json);
        let result = write_state().engine.set_state(&json);
        result_unit(env, result);
    });
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_state(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let json = read_state().engine.state();
        java_string(env, json)
    })
}

/// Load the packs in use again.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_rebuild(mut env: JNIEnv, _class: JClass) {
    jni_catch(&mut env, (), |_| {
        let mut state = write_state();
        state.engine.rebuild();
        state.personal = None;
    });
}

/// Every pack: info plus origin, removable, disabled, removed, active, problem.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_listPacks(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let list = read_state().engine.list();
        java_string(env, list)
    })
}

/// Packs in use that need `id`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_dependents(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let list = read_state().engine.dependents(&id);
        java_string(env, list)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_setDisabled(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    disabled: jboolean,
) {
    jni_catch(&mut env, (), |env| {
        let id = string(env, &id);
        let result = {
            let mut state = write_state();
            state.personal = None;
            state.engine.set_disabled(&id, disabled != 0)
        };
        result_unit(env, result);
    });
}

/// Returns "imported" (delete its file) or "bundled" (hidden until restored).
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_removePack(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let result = {
            let mut state = write_state();
            state.personal = None;
            state.engine.remove(&id)
        };
        result_string(env, result)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_restorePack(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) {
    jni_catch(&mut env, (), |env| {
        let id = string(env, &id);
        let result = {
            let mut state = write_state();
            state.personal = None;
            state.engine.restore(&id)
        };
        result_unit(env, result);
    });
}

/// What importing a file would do: {"packs":[{info…, status, replaces}], "needs_confirmation"}.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_planImport(
    mut env: JNIEnv,
    _class: JClass,
    file: JByteArray,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let file = bytes(env, &file);
        let result = read_state().engine.plan_import(&file);
        result_string(env, result)
    })
}

/// Import a file; returns the ids (JSON array) whose bytes the app must save.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_importPacks(
    mut env: JNIEnv,
    _class: JClass,
    file: JByteArray,
    confirmed: jboolean,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let file = bytes(env, &file);
        let result = {
            let mut state = write_state();
            state.personal = None;
            state.engine.import(&file, confirmed != 0)
        };
        result_string(env, result)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_importedBytes(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jbyteArray {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let Some(data) = read_state().engine.imported_bytes(&id) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&data)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

/// An installed pack as JSON (manifest facts with `active`, plus its projection when in use), or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_packJson(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let json = read_state().engine.pack_json(&id);
        optional_string(env, json)
    })
}

/// An input method in use: {"id","language","script","input_method":{…}}, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inputMethodJson(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let json = read_state()
            .engine
            .store()
            .input_method_json(&id)
            .map(|v| v.to_string());
        optional_string(env, json)
    })
}

/// Apply a direct-edit keystroke or backspace against `before`/`context` for `id`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_directEdit(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    before: JString,
    context: JString,
    input: JString,
    backspace: jboolean,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let before = string(env, &before);
        let context = string(env, &context);
        let input = string(env, &input);
        let result = read_state()
            .engine
            .direct_edit(&id, &before, &context, &input, backspace != 0);
        result_string(env, result)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_gesture(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    request: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let request = string(env, &request);
        let result = read_state().engine.gesture(&id, &request);
        result_string(env, result)
    })
}

/// The layout projection with CLDR digits, or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_layout(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &id);
        let json = read_state().engine.layout(&id);
        optional_string(env, json)
    })
}

/// The layout pack for a role (symbols, numeric, numeric_signed, decimal, decimal_signed, tel,
/// email, url, password), or null.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_layoutForRole(
    mut env: JNIEnv,
    _class: JClass,
    role: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let role = string(env, &role);
        let id = read_state().engine.layout_for_role(&role);
        optional_string(env, id)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_transliterate(
    mut env: JNIEnv,
    _class: JClass,
    transliteration_id: JString,
    input: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &transliteration_id);
        let input = string(env, &input);
        let output = read_state().engine.store().transliterate(&id, &input);
        java_string(env, output)
    })
}

#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_inputAlphabet(
    mut env: JNIEnv,
    _class: JClass,
    transliteration_id: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &transliteration_id);
        let alphabet = read_state().engine.store().input_alphabet(&id);
        java_string(env, alphabet)
    })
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
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let id = string(env, &input_method_id);
        let input = string(env, &input);
        let json = read_state()
            .engine
            .candidates(&id, &input, limit.max(1) as usize);
        java_string(env, json)
    })
}
