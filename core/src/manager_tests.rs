use unsigned_resource_format::container::{build_pack, read_zip, write_zip};
use unsigned_resource_format::{Manifest, Requirement};

use super::*;
use crate::testing::{all_ids, pack};

const UNREMOVABLE: &[&str] = &[
    "in.unsigned.layout.qwerty",
    "in.unsigned.layout.symbols",
    "in.unsigned.theme.light",
    "in.unsigned.emoji",
    "in.unsigned.cldr",
];

fn bundled() -> PackManager {
    let mut manager = PackManager::new();
    for id in all_ids() {
        manager.add_bundled(pack(&id), !UNREMOVABLE.contains(&id.as_str())).unwrap();
    }
    manager
}

fn listed<'a>(list: &'a [ListedPack], id: &str) -> &'a ListedPack {
    list.iter().find(|p| p.info.id == id).unwrap_or_else(|| panic!("{id} not listed"))
}

/// A copy of a bundled pack with an edited manifest, rebuilt so its hashes are right.
fn edited(id: &str, edit: impl FnOnce(&mut Manifest)) -> Vec<u8> {
    let mut files = read_zip(&pack(id)).unwrap();
    let mut manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
    edit(&mut manifest);
    let payload: Vec<(String, Vec<u8>)> = manifest.files.iter().map(|f| (f.path.clone(), files[&f.path].clone())).collect();
    build_pack(manifest, payload).unwrap().1
}

#[test]
fn backup_validation_is_isolated_and_refuses_missing_dependencies() {
    let manager = bundled();
    let before = manager.state_json();
    let incoming = edited("in.unsigned.input.en", |m| {
        m.id = "org.example.input.backup".into();
        m.requires.push(Requirement { id: "org.example.missing".into(), version: "^1.0.0".into(), optional: false });
    });
    assert!(manager.validate_restore(vec![incoming], &before).unwrap_err().contains("org.example.missing"));
    assert_eq!(manager.state_json(), before);
    assert_eq!(manager.imported_ids(), Vec::<String>::new());
}

#[test]
fn backup_restores_disabled_state_without_changing_live_state() {
    let manager = bundled();
    let incoming = edited("in.unsigned.theme.dark", |m| { m.id = "org.example.theme.backup".into(); });
    let mut state = PackState::new();
    state.disabled.insert("org.example.theme.backup".into());
    let infos = manager.validate_restore(vec![incoming], &serde_json::to_string(&state).unwrap()).unwrap();
    assert_eq!(infos.iter().map(|i| i.id.as_str()).collect::<Vec<_>>(), vec!["org.example.theme.backup"]);
    assert_eq!(manager.state(), &PackState::new());
    assert_eq!(manager.imported_ids(), Vec::<String>::new());
}

#[test]
fn backup_refuses_duplicate_ids_and_protected_defaults() {
    let manager = bundled();
    let incoming = edited("in.unsigned.theme.dark", |m| { m.id = "org.example.theme.backup".into(); });
    assert_eq!(manager.validate_restore(vec![incoming.clone(), incoming], &manager.state_json()).unwrap_err(), "duplicate imported pack id");
    let mut state = PackState::new();
    state.disabled.insert("in.unsigned.layout.qwerty".into());
    assert_eq!(manager.validate_restore(vec![], &serde_json::to_string(&state).unwrap()).unwrap_err(), "in.unsigned.layout.qwerty is a protected default");
    assert_eq!(manager.state(), &PackState::new());
}

#[test]
fn backup_nested_pack_expansion_is_bounded_across_the_complete_set() {
    let manager = bundled();
    let mut files = read_zip(&pack("in.unsigned.theme.dark")).unwrap();
    let manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
    let mut payload: Vec<(String, Vec<u8>)> = files.into_iter().collect();
    payload.push(("padding.txt".into(), vec![0; 27 * 1024 * 1024]));
    let mut imports = Vec::new();
    for index in 0..5 {
        let mut m = manifest.clone();
        m.id = format!("org.example.theme.backup{index}");
        imports.push(build_pack(m, payload.clone()).unwrap().1);
    }
    assert_eq!(manager.validate_restore(imports, &manager.state_json()).unwrap_err(), "backup packs exceed 128 MiB expanded");
    assert_eq!(manager.imported_ids(), Vec::<String>::new());
    assert_eq!(manager.state(), &PackState::new());
}

