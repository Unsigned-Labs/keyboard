use serde_json::{json, Value};
use unsigned_resource_format::bundle::{build_bundle, bundle_report};
use unsigned_resource_format::{KeyboardLayoutModule, Pack, TransliterationModule};

fn qwerty() -> Value {
    serde_json::from_str(include_str!("../../../modules/layouts/qwerty/layout.json")).unwrap()
}

fn method() -> Value {
    serde_json::from_str(include_str!(
        "../../../modules/languages/as/input-phonetic.json"
    ))
    .unwrap()
}

fn scheme() -> Value {
    serde_json::from_str(include_str!(
        "../../../modules/languages/as/transliteration.json"
    ))
    .unwrap()
}

fn bundle(resources: Vec<Value>) -> Value {
    json!({"bundle_version": 1, "resources": resources})
}

fn bytes(value: &Value) -> Vec<u8> {
    serde_json::to_vec(value).unwrap()
}

#[test]
fn build_rewrites_layout_and_scheme_references() {
    let mut method = method();
    method["input_method"]
        .as_object_mut()
        .unwrap()
        .remove("dictionary");
    let draft = bundle(vec![method.clone(), qwerty(), scheme()]);
    assert!(bundle_report(&bytes(&draft)).is_err());
    let built = build_bundle(&bytes(&draft)).unwrap();
    let items = built["resources"].as_array().unwrap();
    assert_eq!(items[0]["resource"], method["resource"]);
    assert_eq!(
        items[0]["input_method"]["layout"],
        items[1]["resource"]["id"]
    );
    assert_eq!(
        items[0]["input_method"]["transliteration"],
        items[2]["resource"]["id"]
    );
    assert!(items[0]["input_method"].get("dictionary").is_none());
    for item in &items[1..] {
        let hash = item["resource"]["id"].as_str().unwrap();
        let hex = hash.strip_prefix("sha256.").unwrap();
        assert_eq!(hex.len(), 64);
        assert!(hex
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)));
    }
    let report = bundle_report(&bytes(&built)).unwrap();
    assert_eq!(
        report["resources"][1],
        json!({
            "id": items[1]["resource"]["id"], "kind": "keyboard_layout",
            "hash": items[1]["resource"]["id"], "version": items[1]["resource"]["version"],
        })
    );
    assert_eq!(build_bundle(&bytes(&built)).unwrap(), built);
}

fn dictionary() -> Value {
    let mut dictionary: Value = serde_json::from_str(include_str!(
        "../../../modules/languages/as/dictionary.json"
    ))
    .unwrap();
    dictionary["dictionary"]["words"] = json!({"কথা": 40});
    dictionary
}

fn build_error(resources: Vec<Value>) -> String {
    match build_bundle(&bytes(&bundle(resources))) {
        Ok(_) => panic!("invalid bundle was accepted"),
        Err(error) => error.to_string(),
    }
}

#[test]
fn canonical_hash_includes_extensions_and_uses_ecmascript_numbers_and_utf16_keys() {
    // Expected SHA-256 computed independently with ECMAScript Number/String serialization
    // and recursively sorted UTF-16 object keys.
    let draft = r#"{"bundle_version":1,"resources":[{
        "format_version":1,
        "resource":{"id":"draft","kind":"keyboard_layout","version":"1.0.0","engine":{"abi":1,"minimum_runtime_version":"0.1.0"},"license":"MIT"},
        "layout":{"name":"Sample","input":"latin","pages":[{"id":"main","rows":[{"keys":[{"output":"a"}]}]}]},
        "🧪":{"\uE000":0.0000001,"🧪":333333333.33333329,"negative":-0,"text":"é\u000f\n"}
    }]}"#;
    let mut built = build_bundle(draft.as_bytes()).unwrap();
    assert_eq!(
        built["resources"][0]["resource"]["id"],
        "sha256.72a3c490bbc7e46080620235855f368833c236ad6a4e68d0b1b346b5f48988af"
    );
    built["resources"][0]["🧪"]["text"] = json!("changed extension");
    assert!(bundle_report(&bytes(&built))
        .unwrap_err()
        .to_string()
        .contains("resource.id"));
}

