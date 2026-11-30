//! Pins what users see today, so moving data into packs can't change it unnoticed. The fixtures in
//! `tests/fixtures/` were recorded from the engine and the Android code at chunk 3 (77ee134),
//! before the data moved into packs.

use serde_json::{json, Value};
use std::collections::BTreeMap;
use transliterator::format::container::write_zip;
use transliterator::format::{Manifest, Payload, MANIFEST};
use transliterator::{PackManager, PackStore};

fn fixture(name: &str) -> Value {
    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures").join(name);
    serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap()
}

fn zip_dir(dir: &std::path::Path) -> Vec<u8> {
    let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap();
    let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
    let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
    for file in &manifest.files {
        files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
    }
    write_zip(&files).unwrap()
}

/// Every pack in the repo's packs/ through the same loader the apps use.
fn bundled_store() -> PackStore {
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../packs");
    let mut manager = PackManager::new();
    for entry in std::fs::read_dir(&root).unwrap().flatten() {
        if entry.path().join(MANIFEST).is_file() {
            manager.add_bundled(zip_dir(&entry.path()), true).unwrap();
        }
    }
    let store = manager.build_store();
    let problems: Vec<_> = manager.list().into_iter().filter_map(|p| p.problem.map(|m| format!("{}: {m}", p.info.id))).collect();
    assert!(problems.is_empty(), "{problems:?}");
    store
}

/// Word lists are AOSP combined lists now: counts are log-quantised to `f` steps of the pack's
/// `frequency_scale` (about 5%). Candidates must stay the same except where that quantisation
/// explains a change: two dictionary words may swap, and a word may drop out of the top 8 for
/// another, only if their old counts are less than one step apart. Everything else (exact
/// transliterations, the Latin input, the order of words further apart) must not move.
#[test]
fn phonetic_candidates_are_unchanged_up_to_frequency_steps() {
    let store = bundled_store();
    let expected = fixture("candidates.json");
    let counts = fixture("candidate_counts.json");
    let mut differences = Vec::new();
    let mut changed_inputs = 0;
    let mut total = 0;
    for (method, inputs) in expected.as_object().unwrap() {
        let dictionary = method.replace("input", "dictionary").replace(".phonetic", "");
        let scale = store.get(&dictionary).unwrap().manifest.dictionary.as_ref().unwrap().frequency_scale;
        let old = |text: &str| counts[method][text].as_f64();
        let tied = |a: &str, b: &str| match (old(a), old(b)) {
            (Some(x), Some(y)) => (x.max(y) / x.min(y)).ln() < scale,
            _ => false,
        };
        for (input, want) in inputs.as_object().unwrap() {
            total += 1;
            let want: Vec<(String, String)> = serde_json::from_value(want.clone()).unwrap();
            let got: Vec<(String, String)> = store
                .candidates(method, input, 8)
                .into_iter()
                .map(|c| (c.text, serde_json::to_value(c.kind).unwrap().as_str().unwrap().to_string()))
                .collect();
            if got == want {
                continue;
            }
            changed_inputs += 1;
            let fixed = |list: &[(String, String)]| -> Vec<(String, String)> {
                list.iter().filter(|(t, _)| old(t).is_none()).cloned().collect()
            };
            if fixed(&want) != fixed(&got) {
                differences.push(format!("{method} {input}: non-dictionary candidates moved: {want:?} -> {got:?}"));
                continue;
            }
            let position = |list: &[(String, String)], text: &str| list.iter().position(|(t, _)| t == text);
            for (i, (a, _)) in want.iter().enumerate() {
                for (b, _) in &want[i + 1..] {
                    if let (Some(pa), Some(pb)) = (position(&got, a), position(&got, b)) {
                        if pb < pa && !tied(a, b) {
                            differences.push(format!("{method} {input}: {b} overtook {a}"));
                        }
                    }
                }
                if position(&got, a).is_none() {
                    let added: Vec<&String> = got.iter().map(|(t, _)| t).filter(|t| position(&want, t).is_none()).collect();
                    if !added.iter().any(|b| tied(a, b)) {
                        differences.push(format!("{method} {input}: {a} dropped for {added:?}"));
                    }
                }
            }
        }
    }
    eprintln!("{changed_inputs} of {total} inputs reordered within one frequency step");
    assert!(differences.is_empty(), "{}", differences.join("\n"));
}

#[test]
fn whole_text_conversion_is_unchanged() {
    let store = bundled_store();
    for (method, case) in fixture("convert.json").as_object().unwrap() {
        let text = case["text"].as_str().unwrap();
        assert_eq!(store.convert(method, text), case["out"].as_str().unwrap(), "{method}");
    }
}

#[test]
fn phonetic_corrections_are_unchanged() {
    let store = bundled_store();
    for (method, cases) in fixture("phonetic_correction.json").as_object().unwrap() {
        for (typed, want) in cases.as_object().unwrap() {
            assert_eq!(json!(store.phonetic_correction(method, typed)), *want, "{method} {typed}");
        }
    }
}

#[test]
fn english_predictions_and_corrections_are_unchanged() {
    let store = bundled_store();
    let method = "in.unsigned.input.en";
    for (typed, want) in fixture("latin_predictions.json").as_object().unwrap() {
        assert_eq!(json!(store.latin_predictions(method, typed, 8)), *want, "{typed}");
    }
    for (typed, want) in fixture("latin_correction.json").as_object().unwrap() {
        assert_eq!(json!(store.latin_correction(method, typed)), *want, "{typed}");
    }
}

#[test]
fn offensive_english_words_stay_blocked_only_when_asked() {
    let store = bundled_store();
    for (word, want) in fixture("blocked.json").as_object().unwrap() {
        let got = json!([
            store.blocked_word("in.unsigned.input.en", word, true),
            store.blocked_word("in.unsigned.input.en", word, false)
        ]);
        assert_eq!(got, *want, "{word}");
    }
}

