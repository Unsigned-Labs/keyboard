//! Real typing output of the bundled language data (`--features pack-sources`): the
//! transliteration misses found in the 2026-11-29 feature-gap check, and what the default bundle
//! must do without the optional share-alike packs.

use transliterator::format::container::{peek_manifest, write_zip};
use transliterator::format::index::IndexEntry;
use transliterator::format::{Manifest, MANIFEST};
use transliterator::{PackManager, PackStore};

fn zip_dir(dir: &std::path::Path) -> Vec<u8> {
    let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap();
    let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
    let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
    for file in &manifest.files {
        files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
    }
    write_zip(&files).unwrap()
}

/// Every default pack in `$UNSIGNED_PACK_SOURCES` through the same loader the apps use.
fn bundled_store() -> PackStore {
    store_with_extras(&[])
}

/// The default packs plus the named optional packs from `$UNSIGNED_PACK_SOURCES/extras`.
fn store_with_extras(extras: &[&str]) -> PackStore {
    let root = transliterator::format::sources::default_packs().unwrap_or_else(|e| panic!("{e}"));
    let extras_root = transliterator::format::sources::extra_packs().unwrap_or_else(|e| panic!("{e}"));
    let mut dirs: Vec<_> = std::fs::read_dir(&root).unwrap().flatten().map(|entry| entry.path()).collect();
    dirs.extend(extras.iter().map(|id| extras_root.join(id)));
    let mut manager = PackManager::new();
    for dir in dirs.into_iter().filter(|dir| dir.join(MANIFEST).is_file()) {
        let bytes = zip_dir(&dir);
        let manifest = peek_manifest(&bytes).unwrap();
        manager.add_bundled_entry(&IndexEntry::new(&manifest, format!("{}.zip", manifest.id), 0, String::new(), true), bytes);
    }
    manager.build_store()
}

/// What Space commits: the first candidate.
fn committed(store: &PackStore, method: &str, typed: &str) -> String {
    store.candidates(method, typed, 8).into_iter().next().map(|c| c.text).unwrap_or_default()
}

#[test]
fn native_key_styles_use_the_bundled_next_word_pairs() {
    let store = bundled_store();
    for (method, previous, expected) in [
        ("in.unsigned.input.as.native", "এক", vec!["নতুন", "বিশেষ", "বৃহৎ"]),
        ("in.unsigned.input.bn.native", "আমি", vec!["আমার", "জানি", "কি"]),
        ("in.unsigned.input.hi.native", "के", vec!["लिए", "साथ", "बाद"]),
    ] {
        assert_eq!(store.next_words(method, previous, &[], 3), expected, "{method}");
    }
}

#[test]
fn native_key_styles_complete_the_word_being_typed() {
    let store = store_with_extras(&[
        "in.unsigned.input.syl.native",
        "in.unsigned.layout.syl.native",
        "in.unsigned.dictionary.syl",
        "in.unsigned.input.ta.inscript",
        "in.unsigned.layout.ta.inscript",
        "in.unsigned.dictionary.ta",
    ]);
    for (method, typed, completion) in [
        ("in.unsigned.input.hi.native", "नमस्", "नमस्ते"),
        ("in.unsigned.input.syl.native", "ꠍꠤꠟ", "ꠍꠤꠟꠐꠤ"),
        ("in.unsigned.input.ta.inscript", "நா", "நான்"),
    ] {
        let candidates: Vec<_> = store.candidates(method, typed, 8).into_iter().map(|c| c.text).collect();
        assert_eq!(candidates.first().map(String::as_str), Some(typed), "{method}: Space keeps what was typed");
        assert!(candidates.iter().any(|c| c == completion), "{method} {typed}: {candidates:?}");
    }
}

#[test]
fn assamese_latin_moi_predicts_mur_without_learning() {
    assert_eq!(bundled_store().next_words("in.unsigned.input.as.latin", "moi", &[], 1), ["mur"]);
}

#[test]
fn bangla_informal_acho_keeps_the_spoken_final_vowel() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.bn.phonetic", "acho"), "আছো");
}

#[test]
fn assamese_lowercase_asa_reads_the_aspirated_s() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.as.phonetic", "asa"), "আছা");
}

#[test]
fn hindi_v_types_va_in_vidyalay() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.hi.phonetic", "vidyalay"), "विद्यालय");
}

#[test]
fn assamese_pao_gets_its_chandrabindu() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.as.phonetic", "pao"), "পাওঁ");
}

#[test]
fn assamese_a_for_the_inherent_o_finds_oxomiya() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.as.phonetic", "axomiya"), "অসমীয়া");
}

#[test]
fn assamese_kkh_types_khya_in_xikkha() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.as.phonetic", "xikkha"), "শিক্ষা");
}

#[test]
fn bangla_sh_for_sa_finds_bhalobashi() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.bn.phonetic", "bhalobashi"), "ভালবাসি");
}

#[test]
fn bangla_kkh_types_khya_in_shikkha() {
    assert_eq!(committed(&bundled_store(), "in.unsigned.input.bn.phonetic", "shikkha"), "শিক্ষা");
}

#[test]
fn words_typed_with_the_schemes_own_spelling_are_unchanged() {
    let store = bundled_store();
    for (method, typed, want) in [
        ("in.unsigned.input.as.phonetic", "moi", "মই"),
        ("in.unsigned.input.as.phonetic", "bhaxa", "ভাষা"),
        ("in.unsigned.input.as.phonetic", "oxomiya", "অসমীয়া"),
        ("in.unsigned.input.bn.phonetic", "ami", "আমি"),
        ("in.unsigned.input.bn.phonetic", "tomake", "তোমাকে"),
        ("in.unsigned.input.bn.phonetic", "bangla", "বাংলা"),
        ("in.unsigned.input.hi.phonetic", "namaste", "नमस्ते"),
        ("in.unsigned.input.hi.phonetic", "bhasha", "भाषा"),
    ] {
        assert_eq!(committed(&store, method, typed), want, "{method} {typed}");
    }
}
