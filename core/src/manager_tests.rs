use unsigned_resource_format::container::{build_pack, read_zip, write_zip};
use unsigned_resource_format::{Manifest, Requirement};

use super::*;
use crate::testing::{fixture as pack, fixture_ids as all_ids, index_entry};

const UNREMOVABLE: &[&str] = &["org.example.layout.letters", "org.example.theme.light"];

/// The synthetic fixture packs (fixtures/packs), bundled the way the apps bundle theirs.
fn bundled() -> PackManager {
    let mut manager = PackManager::new();
    for id in all_ids() {
        let bytes = pack(&id);
        manager.add_bundled_entry(&index_entry(&bytes, !UNREMOVABLE.contains(&id.as_str())), bytes);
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
    let incoming = edited("org.example.input.latin", |m| {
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
    let incoming = edited("org.example.theme.dark", |m| { m.id = "org.example.theme.backup".into(); });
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
    let incoming = edited("org.example.theme.dark", |m| { m.id = "org.example.theme.backup".into(); });
    assert_eq!(manager.validate_restore(vec![incoming.clone(), incoming], &manager.state_json()).unwrap_err(), "duplicate imported pack id");
    let mut state = PackState::new();
    state.disabled.insert("org.example.layout.letters".into());
    assert_eq!(manager.validate_restore(vec![], &serde_json::to_string(&state).unwrap()).unwrap_err(), "org.example.layout.letters is a protected default");
    assert_eq!(manager.state(), &PackState::new());
}

#[test]
fn backup_nested_pack_expansion_is_bounded_across_the_complete_set() {
    let manager = bundled();
    let mut files = read_zip(&pack("org.example.theme.dark")).unwrap();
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
    assert_eq!(store.convert("org.example.input.toy", "kaman nok"), "कमन नोक");
}

#[test]
fn unremovable_packs_cannot_be_switched_off_or_removed() {
    let mut manager = bundled();
    let error = manager.set_disabled("org.example.layout.letters", true).unwrap_err();
    assert_eq!(error, "org.example.layout.letters is part of the keyboard and can't be switched off");
    let error = manager.remove("org.example.layout.letters").unwrap_err();
    assert_eq!(error, "org.example.layout.letters is part of the keyboard and can't be removed");
    let list = manager.list();
    assert!(!listed(&list, "org.example.layout.letters").removable);
    assert!(listed(&list, "org.example.input.latin").removable);
    assert_eq!(manager.state(), &PackState::new());
}

#[test]
fn saved_state_cannot_hide_the_unremovable_base_layout() {
    let mut manager = bundled();
    manager.set_state_json(r#"{"format":"unsigned-keyboard-pack-state","version":1,"removed":["org.example.layout.letters"],"disabled":["org.example.layout.letters"]}"#).unwrap();
    let store = manager.build_store();
    assert!(store.get("org.example.layout.letters").is_some());
    let list = manager.list();
    let base = listed(&list, "org.example.layout.letters");
    assert!(!base.disabled);
    assert!(!base.removed);
    assert!(base.active);
}

#[test]
fn removing_a_required_scheme_is_refused_without_changing_live_packs() {
    let mut manager = bundled();
    let before = manager.state_json();
    assert!(manager.remove("org.example.transliteration.toy").unwrap_err().contains("required"));
    assert_eq!(manager.state_json(), before);
    assert!(manager.build_store().get("org.example.input.toy").is_some());
    manager.set_disabled("org.example.input.toy", true).unwrap();
    assert_eq!(manager.remove("org.example.transliteration.toy").unwrap(), Origin::Bundled);
}

#[test]
fn switching_off_a_scheme_hides_the_methods_that_need_it_until_it_is_back() {
    let mut manager = bundled();
    manager.build_store();
    let dependents: Vec<String> = manager.dependents("org.example.transliteration.toy").into_iter().map(|p| p.id).collect();
    assert_eq!(dependents, ["org.example.input.toy"]);
    manager.set_disabled("org.example.transliteration.toy", true).unwrap();
    let store = manager.build_store();
    assert!(store.get("org.example.input.toy").is_none());
    assert!(store.get("org.example.transliteration.toy").is_none());
    assert!(store.get("org.example.input.latin").is_some(), "styles without the scheme stay");
    let list = manager.list();
    assert!(listed(&list, "org.example.transliteration.toy").disabled);
    assert_eq!(
        listed(&list, "org.example.input.toy").problem.as_deref(),
        Some("needs org.example.transliteration.toy, which is switched off")
    );
    manager.set_disabled("org.example.transliteration.toy", false).unwrap();
    let store = manager.build_store();
    assert_eq!(store.convert("org.example.input.toy", "kaman"), "कमन");
}

#[test]
fn switching_off_a_word_list_keeps_the_typing_style_without_suggestions() {
    let mut manager = bundled();
    manager.set_disabled("org.example.dictionary.toy", true).unwrap();
    let store = manager.build_store();
    let candidates: Vec<String> = store.candidates("org.example.input.toy", "kam", 8).into_iter().map(|c| c.text).collect();
    // Just the exact transliteration and the Latin input; no completion such as कमन.
    assert_eq!(candidates, ["कम", "kam"]);
    assert!(listed(&manager.list(), "org.example.input.toy").problem.is_none());
}

#[test]
fn removed_bundled_packs_stay_removed_in_the_state_until_restored() {
    let mut manager = bundled();
    assert_eq!(manager.remove("org.example.input.latin").unwrap(), Origin::Bundled);
    let store = manager.build_store();
    assert!(store.get("org.example.input.latin").is_none());
    let state = manager.state_json();
    let mut updated_app = bundled();
    updated_app.set_state_json(&state).unwrap();
    updated_app.build_store();
    let list = updated_app.list();
    let removed = listed(&list, "org.example.input.latin");
    assert!(removed.removed && !removed.active);
    updated_app.restore("org.example.input.latin").unwrap();
    assert!(updated_app.build_store().get("org.example.input.latin").is_some());
    assert_eq!(updated_app.restore("org.example.input.latin").unwrap_err(), "org.example.input.latin isn't a removed pack");
}

#[test]
fn a_state_file_of_another_format_is_refused() {
    let mut manager = bundled();
    assert!(manager.set_state_json(r#"{"removed": []}"#).is_err());
    assert!(manager.set_state_json(r#"{"format": "something-else", "version": 1}"#).is_err());
    manager.set_state_json(r#"{"format": "unsigned-keyboard-pack-state", "version": 1, "disabled": ["org.example.kaomoji"]}"#).unwrap();
    assert!(manager.build_store().kaomoji().is_empty());
}

#[test]
fn importing_a_new_pack_needs_no_confirmation_and_loads() {
    let mut manager = bundled();
    let bytes = edited("org.example.input.toy", |m| {
        m.id = "org.example.input.toy.second".into();
        m.name = "Toy second (fixture)".into();
    });
    let plan = manager.plan_import(&bytes).unwrap();
    assert_eq!(plan.packs[0].status, ImportStatus::New);
    assert!(!plan.needs_confirmation);
    assert_eq!(manager.import(&bytes, false).unwrap(), ["org.example.input.toy.second"]);
    assert_eq!(manager.imported_bytes("org.example.input.toy.second"), Some(bytes.as_slice()));
    let store = manager.build_store();
    assert!(store.get("org.example.input.toy.second").is_some());
    let list = manager.list();
    let imported = listed(&list, "org.example.input.toy.second");
    assert_eq!(imported.origin, Origin::Imported);
    assert!(imported.active && !imported.replaces_bundled);
}

#[test]
fn reimporting_the_same_pack_changes_nothing() {
    let manager = bundled();
    let plan = manager.plan_import(&pack("org.example.input.latin")).unwrap();
    assert_eq!(plan.packs[0].status, ImportStatus::Same);
    assert!(!plan.needs_confirmation);
}

#[test]
fn a_newer_version_replaces_the_bundled_copy_after_confirmation_and_removing_it_restores_the_bundled_one() {
    let mut manager = bundled();
    let bytes = edited("org.example.input.latin", |m| {
        m.version = "1.1.0".into();
        m.input_method.as_mut().unwrap().short_label = Some("E".into());
    });
    let plan = manager.plan_import(&bytes).unwrap();
    assert_eq!((plan.packs[0].status, plan.packs[0].replaces.as_deref()), (ImportStatus::Upgrade, Some("1.0.0")));
    assert!(plan.needs_confirmation);
    assert_eq!(manager.import(&bytes, false).unwrap_err(), "confirm replacing installed packs");
    manager.import(&bytes, true).unwrap();
    let store = manager.build_store();
    assert_eq!(store.get("org.example.input.latin").unwrap().manifest.version, "1.1.0");
    assert!(listed(&manager.list(), "org.example.input.latin").replaces_bundled);
    assert_eq!(manager.remove("org.example.input.latin").unwrap(), Origin::Imported);
    assert_eq!(manager.build_store().get("org.example.input.latin").unwrap().manifest.version, "1.0.0");
}

#[test]
fn an_older_version_is_refused() {
    let manager = bundled();
    let bytes = edited("org.example.input.latin", |m| m.version = "0.9.0".into());
    assert_eq!(manager.plan_import(&bytes).unwrap_err(), "a newer version (1.0.0) of Latin (fixture) is already installed");
}

#[test]
fn a_pack_whose_file_was_changed_is_refused_with_the_file_named() {
    let manager = bundled();
    let mut files = read_zip(&pack("org.example.transliteration.toy")).unwrap();
    let scheme = String::from_utf8(files.remove("scheme.json").unwrap()).unwrap().replacen("\"k\"", "\"q\"", 1);
    let tampered = write_zip(&[("pack.json".into(), files.remove("pack.json").unwrap()), ("scheme.json".into(), scheme.into_bytes())]).unwrap();
    let error = manager.plan_import(&tampered).unwrap_err();
    assert!(error.starts_with("scheme.json: content doesn't match pack.json (SHA-256 "), "{error}");
    assert!(error.ends_with("the file is damaged or was changed"), "{error}");
}

#[test]
fn a_pack_whose_required_pack_is_missing_is_refused() {
    let manager = bundled();
    let bytes = edited("org.example.input.toy", |m| {
        m.id = "org.example.input.toy.other".into();
        m.input_method.as_mut().unwrap().transliteration = Some("org.example.transliteration.other".into());
        m.requires[1] = Requirement { id: "org.example.transliteration.other".into(), version: "^1.0.0".into(), optional: false };
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "Toy phonetic (fixture) can't be used: needs org.example.transliteration.other, which isn't installed"
    );
}

#[test]
fn a_required_version_out_of_range_is_refused() {
    let manager = bundled();
    let bytes = edited("org.example.input.latin", |m| {
        m.id = "org.example.input.latin.other".into();
        m.requires[0].version = "^2.0.0".into();
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "Latin (fixture) can't be used: needs org.example.layout.letters ^2.0.0, but version 1.0.0 is installed"
    );
}

#[test]
fn a_secondary_word_list_must_be_a_word_list_in_the_same_script() {
    let manager = bundled();
    let other_script = edited("org.example.input.roman", |m| {
        m.id = "org.example.input.roman.bad".into();
        m.requires.push(Requirement { id: "org.example.dictionary.toy".into(), version: "^1.0.0".into(), optional: true });
        m.input_method.as_mut().unwrap().secondary_dictionaries = vec!["org.example.dictionary.toy".into()];
    });
    assert_eq!(
        manager.plan_import(&other_script).unwrap_err(),
        "Romanized (fixture) can't be used: the secondary word list org.example.dictionary.toy is in another script"
    );
    let not_a_list = edited("org.example.input.roman", |m| {
        m.id = "org.example.input.roman.bad".into();
        m.requires.push(Requirement { id: "org.example.kaomoji".into(), version: "^1.0.0".into(), optional: true });
        m.input_method.as_mut().unwrap().secondary_dictionaries = vec!["org.example.kaomoji".into()];
    });
    assert_eq!(
        manager.plan_import(&not_a_list).unwrap_err(),
        "Romanized (fixture) can't be used: org.example.kaomoji isn't a word list"
    );
}

#[test]
fn an_input_method_whose_parts_do_not_fit_is_refused() {
    let manager = bundled();
    let bytes = edited("org.example.input.toy", |m| {
        m.id = "org.example.input.bad".into();
        m.language = Some("bn".into());
        m.script = Some("Beng".into());
    });
    assert_eq!(
        manager.plan_import(&bytes).unwrap_err(),
        "Toy phonetic (fixture) can't be used: the scheme org.example.transliteration.toy is for another language or script"
    );
}

#[test]
fn an_id_used_by_another_kind_is_refused() {
    let manager = bundled();
    let bytes = edited("org.example.kaomoji", |m| m.id = "org.example.dictionary.latin".into());
    assert_eq!(manager.plan_import(&bytes).unwrap_err(), "org.example.dictionary.latin is already used by a different kind of pack");
}

#[test]
fn a_zip_of_packs_imports_them_together() {
    let mut manager = bundled();
    let scheme = edited("org.example.transliteration.toy", |m| m.id = "org.example.transliteration.other".into());
    let method = edited("org.example.input.toy", |m| {
        m.id = "org.example.input.toy.other".into();
        m.input_method.as_mut().unwrap().transliteration = Some("org.example.transliteration.other".into());
        m.requires[1] = Requirement { id: "org.example.transliteration.other".into(), version: "^1.0.0".into(), optional: false };
    });
    let bundle = write_zip(&[("method.zip".into(), method), ("scheme.zip".into(), scheme)]).unwrap();
    let plan = manager.plan_import(&bundle).unwrap();
    assert_eq!(plan.packs.len(), 2);
    let mut ids = manager.import(&bundle, false).unwrap();
    ids.sort();
    assert_eq!(ids, ["org.example.input.toy.other", "org.example.transliteration.other"]);
    assert_eq!(manager.build_store().convert("org.example.input.toy.other", "kaman"), "कमन");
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
    assert!(manager.build_store().get("org.example.input.latin").is_some());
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

/// The fixture packs as an app's `index.json` lists them, with `broken` replaced by other bytes.
fn bundled_with(broken: &str, bytes: Vec<u8>) -> PackManager {
    let mut manager = PackManager::new();
    for id in all_ids() {
        let entry = index_entry(&pack(&id), !UNREMOVABLE.contains(&id.as_str()));
        let file = if id == broken { bytes.clone() } else { pack(&id) };
        assert_eq!(manager.add_bundled_entry(&entry, file).id, id);
    }
    manager
}

/// A copy of a pack whose pack.json has a field this version doesn't know, as a newer packtool writes.
fn newer_format(id: &str) -> Vec<u8> {
    let mut files = read_zip(&pack(id)).unwrap();
    let mut manifest: serde_json::Value = serde_json::from_slice(&files["pack.json"]).unwrap();
    manifest["future_field"] = "added later".into();
    files.insert("pack.json".into(), serde_json::to_vec(&manifest).unwrap());
    write_zip(&files.into_iter().collect::<Vec<_>>()).unwrap()
}

#[test]
fn a_bundled_pack_of_a_newer_format_is_listed_with_its_problem_while_the_others_load() {
    let mut manager = bundled_with("org.example.dictionary.latin", newer_format("org.example.dictionary.latin"));
    let store = manager.build_store();
    let list = manager.list();
    assert_eq!(list.len(), all_ids().len());
    let broken = listed(&list, "org.example.dictionary.latin");
    assert!(!broken.active && broken.removable && broken.origin == Origin::Bundled);
    assert!(broken.problem.as_deref().unwrap().contains("unknown field `future_field`"), "{:?}", broken.problem);
    assert_eq!(broken.info.name, "Latin dictionary (fixture)");
    let method = listed(&list, "org.example.input.latin");
    assert!(method.active && method.problem.is_none());
    assert!(store.get("org.example.dictionary.latin").is_none());
    assert_eq!(store.convert("org.example.input.toy", "kaman nok"), "कमन नोक");
}

#[test]
fn a_damaged_bundled_file_can_be_removed_restored_and_replaced_by_an_import() {
    let mut manager = bundled_with("org.example.kaomoji", b"not a zip".to_vec());
    manager.build_store();
    assert!(listed(&manager.list(), "org.example.kaomoji").problem.as_deref().unwrap().starts_with("not a pack file:"));
    assert_eq!(manager.remove("org.example.kaomoji").unwrap(), Origin::Bundled);
    let removed = manager.list();
    assert!(listed(&removed, "org.example.kaomoji").removed && listed(&removed, "org.example.kaomoji").problem.is_none());
    manager.restore("org.example.kaomoji").unwrap();
    manager.import(&pack("org.example.kaomoji"), true).unwrap();
    manager.build_store();
    let list = manager.list();
    let replacement = listed(&list, "org.example.kaomoji");
    assert!(replacement.active && replacement.replaces_bundled && replacement.origin == Origin::Imported);
    assert_eq!(list.iter().filter(|p| p.info.id == "org.example.kaomoji").count(), 1);
}

#[test]
fn an_unreadable_base_layout_stays_protected_and_its_methods_say_what_they_need() {
    let mut manager = bundled_with("org.example.layout.letters", b"not a zip".to_vec());
    manager.build_store();
    let list = manager.list();
    let base = listed(&list, "org.example.layout.letters");
    assert!(!base.removable && !base.active && base.problem.is_some());
    assert_eq!(
        listed(&list, "org.example.input.latin").problem.as_deref(),
        Some("needs org.example.layout.letters, which isn't installed")
    );
    assert_eq!(manager.remove("org.example.layout.letters").unwrap_err(), "org.example.layout.letters is part of the keyboard and can't be removed");
}

#[test]
fn an_entry_naming_another_pack_is_listed_with_the_mismatch() {
    let mut manager = bundled_with("org.example.theme.dark", pack("org.example.theme.light"));
    manager.build_store();
    let list = manager.list();
    assert_eq!(
        listed(&list, "org.example.theme.dark").problem.as_deref(),
        Some("the file holds org.example.theme.light, not org.example.theme.dark")
    );
    assert!(listed(&list, "org.example.theme.light").active);
}

/// The same loader with the real default packs (`--features pack-sources`).
#[cfg(feature = "pack-sources")]
mod sources {
    use super::*;
    use crate::testing::{all_ids, pack, packs_dir};

    fn bundled() -> PackManager {
        let catalog: serde_json::Value = serde_json::from_slice(&std::fs::read(packs_dir().join("catalog.json")).unwrap()).unwrap();
        let unremovable: Vec<&str> = catalog["unremovable"].as_array().unwrap().iter().map(|v| v.as_str().unwrap()).collect();
        let mut manager = PackManager::new();
        for id in all_ids() {
            let bytes = pack(&id);
            manager.add_bundled_entry(&index_entry(&bytes, !unremovable.contains(&id.as_str())), bytes);
        }
        manager
    }

    #[test]
    fn every_default_pack_loads_without_problems() {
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
    fn switching_off_the_assamese_word_list_leaves_the_exact_transliteration() {
        let mut manager = bundled();
        manager.set_disabled("in.unsigned.dictionary.as", true).unwrap();
        let store = manager.build_store();
        let candidates: Vec<String> = store.candidates("in.unsigned.input.as.phonetic", "nodi", 8).into_iter().map(|c| c.text).collect();
        // Just the exact transliteration (o is the inherent vowel) and the Latin input.
        assert_eq!(candidates, ["নদি", "nodi"]);
    }
}

/// Base packs bundled, the toy way to type and its scheme and word list added.
fn toy_added() -> PackManager {
    let added = ["org.example.input.toy", "org.example.transliteration.toy", "org.example.dictionary.toy"];
    let mut manager = PackManager::new();
    for id in all_ids().into_iter().filter(|id| !added.contains(&id.as_str())) {
        let bytes = pack(&id);
        manager.add_bundled_entry(&index_entry(&bytes, !UNREMOVABLE.contains(&id.as_str())), bytes);
    }
    for id in added {
        manager.add_imported(pack(id)).unwrap();
    }
    manager
}

#[test]
fn removing_a_way_to_type_takes_the_added_packs_only_it_used() {
    let mut manager = toy_added();
    let plan = manager.removal_plan(&["org.example.input.toy".into()]);
    assert_eq!(plan.order, ["org.example.input.toy", "org.example.dictionary.toy", "org.example.transliteration.toy"]);
    assert!(plan.blocked_by.is_empty());
    for id in &plan.order {
        manager.remove(id).unwrap();
    }
    assert!(manager.imported_ids().is_empty());
}

#[test]
fn removing_a_scheme_takes_the_ways_to_type_that_require_it_first() {
    let plan = toy_added().removal_plan(&["org.example.transliteration.toy".into()]);
    let at = |id: &str| plan.order.iter().position(|o| o == id).unwrap();
    assert!(at("org.example.input.toy") < at("org.example.transliteration.toy"));
    assert!(plan.order.contains(&"org.example.dictionary.toy".to_string()));
}

#[test]
fn removal_keeps_bundled_packs_and_is_blocked_by_unremovable_ones() {
    let plan = toy_added().removal_plan(&["org.example.input.toy".into()]);
    assert!(!plan.order.contains(&"org.example.layout.letters".to_string()));
    let blocked = toy_added().removal_plan(&["org.example.layout.letters".into()]);
    assert_eq!(blocked.blocked_by, ["org.example.layout.letters"]);
}