#[test]
fn every_bundled_pack_loads_without_problems() {
    let mut manager = bundled();
    let store = manager.build_store();
    let list = manager.list();
    assert_eq!(list.len(), all_ids().len());
    for p in &list {
        assert!(p.active && p.problem.is_none(), "{}: {:?}", p.info.id, p.problem);
    }
    assert_eq!(store.convert("in.unsigned.input.as.phonetic", "moi nodi"), "মই নদী");
}

#[test]
fn unremovable_packs_cannot_be_switched_off_or_removed() {
    let mut manager = bundled();
    let error = manager.set_disabled("in.unsigned.layout.qwerty", true).unwrap_err();
    assert_eq!(error, "in.unsigned.layout.qwerty is part of the keyboard and can't be switched off");
    let error = manager.remove("in.unsigned.layout.qwerty").unwrap_err();
    assert_eq!(error, "in.unsigned.layout.qwerty is part of the keyboard and can't be removed");
    let list = manager.list();
    assert!(!listed(&list, "in.unsigned.layout.qwerty").removable);
    assert!(listed(&list, "in.unsigned.input.en").removable);
    assert_eq!(manager.state(), &PackState::new());
}

#[test]
fn saved_state_cannot_hide_the_unremovable_base_layout() {
    let mut manager = bundled();
    manager.set_state_json(r#"{"format":"unsigned-keyboard-pack-state","version":1,"removed":["in.unsigned.layout.qwerty"],"disabled":["in.unsigned.layout.qwerty"]}"#).unwrap();
    let store = manager.build_store();
    assert!(store.get("in.unsigned.layout.qwerty").is_some());
    let list = manager.list();
    let base = listed(&list, "in.unsigned.layout.qwerty");
    assert!(!base.disabled);
    assert!(!base.removed);
    assert!(base.active);
}

#[test]
fn removing_a_required_scheme_is_refused_without_changing_live_packs() {
    let mut manager = bundled();
    let before = manager.state_json();
    assert!(manager.remove("in.unsigned.transliteration.as").unwrap_err().contains("required"));
    assert_eq!(manager.state_json(), before);
    assert!(manager.build_store().get("in.unsigned.input.as.phonetic").is_some());
    manager.set_disabled("in.unsigned.input.as.phonetic", true).unwrap();
    assert_eq!(manager.remove("in.unsigned.transliteration.as").unwrap(), Origin::Bundled);
}

#[test]
fn switching_off_a_scheme_hides_the_methods_that_need_it_until_it_is_back() {
    let mut manager = bundled();
    manager.build_store();
    let dependents: Vec<String> = manager.dependents("in.unsigned.transliteration.as").into_iter().map(|p| p.id).collect();
    assert_eq!(dependents, ["in.unsigned.input.as.phonetic"]);
    manager.set_disabled("in.unsigned.transliteration.as", true).unwrap();
    let store = manager.build_store();
    assert!(store.get("in.unsigned.input.as.phonetic").is_none());
    assert!(store.get("in.unsigned.transliteration.as").is_none());
    assert!(store.get("in.unsigned.input.as.native").is_some(), "other Assamese styles stay");
    let list = manager.list();
    assert!(listed(&list, "in.unsigned.transliteration.as").disabled);
    assert_eq!(
        listed(&list, "in.unsigned.input.as.phonetic").problem.as_deref(),
        Some("needs in.unsigned.transliteration.as, which is switched off")
    );
    manager.set_disabled("in.unsigned.transliteration.as", false).unwrap();
    let store = manager.build_store();
    assert_eq!(store.convert("in.unsigned.input.as.phonetic", "nodi"), "নদী");
}

#[test]
fn switching_off_a_word_list_keeps_the_typing_style_without_suggestions() {
    let mut manager = bundled();
    manager.set_disabled("in.unsigned.dictionary.as", true).unwrap();
    let store = manager.build_store();
    let candidates: Vec<String> = store.candidates("in.unsigned.input.as.phonetic", "nodi", 8).into_iter().map(|c| c.text).collect();
    // Just the exact transliteration (o is the inherent vowel) and the Latin input.
    assert_eq!(candidates, ["নদি", "nodi"]);
    assert!(listed(&manager.list(), "in.unsigned.input.as.phonetic").problem.is_none());
}

#[test]
fn removed_bundled_packs_stay_removed_in_the_state_until_restored() {
    let mut manager = bundled();
    assert_eq!(manager.remove("in.unsigned.input.hi.phonetic").unwrap(), Origin::Bundled);
    let store = manager.build_store();
    assert!(store.get("in.unsigned.input.hi.phonetic").is_none());
    let state = manager.state_json();
    let mut updated_app = bundled();
    updated_app.set_state_json(&state).unwrap();
    updated_app.build_store();
    let list = updated_app.list();
    let removed = listed(&list, "in.unsigned.input.hi.phonetic");
    assert!(removed.removed && !removed.active);
    updated_app.restore("in.unsigned.input.hi.phonetic").unwrap();
    assert!(updated_app.build_store().get("in.unsigned.input.hi.phonetic").is_some());
    assert_eq!(updated_app.restore("in.unsigned.input.hi.phonetic").unwrap_err(), "in.unsigned.input.hi.phonetic isn't a removed pack");
}

#[test]
fn a_state_file_of_another_format_is_refused() {
    let mut manager = bundled();
    assert!(manager.set_state_json(r#"{"removed": []}"#).is_err());
    assert!(manager.set_state_json(r#"{"format": "something-else", "version": 1}"#).is_err());
    manager.set_state_json(r#"{"format": "unsigned-keyboard-pack-state", "version": 1, "disabled": ["in.unsigned.kaomoji"]}"#).unwrap();
    assert!(manager.build_store().kaomoji().is_empty());
}

#[test]
fn importing_a_new_pack_needs_no_confirmation_and_loads() {
    let mut manager = bundled();
    let bytes = edited("in.unsigned.input.as.latin", |m| {
        m.id = "org.example.input.as.typewriter".into();
        m.name = "অসমীয়া (Typewriter)".into();
    });
    let plan = manager.plan_import(&bytes).unwrap();
    assert_eq!(plan.packs[0].status, ImportStatus::New);
    assert!(!plan.needs_confirmation);
    assert_eq!(manager.import(&bytes, false).unwrap(), ["org.example.input.as.typewriter"]);
    assert_eq!(manager.imported_bytes("org.example.input.as.typewriter"), Some(bytes.as_slice()));
    let store = manager.build_store();
    assert!(store.get("org.example.input.as.typewriter").is_some());
    let list = manager.list();
    let imported = listed(&list, "org.example.input.as.typewriter");
    assert_eq!(imported.origin, Origin::Imported);
    assert!(imported.active && !imported.replaces_bundled);
}

#[test]
fn reimporting_the_same_pack_changes_nothing() {
    let manager = bundled();
    let plan = manager.plan_import(&pack("in.unsigned.input.en")).unwrap();
    assert_eq!(plan.packs[0].status, ImportStatus::Same);
    assert!(!plan.needs_confirmation);
}

#[test]
fn a_newer_version_replaces_the_bundled_copy_after_confirmation_and_removing_it_restores_the_bundled_one() {
    let mut manager = bundled();
    let bytes = edited("in.unsigned.input.en", |m| {
        m.version = "1.1.0".into();
        m.input_method.as_mut().unwrap().short_label = Some("E".into());
    });
    let plan = manager.plan_import(&bytes).unwrap();
    assert_eq!((plan.packs[0].status, plan.packs[0].replaces.as_deref()), (ImportStatus::Upgrade, Some("1.0.0")));
    assert!(plan.needs_confirmation);
    assert_eq!(manager.import(&bytes, false).unwrap_err(), "confirm replacing installed packs");
    manager.import(&bytes, true).unwrap();
    let store = manager.build_store();
    assert_eq!(store.get("in.unsigned.input.en").unwrap().manifest.version, "1.1.0");
    assert!(listed(&manager.list(), "in.unsigned.input.en").replaces_bundled);
    assert_eq!(manager.remove("in.unsigned.input.en").unwrap(), Origin::Imported);
    assert_eq!(manager.build_store().get("in.unsigned.input.en").unwrap().manifest.version, "1.0.0");
}

#[test]
fn an_older_version_is_refused() {
    let manager = bundled();
    let bytes = edited("in.unsigned.input.en", |m| m.version = "0.9.0".into());
    assert_eq!(manager.plan_import(&bytes).unwrap_err(), "a newer version (1.0.0) of English is already installed");
}

#[test]
fn a_pack_whose_file_was_changed_is_refused_with_the_file_named() {
    let manager = bundled();
    let mut files = read_zip(&pack("in.unsigned.transliteration.as")).unwrap();
    let scheme = String::from_utf8(files.remove("scheme.json").unwrap()).unwrap().replacen("\"k\"", "\"q\"", 1);
    let tampered = write_zip(&[("pack.json".into(), files.remove("pack.json").unwrap()), ("scheme.json".into(), scheme.into_bytes())]).unwrap();
    let error = manager.plan_import(&tampered).unwrap_err();
    assert!(error.starts_with("scheme.json: content doesn't match pack.json (SHA-256 "), "{error}");
    assert!(error.ends_with("the file is damaged or was changed"), "{error}");
}

#[test]
fn a_pack_whose_required_pack_is_missing_is_refused() {
    let manager = bundled();
    let bytes = edited("in.unsigned.input.as.phonetic", |m| {
        m.id = "org.example.input.as.other".into();
        m.input_method.as_mut().unwrap().transliteration = Some("org.example.transliteration.as".into());
        m.requires[1] = Requirement { id: "org.example.transliteration.as".into(), version: "^1.0.0".into(), optional: false };
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "অসমীয়া (ফ'নেটিক) can't be used: needs org.example.transliteration.as, which isn't installed"
    );
}

#[test]
fn a_required_version_out_of_range_is_refused() {
    let manager = bundled();
    let bytes = edited("in.unsigned.input.en", |m| {
        m.id = "org.example.input.en".into();
        m.requires[0].version = "^2.0.0".into();
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "English can't be used: needs in.unsigned.layout.qwerty ^2.0.0, but version 1.0.0 is installed"
    );
}

#[test]
fn an_input_method_whose_parts_do_not_fit_is_refused() {
    let manager = bundled();
    let bytes = edited("in.unsigned.input.as.phonetic", |m| {
        m.id = "org.example.input.hi.bad".into();
        m.language = Some("hi".into());
        m.script = Some("Deva".into());
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "অসমীয়া (ফ'নেটিক) can't be used: the scheme in.unsigned.transliteration.as is for another language or script"
    );
}

#[test]
fn an_id_used_by_another_kind_is_refused() {
    let manager = bundled();
    let bytes = edited("in.unsigned.kaomoji", |m| m.id = "in.unsigned.dictionary.en".into());
    assert_eq!(manager.plan_import(&bytes).unwrap_err(), "in.unsigned.dictionary.en is already used by a different kind of pack");
}

#[test]
fn a_zip_of_packs_imports_them_together() {
    let mut manager = bundled();
    let scheme = edited("in.unsigned.transliteration.as", |m| m.id = "org.example.transliteration.as".into());
    let method = edited("in.unsigned.input.as.phonetic", |m| {
        m.id = "org.example.input.as.other".into();
        m.input_method.as_mut().unwrap().transliteration = Some("org.example.transliteration.as".into());
        m.requires[1] = Requirement { id: "org.example.transliteration.as".into(), version: "^1.0.0".into(), optional: false };
    });
    let bundle = write_zip(&[("method.zip".into(), method), ("scheme.zip".into(), scheme)]).unwrap();
    let plan = manager.plan_import(&bundle).unwrap();
    assert_eq!(plan.packs.len(), 2);
    let mut ids = manager.import(&bundle, false).unwrap();
    ids.sort();
    assert_eq!(ids, ["org.example.input.as.other", "org.example.transliteration.as"]);
    assert_eq!(manager.build_store().convert("org.example.input.as.other", "nodi"), "নদী");
    assert_eq!(manager.imported_ids().len(), 2);
}

#[test]
fn a_file_that_is_not_a_pack_is_refused() {
    let manager = bundled();
    assert!(manager.plan_import(b"{\"format_version\": 1}").unwrap_err().starts_with("not a pack file:"));
}

#[test]
fn a_damaged_import_on_disk_is_skipped_at_start() {
    let mut manager = bundled();
    assert!(manager.add_imported(b"not a zip".to_vec()).is_err());
    assert!(manager.build_store().get("in.unsigned.input.en").is_some());
}

#[test]
fn voice_models_are_not_imported_into_the_typing_store() {
    let mut model = 0x6767_6d6cu32.to_le_bytes().to_vec();
    for value in [51865i32, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1008] {
        model.extend_from_slice(&value.to_le_bytes());
    }
    let mut manifest: Manifest = serde_json::from_value(serde_json::json!({
        "format_version": 2, "id": "org.example.voice", "kind": "speech_to_text", "version": "1.0.0",
        "name": "Voice", "license": "MIT", "engine": {"abi": 1},
        "speech_to_text": {"format": "whisper.cpp-ggml", "languages": ["en"]}
    })).unwrap();
    manifest.files = vec![];
    let bytes = build_pack(manifest, vec![("model.bin".into(), model)]).unwrap().1;
    let mut manager = bundled();
    let before = manager.state_json();
    assert!(manager.plan_import(&bytes).unwrap_err().contains("voice model"));
    assert!(manager.import(&bytes, true).is_err());
    assert!(manager.add_imported(bytes).is_err());
    assert_eq!(manager.state_json(), before);
}

#[test]
fn translation_models_are_not_imported_into_the_typing_store() {
    let mut model = 6u32.to_le_bytes().to_vec();
    model.extend_from_slice(&16u16.to_le_bytes());
    model.extend_from_slice(b"TransformerSpec\0");
    let vocabulary = br#"["<s>", "<blank>", "</s>", "<unk>", "eng_Latn", "hin_Deva"]"#.to_vec();
    let mut manifest: Manifest = serde_json::from_value(serde_json::json!({
        "format_version": 2, "id": "org.example.translate", "kind": "translation", "version": "1.0.0",
        "name": "Translate", "license": "MIT", "engine": {"abi": 1},
        "translation": {"format": "ctranslate2", "preprocessing": "indictrans2", "source_languages": ["en"], "target_languages": ["hi"]}
    })).unwrap();
    manifest.files = vec![];
    let files = vec![
        ("model.bin".into(), model),
        ("config.json".into(), br#"{"add_source_eos": true, "decoder_start_token": "</s>"}"#.to_vec()),
        ("source_vocabulary.json".into(), vocabulary.clone()),
        ("target_vocabulary.json".into(), vocabulary),
        ("source.spm".into(), b"spm".to_vec()),
        ("target.spm".into(), b"spm".to_vec()),
    ];
    let bytes = build_pack(manifest, files).unwrap().1;
    let mut manager = bundled();
    let before = manager.state_json();
    assert_eq!(manager.plan_import(&bytes).unwrap_err(), "Translate is a translation model; install it from translation settings");
    assert!(manager.import(&bytes, true).is_err());
    assert_eq!(manager.add_imported(bytes).unwrap_err().to_string(), "kind: translation models are not typing packs");
    assert_eq!(manager.state_json(), before);
}
