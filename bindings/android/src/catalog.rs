//! Registry catalog JNI exports: the core [`Catalog`] decides which version to offer, what an
//! install downloads, what has updates and how a language's packs are offered.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use serde::de::DeserializeOwned;
use transliterator::format::catalog::{Catalog, LanguageSetup, PackRef};

use crate::jni_helpers::{jni_catch, result_string, string};

fn parse<T: DeserializeOwned>(json: &str) -> Result<T, String> {
    serde_json::from_str(json).map_err(|e| e.to_string())
}

fn to_json(value: &impl serde::Serialize) -> Result<String, String> {
    serde_json::to_string(value).map_err(|e| e.to_string())
}

fn refs<'a>(entries: impl IntoIterator<Item = &'a transliterator::format::catalog::CatalogEntry>) -> Vec<PackRef> {
    entries.into_iter().map(|p| PackRef { id: p.id.clone(), version: p.version.clone() }).collect()
}

fn with_catalog(
    env: &mut JNIEnv,
    catalog: &JString,
    f: impl FnOnce(&Catalog) -> Result<String, String>,
) -> jstring {
    let raw = string(env, catalog);
    let result = Catalog::parse(raw.as_bytes()).and_then(|c| f(&c));
    result_string(env, result)
}

/// The newest stable `{id, version}` of every pack; refuses an invalid catalog.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_catalogLatest(
    mut env: JNIEnv,
    _class: JClass,
    catalog: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        with_catalog(env, &catalog, |c| to_json(&refs(c.latest())))
    })
}

/// The `{id, version}`s to download to install the newest versions of a JSON array of ids, given
/// the installed `{id, version}`s.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_catalogInstallPlan(
    mut env: JNIEnv,
    _class: JClass,
    catalog: JString,
    ids: JString,
    installed: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let ids = string(env, &ids);
        let installed = string(env, &installed);
        with_catalog(env, &catalog, |c| {
            let ids: Vec<String> = parse(&ids)?;
            let ids: Vec<&str> = ids.iter().map(String::as_str).collect();
            let installed: Vec<PackRef> = parse(&installed)?;
            to_json(&refs(c.install_plan(&ids, &installed)?))
        })
    })
}

/// Installed `{id, version}`s with a newer stable version: `[{id, installed, latest}]`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_catalogUpdates(
    mut env: JNIEnv,
    _class: JClass,
    catalog: JString,
    installed: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let installed = string(env, &installed);
        with_catalog(env, &catalog, |c| to_json(&c.updates(&parse::<Vec<PackRef>>(&installed)?)))
    })
}

/// A language's ways to type, add-ons and extras for its codes (JSON array), given the installed
/// `{id, version}`s.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_catalogLanguageSetup(
    mut env: JNIEnv,
    _class: JClass,
    catalog: JString,
    codes: JString,
    installed: JString,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let codes = string(env, &codes);
        let installed = string(env, &installed);
        with_catalog(env, &catalog, |c| {
            let codes: Vec<String> = parse(&codes)?;
            let codes: Vec<&str> = codes.iter().map(String::as_str).collect();
            to_json(&c.language_setup(&codes, &parse::<Vec<PackRef>>(&installed)?))
        })
    })
}

/// What the chosen ids (JSON array) mean for a language setup from `catalogLanguageSetup`:
/// `{more_words, applicable_add_ons, install_ids}`.
#[no_mangle]
pub extern "C" fn Java_in_unsigned_keyboard_Engine_languageSetupChoice(
    mut env: JNIEnv,
    _class: JClass,
    setup: JString,
    chosen: JString,
    more_words: jboolean,
) -> jstring {
    jni_catch(&mut env, std::ptr::null_mut(), |env| {
        let setup = string(env, &setup);
        let chosen = string(env, &chosen);
        let result = (|| {
            let setup: LanguageSetup = parse(&setup)?;
            let chosen: Vec<String> = parse(&chosen)?;
            let chosen: Vec<&str> = chosen.iter().map(String::as_str).collect();
            to_json(&serde_json::json!({
                "more_words": setup.more_words(&chosen),
                "applicable_add_ons": setup.applicable_add_ons(&chosen).iter().map(|a| &a.id).collect::<Vec<_>>(),
                "install_ids": setup.install_ids(&chosen, more_words != 0),
            }))
        })();
        result_string(env, result)
    })
}