#[test]
fn standalone_hash_ids_verify_original_json_in_all_resource_loaders() {
    let mut layout = qwerty();
    layout["vendor"] = json!({"exact": "keep this extension in the hash"});
    let mut built = build_bundle(&bytes(&bundle(vec![layout, scheme()]))).unwrap();
    for pack in built["resources"].as_array().unwrap() {
        assert!(Pack::from_json_slice(&bytes(pack)).is_ok());
    }
    assert!(KeyboardLayoutModule::from_json_slice(&bytes(&built["resources"][0])).is_ok());
    assert!(TransliterationModule::from_json_slice(&bytes(&built["resources"][1])).is_ok());

    built["resources"][0]["vendor"]["exact"] = json!("tampered extension");
    built["resources"][1]["resource"]["id"] = json!("SHA256.fake");
    let layout = bytes(&built["resources"][0]);
    let scheme = bytes(&built["resources"][1]);
    for error in [
        Pack::from_json_slice(&layout).unwrap_err(),
        Pack::from_json_slice(&scheme).unwrap_err(),
        KeyboardLayoutModule::from_json_slice(&layout).unwrap_err(),
        TransliterationModule::from_json_slice(&scheme).unwrap_err(),
    ] {
        assert!(error.to_string().contains("resource.id"), "{error}");
    }
}

#[test]
fn dictionary_revision_changes_hash_without_changing_id_or_version() {
    let dictionary = dictionary();
    let mut revision = dictionary.clone();
    revision["dictionary"]["words"]["কথা"] = json!(55);
    let report =
        |value| bundle_report(&bytes(&bundle(vec![value]))).unwrap()["resources"][0].clone();
    let a = report(dictionary.clone());
    let b = report(revision.clone());
    assert_eq!(a["id"], b["id"]);
    assert_eq!(a["version"], b["version"]);
    assert_ne!(a["hash"], b["hash"]);
    assert!(build_error(vec![dictionary.clone(), revision]).contains("duplicate id"));
    assert!(bundle_report(&bytes(&bundle(vec![dictionary.clone(), dictionary]))).is_ok());
}

#[test]
fn canonical_bundle_rejects_duplicate_members() {
    let draft = bytes(&bundle(vec![qwerty()]));
    let ambiguous =
        String::from_utf8(draft)
            .unwrap()
            .replacen("\"abi\":1", "\"abi\":42,\"\\u0061bi\":1", 1);
    let error = build_bundle(ambiguous.as_bytes()).unwrap_err().to_string();
    assert!(error.contains("duplicate JSON member"), "{error}");
}

#[test]
fn canonical_bundle_rejects_integers_that_would_lose_precision() {
    let mut dictionary = dictionary();
    dictionary["dictionary"]["words"]["কথা"] = json!(9_007_199_254_740_993_u64);
    assert!(build_error(vec![dictionary]).contains("binary64"));
}

#[test]
fn rejects_unsafe_raw_number_spellings_even_when_serde_uses_a_float() {
    let draft = bundle(vec![qwerty()]).to_string();
    for token in [
        "18446744073709551617",
        "-9223372036854775809",
        "9.007199254740993e15",
        "9007199254740993.0",
        "9007199254740992",
    ] {
        let draft = draft.replacen(
            "\"bundle_version\":1",
            &format!("\"bundle_version\":1,\"test_number\":{token}"),
            1,
        );
        for validate in [build_bundle, bundle_report] {
            let error = validate(draft.as_bytes()).unwrap_err().to_string();
            assert!(error.contains("binary64"), "{token}: {error}");
        }
    }
}