/// Drops nulls, empty lists, default widths/offsets and the `role` field so equal layouts compare
/// equal however they were written down; page ids (CLDR names the first one `base`) become their
/// position.
fn normalize_layout(value: &Value) -> Value {
    let mut layout = value.clone();
    layout.as_object_mut().unwrap().remove("role");
    let ids: Vec<String> = layout["pages"].as_array().unwrap().iter().map(|p| p["id"].as_str().unwrap().to_string()).collect();
    for page in layout["pages"].as_array_mut().unwrap() {
        page["id"] = json!(ids.iter().position(|id| id == page["id"].as_str().unwrap()));
        for row in page["rows"].as_array_mut().unwrap() {
            for key in row["keys"].as_array_mut().unwrap() {
                // A label equal to the output (or empty, for the space bar) is the default label.
                if key.get("label").is_some() && (key["label"] == key["output"] || key["label"] == "") {
                    key.as_object_mut().unwrap().remove("label");
                }
                if let Some(target) = key["target"].as_str() {
                    key["target"] = json!(ids.iter().position(|id| id == target).unwrap());
                }
            }
        }
    }
    normalize(&layout)
}

/// Drops nulls, empty lists and default widths/offsets.
fn normalize(value: &Value) -> Value {
    match value {
        Value::Object(map) => Value::Object(
            map.iter()
                .filter(|(k, v)| {
                    !(v.is_null()
                        || v.as_array().is_some_and(Vec::is_empty)
                        || (k.as_str() == "width" && v.as_f64() == Some(1.0))
                        || (k.as_str() == "offset" && v.as_f64() == Some(0.0))
                        || (k.as_str() == "composition"
                            && v["consonants"].as_array().is_some_and(Vec::is_empty)))
                })
                .map(|(k, v)| (k.clone(), normalize(v)))
                .collect(),
        ),
        Value::Array(items) => Value::Array(items.iter().map(normalize).collect()),
        // Widths such as 3/5 are f32 in layouts and f64 in the fixtures.
        Value::Number(n) => json!((n.as_f64().unwrap() * 1000.0).round() / 1000.0),
        other => other.clone(),
    }
}

#[test]
fn bundled_layouts_render_the_same_keys() {
    let store = bundled_store();
    for (id, want) in fixture("layouts.json").as_object().unwrap().iter().chain(fixture("android-layouts.json").as_object().unwrap()) {
        let layout = store.layout(id).unwrap_or_else(|| panic!("missing layout {id}"));
        assert_eq!(normalize_layout(&json!(layout)), normalize_layout(want), "{id}");
    }
}

#[test]
fn input_methods_keep_their_names_parts_and_rules() {
    let store = bundled_store();
    for (id, want) in fixture("input_methods.json").as_object().unwrap() {
        let Some(pack) = store.get(id) else { panic!("missing input method {id}") };
        let Payload::InputMethod(method) = &pack.payload else { panic!("{id} isn't an input method") };
        let got = json!({"input_method": method, "language": pack.manifest.language, "script": pack.manifest.script});
        assert_eq!(normalize(&got), normalize(want), "{id}");
    }
}

#[test]
fn emoji_groups_search_and_suggestions_are_unchanged() {
    let store = bundled_store();
    let index = store.emoji().unwrap();
    let expected = fixture("emoji.json");
    // Groups are now named after Unicode's group names.
    let old_ids = BTreeMap::from([
        ("smileys_emotion", "smileys"), ("people_body", "people"), ("animals_nature", "nature"),
        ("food_drink", "food"), ("travel_places", "travel"), ("activities", "activities"),
        ("objects", "objects"), ("symbols", "symbols"), ("flags", "flags"),
    ]);
    let groups: Vec<Value> = index
        .groups()
        .iter()
        .map(|g| {
            json!({"id": old_ids[g.id.as_str()], "count": g.entries.len(), "first": g.entries[0].emoji,
                   "last": g.entries.last().unwrap().emoji,
                   "toned": g.entries.iter().filter(|e| !e.tones.is_empty()).count()})
        })
        .collect();
    assert_eq!(Value::from(groups), expected["groups"]);
    for (query, want) in expected["search"].as_object().unwrap() {
        assert_eq!(json!(index.search(query, 12)), *want, "search {query}");
    }
    for (key, want) in expected["suggestions"].as_object().unwrap() {
        let (language, word) = key.split_once(':').unwrap();
        assert_eq!(json!(index.suggestions(language, word, 4)), *want, "suggest {key}");
    }
    for (key, want) in expected["names"].as_object().unwrap() {
        let (language, emoji) = key.split_once(':').unwrap();
        assert_eq!(json!(index.name(emoji, language)), *want, "name {key}");
    }
}

#[test]
fn kaomoji_panel_keeps_its_order() {
    let store = bundled_store();
    let got: Vec<Value> = store.kaomoji().iter().map(|c| json!({"id": c.id, "items": c.items})).collect();
    assert_eq!(Value::from(got), fixture("kaomoji.json"));
}

#[test]
fn fixtures_cover_every_bundled_typing_style() {
    let store = bundled_store();
    let methods = fixture("input_methods.json");
    let bundled: Vec<String> = store
        .list()
        .into_iter()
        .filter(|p| p.kind == transliterator::ResourceKind::InputMethod)
        .map(|p| p.id)
        .collect();
    let pinned: Vec<String> = methods.as_object().unwrap().keys().cloned().collect();
    assert_eq!(bundled, pinned);
    assert_eq!(fixture("layouts.json").as_object().unwrap().len(), 4);
}
