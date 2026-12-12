//! Typing examples in input-method manifests must be what the style really types.
use transliterator::unicode::{is_punctuation, script, script_from_code};
use transliterator::PackStore;
use unsigned_resource_format::{Pack, Payload};

/// Check a style's `input_method.example`. `find` resolves pack ids among the packs being
/// checked together (the style's scheme and word list).
///
/// A style with a transliteration: `output` is what the keyboard commits when `input` is typed
/// and each word is ended with Space: the top word suggestion from the style's own word list
/// (`PackStore::convert`, the ranking the apps use). A style without one: `output` is text its
/// keys type, in the manifest script.
pub(crate) fn check_example<'a>(pack: &Pack, find: impl Fn(&str) -> Option<&'a Pack>) -> Result<(), String> {
    let m = &pack.manifest;
    let Some(method) = &m.input_method else { return Ok(()) };
    let Some(example) = &method.example else { return Ok(()) };
    match (&method.transliteration, &example.input) {
        (Some(scheme_id), Some(input)) => {
            let Some(scheme) = find(scheme_id).filter(|p| matches!(p.payload, Payload::Transliteration(_))) else {
                return Err(format!("{}: input_method.example needs the transliteration {scheme_id}", m.id));
            };
            let mut store = PackStore::new();
            store.insert(scheme.clone());
            if let Some(dictionary_id) = &method.dictionary {
                let Some(dictionary) = find(dictionary_id).filter(|p| matches!(p.payload, Payload::Dictionary(_))) else {
                    return Err(format!(
                        "{}: input_method.example needs the word list {dictionary_id} to know what Space commits",
                        m.id
                    ));
                };
                store.insert(dictionary.clone());
            }
            store.insert(pack.clone());
            let committed = store.convert(&m.id, input);
            if committed != example.output {
                return Err(format!(
                    "{}: input_method.example: typing \"{input}\" and Space commits \"{committed}\", not \"{}\"",
                    m.id, example.output
                ));
            }
        }
        _ => {
            let code = m.script.as_deref().unwrap_or_default();
            let own = script_from_code(code).ok_or_else(|| format!("{}: script {code:?} has no Unicode Script value", m.id))?;
            let neutral = [script_from_code("Zyyy"), script_from_code("Zinh")];
            if let Some(c) = example.output.chars().find(|&c| {
                let s = script(c);
                !(s == own || c == ' ' || (neutral.contains(&Some(s)) && (is_punctuation(c) || s == neutral[1].unwrap())))
            }) {
                return Err(format!(
                    "{}: input_method.example.output has {c:?}, which is not {code} text, a space or punctuation",
                    m.id
                ));
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use unsigned_resource_format::container::build_pack;

    fn pack(manifest: serde_json::Value, files: Vec<(String, Vec<u8>)>) -> Pack {
        let manifest = serde_json::from_value(manifest).unwrap();
        Pack::from_zip(&build_pack(manifest, files).unwrap().1).unwrap()
    }

    const SCHEME: &str = "org.example.transliteration.hi";
    const WORDS: &str = "org.example.dictionary.hi";

    fn style(script: &str, transliteration: Option<&str>, dictionary: Option<&str>, example: serde_json::Value) -> Pack {
        let mut requires = vec![json!({"id": "org.example.layout.letters", "version": "^1.0.0"})];
        let mut method = json!({"name": "Style", "layout": "org.example.layout.letters", "example": example});
        if let Some(id) = transliteration {
            requires.push(json!({"id": id, "version": "^1.0.0"}));
            method["transliteration"] = json!(id);
        }
        if let Some(id) = dictionary {
            requires.push(json!({"id": id, "version": "^1.0.0", "optional": true}));
            method["dictionary"] = json!(id);
        }
        pack(
            json!({"format_version": 2, "id": "org.example.input.style", "kind": "input_method", "version": "1.0.0",
                   "name": "Style", "language": "hi", "script": script, "license": "MIT", "engine": {"abi": 1},
                   "requires": requires, "input_method": method}),
            vec![],
        )
    }

    /// A toy scheme where people type "n" for both न and ण (ण's exact key is "N").
    fn scheme() -> Pack {
        let schema = json!({
            "consonants": {"न": ["n"], "ण": ["N"], "म": ["m"], "स": ["s"], "त": ["t"]},
            "vowels": {"अ": ["a"], "ए": ["e"]},
            "vowel_marks": {"": ["a"], "े": ["e"]},
            "special_char": {}, "digits": {},
            "exceptions": {"special_combinations": {}, "joined_consonants_before": {}, "joined_consonants_after": {}, "explicit_holonto": ""},
            "loose": {"ण": ["n"]}
        });
        pack(
            json!({"format_version": 2, "id": SCHEME, "kind": "transliteration", "version": "1.0.0",
                   "name": "Scheme", "language": "hi", "script": "Deva", "license": "MIT", "engine": {"abi": 1}}),
            vec![("scheme.json".into(), serde_json::to_vec(&schema).unwrap())],
        )
    }

    fn words() -> Pack {
        let combined = "dictionary=main:hi,locale=hi,description=Toy,version=1\n word=मणे,f=200\n";
        pack(
            json!({"format_version": 2, "id": WORDS, "kind": "dictionary", "version": "1.0.0",
                   "name": "Words", "language": "hi", "script": "Deva", "license": "MIT", "engine": {"abi": 1},
                   "dictionary": {"frequency_scale": 0.05}}),
            vec![("words.combined".into(), combined.as_bytes().to_vec())],
        )
    }

    fn finder<'a>(packs: &'a [Pack]) -> impl Fn(&str) -> Option<&'a Pack> + 'a {
        move |id| packs.iter().find(|p| p.manifest.id == id)
    }

    #[test]
    fn without_a_word_list_space_commits_what_the_scheme_types() {
        let packs = [scheme()];
        let Payload::Transliteration(schema) = &packs[0].payload else { unreachable!() };
        let typed = transliterator::transliterate("namaste", schema);
        let good = style("Deva", Some(SCHEME), None, json!({"input": "namaste", "output": typed}));
        check_example(&good, finder(&packs)).unwrap();
        let wrong = style("Deva", Some(SCHEME), None, json!({"input": "namaste", "output": "नमस्कार"}));
        let error = check_example(&wrong, finder(&packs)).unwrap_err();
        assert!(error.contains(&format!("typing \"namaste\" and Space commits \"{typed}\"")) && error.contains("not \"नमस्कार\""), "{error}");
        assert!(check_example(&good, finder(&[])).unwrap_err().contains("needs the transliteration"));
    }

    #[test]
    fn with_a_word_list_space_commits_the_top_word_suggestion() {
        let packs = [scheme(), words()];
        // A natural "mane" commits the listed word मणे, not the letter-by-letter मने.
        let natural = style("Deva", Some(SCHEME), Some(WORDS), json!({"input": "mane", "output": "मणे"}));
        check_example(&natural, finder(&packs)).unwrap();
        let letters = style("Deva", Some(SCHEME), Some(WORDS), json!({"input": "mane", "output": "मने"}));
        let error = check_example(&letters, finder(&packs)).unwrap_err();
        assert!(error.contains("commits \"मणे\""), "{error}");
        let error = check_example(&natural, finder(&packs[..1])).unwrap_err();
        assert!(error.contains("needs the word list org.example.dictionary.hi"), "{error}");
    }

    #[test]
    fn a_direct_example_is_text_in_the_style_script() {
        let none = |_: &str| -> Option<&Pack> { None };
        check_example(&style("Deva", None, None, json!({"output": "नमस्ते, कैसे हो?"})), none).unwrap();
        check_example(&style("Deva", None, None, json!({"output": "क्‍ष।"})), none).unwrap();
        check_example(&style("Latn", None, None, json!({"output": "namaste kaise ho"})), none).unwrap();
        let error = check_example(&style("Deva", None, None, json!({"output": "नमस्ते hi"})), none).unwrap_err();
        assert!(error.contains("'h'") && error.contains("not Deva text"), "{error}");
        assert!(check_example(&style("Latn", None, None, json!({"output": "hi 5"})), none).unwrap_err().contains("'5'"));
        assert!(check_example(&style("Beng", None, None, json!({"output": "নমস্তে नमस्ते"})), none).unwrap_err().contains("'न'"));
    }
}