#[test]
fn decimal_key_widths_and_safe_integers_survive_export() {
    let mut layout = qwerty();
    layout["layout"]["pages"][0]["rows"][0]["keys"][0]["width"] = json!(1.1);
    layout["test_number"] = json!(9_007_199_254_740_991_u64);
    layout["example"] = json!(r#"Don't scan strings: [18446744073709551617] \"quoted\""#);
    let built = build_bundle(&bytes(&bundle(vec![layout]))).unwrap();
    let layout = &built["resources"][0];
    assert_eq!(
        layout["layout"]["pages"][0]["rows"][0]["keys"][0]["width"],
        json!(1.1)
    );
    assert_eq!(layout["test_number"], json!(9_007_199_254_740_991_u64));
    bundle_report(&bytes(&built)).unwrap();
}

#[test]
fn reachability_warns_about_missing_ascii_letters_but_counts_alternate_key_outputs() {
    let mut layout = qwerty();
    layout["layout"]["pages"] = json!([
        {"id":"first","rows":[{"keys":[{"output":"x","shift":{"label":"K","output":"K"},"long_press":["h"]}]}]},
        {"id":"other","rows":[{"keys":[{"output":"yy"}]}]}
    ]);
    let mut scheme = scheme();
    scheme["schema"] = json!({
        "consonants":{"ক":["khy","Z"]}, "vowels":{}, "vowel_marks":{}, "special_char":{}, "digits":{},
        "exceptions":{"special_combinations":{"*1":"ক"}, "joined_consonants_before":{}, "joined_consonants_after":{}, "explicit_holonto":""}
    });
    let built = build_bundle(&bytes(&bundle(vec![
        method(),
        layout,
        scheme,
        dictionary(),
    ])))
    .unwrap();
    let report = bundle_report(&bytes(&built)).unwrap();
    assert_eq!(report["warnings"], json!(["in.unsigned.input.as.phonetic: no declared layout key output for ASCII scheme letter(s): z"]));
}

#[test]
fn bundle_requires_all_referenced_dependencies_of_the_right_kind() {
    let error = build_error(vec![method(), qwerty(), scheme()]);
    assert!(
        error.contains("input_method.dictionary") && error.contains("missing"),
        "{error}"
    );
    let error = build_error(vec![method(), qwerty(), dictionary()]);
    assert!(
        error.contains("input_method.transliteration") && error.contains("missing"),
        "{error}"
    );
    let error = build_error(vec![method(), scheme(), dictionary()]);
    assert!(
        error.contains("input_method.layout") && error.contains("missing"),
        "{error}"
    );

    let mut method = method();
    method["input_method"]["layout"] = dictionary()["resource"]["id"].clone();
    let error = build_error(vec![method, qwerty(), scheme(), dictionary()]);
    assert!(
        error.contains("input_method.layout") && error.contains("expected keyboard_layout"),
        "{error}"
    );
}

#[test]
fn bundle_rejects_transliteration_with_a_direct_layout() {
    let mut layout = qwerty();
    layout["layout"]["input"] = json!("direct");
    assert!(build_error(vec![method(), layout, scheme(), dictionary()]).contains("direct layout"));
}

#[test]
fn bundle_rejects_mismatched_direct_layout_without_a_dictionary() {
    let mut method = method();
    method["input_method"]["dictionary"] = Value::Null;
    method["input_method"]["transliteration"] = Value::Null;
    let mut layout: Value = serde_json::from_str(include_str!(
        "../../../modules/languages/as/layout-native.json"
    ))
    .unwrap();
    method["input_method"]["layout"] = layout["resource"]["id"].clone();
    let built = build_bundle(&bytes(&bundle(vec![method.clone(), layout.clone()]))).unwrap();
    for (field, value) in [("tag", "bn"), ("script", "Latn")] {
        let mut mismatched = method.clone();
        mismatched["language"][field] = json!(value);
        let mut edited = built.clone();
        edited["resources"][0]["language"][field] = json!(value);
        for error in [
            build_error(vec![mismatched, layout.clone()]),
            bundle_report(&bytes(&edited)).unwrap_err().to_string(),
        ] {
            assert!(
                error.contains("input_method.layout") && error.contains("language/script"),
                "{error}"
            );
        }
    }
    // A direct layout without declared language can still be shared.
    layout.as_object_mut().unwrap().remove("language");
    build_bundle(&bytes(&bundle(vec![method, layout]))).unwrap();
}

#[test]
fn bundle_rejects_latin_layout_without_a_scheme_for_non_latin_script() {
    let mut method = method();
    method["input_method"]["dictionary"] = Value::Null;
    method["input_method"]["transliteration"] = Value::Null;
    let error = build_error(vec![method.clone(), qwerty()]);
    assert!(
        error.contains("input_method.layout") && error.contains("Latin script"),
        "{error}"
    );

    method["language"]["script"] = json!("Latn");
    let mut built = build_bundle(&bytes(&bundle(vec![method, qwerty()]))).unwrap();
    built["resources"][0]["language"]["script"] = json!("Beng");
    let error = bundle_report(&bytes(&built)).unwrap_err().to_string();
    assert!(
        error.contains("input_method.layout") && error.contains("Latin script"),
        "{error}"
    );
}

#[test]
fn bundle_rejects_mismatched_dictionary_language_or_script() {
    for (field, value) in [("tag", "en"), ("script", "Latn")] {
        let mut dictionary = dictionary();
        dictionary["language"][field] = json!(value);
        let error = build_error(vec![method(), qwerty(), scheme(), dictionary]);
        assert!(
            error.contains("dictionary") && error.contains("language/script"),
            "{error}"
        );
    }
}

#[test]
fn method_must_match_scheme_without_a_dictionary() {
    let mut matching = method();
    matching["input_method"]["dictionary"] = Value::Null;
    let built = build_bundle(&bytes(&bundle(vec![matching, qwerty(), scheme()]))).unwrap();
    for (field, value) in [("tag", "bn"), ("script", "Latn")] {
        let mut method = method();
        method["input_method"]["dictionary"] = Value::Null;
        method["language"][field] = json!(value);
        let mut edited = built.clone();
        edited["resources"][0]["language"][field] = json!(value);
        for error in [
            build_error(vec![method, qwerty(), scheme()]),
            bundle_report(&bytes(&edited)).unwrap_err().to_string(),
        ] {
            assert!(
                error.contains("input_method.transliteration") && error.contains("language/script"),
                "{error}"
            );
        }
    }
}
