//! Pins what users see today, so moving data into packs can't change it unnoticed. The fixtures in
//! `tests/fixtures/` were recorded from the engine and the Android code at chunk 3 (77ee134).

use serde_json::{json, Value};
use std::collections::BTreeMap;
use transliterator::emoji::EmojiIndex;
use transliterator::kaomoji::KAOMOJI;
use transliterator::{Pack, PackStore};

fn fixture(name: &str) -> Value {
    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures").join(name);
    serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap()
}

fn json_files(dir: &std::path::Path, out: &mut Vec<std::path::PathBuf>) {
    for entry in std::fs::read_dir(dir).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            json_files(&path, out);
        } else if path.extension().is_some_and(|e| e == "json") {
            out.push(path);
        }
    }
}

fn bundled_store() -> PackStore {
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../modules");
    let mut files = Vec::new();
    json_files(&root, &mut files);
    let mut store = PackStore::new();
    for file in files {
        store.load(&std::fs::read(file).unwrap()).unwrap();
    }
    store
}

#[test]
fn phonetic_candidates_are_unchanged() {
    let store = bundled_store();
    let expected = fixture("candidates.json");
    let mut differences = Vec::new();
    for (method, inputs) in expected.as_object().unwrap() {
        for (input, want) in inputs.as_object().unwrap() {
            let got: Vec<Value> = store
                .candidates(method, input, 8)
                .into_iter()
                .map(|c| json!([c.text, c.kind]))
                .collect();
            if &Value::from(got.clone()) != want {
                differences.push(format!("{method} {input}: want {want} got {}", Value::from(got)));
            }
        }
    }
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

/// Drops nulls, empty lists and default widths/offsets so equal layouts compare equal however they
/// were written down.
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
        Value::Number(n) => json!(n.as_f64().unwrap()),
        other => other.clone(),
    }
}

#[test]
fn bundled_layouts_render_the_same_keys() {
    let store = bundled_store();
    for (id, want) in fixture("layouts.json").as_object().unwrap() {
        let Some(Pack::KeyboardLayout(module)) = store.get(id) else {
            panic!("missing layout {id}")
        };
        assert_eq!(normalize(&json!(module.layout)), normalize(want), "{id}");
    }
}

#[test]
fn input_methods_keep_their_names_parts_and_rules() {
    let store = bundled_store();
    for (id, want) in fixture("input_methods.json").as_object().unwrap() {
        let Some(Pack::InputMethod(module)) = store.get(id) else {
            panic!("missing input method {id}")
        };
        let got = json!({"input_method": module.input_method, "language": module.language.tag,
                         "script": module.language.script});
        assert_eq!(normalize(&got), normalize(want), "{id}");
    }
}

#[test]
fn emoji_groups_search_and_suggestions_are_unchanged() {
    let index = EmojiIndex::bundled();
    let expected = fixture("emoji.json");
    let groups: Vec<Value> = index
        .groups()
        .iter()
        .map(|g| {
            json!({"id": g.id, "count": g.entries.len(), "first": g.entries[0].emoji,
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
    let got: Vec<Value> = KAOMOJI
        .iter()
        .map(|c| json!({"id": c.id, "items": c.items}))
        .collect();
    assert_eq!(Value::from(got), fixture("kaomoji.json"));
}

#[test]
fn fixtures_cover_every_bundled_typing_style() {
    let layouts = fixture("layouts.json");
    let methods = fixture("input_methods.json");
    let names: BTreeMap<_, _> = methods.as_object().unwrap().iter().collect();
    assert_eq!(names.len(), 10);
    assert_eq!(layouts.as_object().unwrap().len(), 4);
}
