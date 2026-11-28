//! Portable bundles of existing single-pack JSON objects.
//!
//! A report's `hash` is `sha256.<lowercase hex>` for every kind, including stable-ID
//! input methods and dictionary revisions. It covers the RFC 8785 canonical JSON of
//! the entire entry with only `resource.id` omitted. Defaults, unknown fields, and
//! explicit nulls are not discarded. Identical repeats are allowed. Duplicate JSON
//! member names and numbers outside the interoperable binary64 safe-integer range are
//! rejected. Fractional numbers within the range use normal JCS binary64 rounding.
//!
//! Reachability warnings only compare ASCII letters used in scheme inputs against
//! declared key outputs, ignoring case. They include every layout page and alternate
//! output, but do not model which pages are reachable, whether a full typing sequence
//! works, or what a client adds (symbols pages, physical keys, paste, etc.).

use std::collections::{BTreeSet, HashMap};
use std::fmt;

use serde::de::{Error, MapAccess, SeqAccess, Visitor};
use serde::Deserialize;
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};

use crate::{
    Header, InputMethodModule, KeyboardLayout, LanguageIdentity, Pack, ResourceError, ResourceKind,
    ResourceMetadata, TransliterationSchema, ValidationError,
};

pub const BUNDLE_VERSION: u32 = 1;

/// Validate a bundle and report each entry's id, kind, content hash, and version.
pub fn bundle_report(bytes: &[u8]) -> Result<Value, ResourceError> {
    let mut bundle = parse(bytes)?;
    report(resources(&mut bundle))
}

/// Turn a draft into a validated bundle, rewriting layout/scheme IDs and their method references.
pub fn build_bundle(bytes: &[u8]) -> Result<Value, ResourceError> {
    let mut bundle = parse(bytes)?;
    let resources = resources(&mut bundle);
    let draft = inspect(resources, false)?;
    let rewritten: HashMap<_, _> = draft
        .iter()
        .filter(|entry| content_addressed(entry.pack.resource().kind))
        .map(|entry| (entry.pack.resource().id.as_str(), entry.hash.as_str()))
        .collect();
    for (value, entry) in resources.iter_mut().zip(&draft) {
        match &entry.pack {
            Pack::KeyboardLayout(_) | Pack::Transliteration(_) => {
                value["resource"]["id"] = json!(entry.hash);
            }
            Pack::InputMethod(method) => {
                if let Some(id) = rewritten.get(method.input_method.layout.as_str()) {
                    value["input_method"]["layout"] = json!(id);
                }
                if let Some(id) = method
                    .input_method
                    .transliteration
                    .as_deref()
                    .and_then(|id| rewritten.get(id))
                {
                    value["input_method"]["transliteration"] = json!(id);
                }
            }
            Pack::Dictionary(_) => {}
        }
    }
    drop(draft);
    report(resources)?;
    Ok(bundle)
}

fn parse(bytes: &[u8]) -> Result<Value, ResourceError> {
    let value = parse_strict(bytes)?;
    if value.get("bundle_version").and_then(Value::as_u64) != Some(u64::from(BUNDLE_VERSION)) {
        return Err(ValidationError::new("bundle_version", "expected bundle version 1").into());
    }
    if !value.get("resources").is_some_and(Value::is_array) {
        return Err(ValidationError::new("resources", "expected a resource array").into());
    }
    Ok(value)
}

fn parse_strict(bytes: &[u8]) -> Result<Value, ResourceError> {
    validate_number_tokens(bytes)?;
    let StrictJson(value) = serde_json::from_slice(bytes)?;
    Ok(value)
}

// Serde can route oversized bare integers through visit_f64 just like decimals. Check
// the original tokens, without assuming their visitor type says how they were written.
// For an integral token, rounding cannot move an unsafe value into the safe range:
// both the first unsafe integer and the largest safe integer are exact binary64 values.
fn validate_number_tokens(bytes: &[u8]) -> Result<(), ValidationError> {
    const MAX_SAFE_INTEGER: f64 = 9_007_199_254_740_991.0;
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'"' => {
                i += 1;
                while i < bytes.len() {
                    match bytes[i] {
                        b'\\' => i = (i + 2).min(bytes.len()),
                        b'"' => {
                            i += 1;
                            break;
                        }
                        _ => i += 1,
                    }
                }
            }
            b'-' | b'0'..=b'9' => {
                let start = i;
                i += 1;
                while i < bytes.len()
                    && matches!(bytes[i], b'0'..=b'9' | b'-' | b'+' | b'.' | b'e' | b'E')
                {
                    i += 1;
                }
                let token = std::str::from_utf8(&bytes[start..i]).expect("ASCII number token");
                if token
                    .parse::<f64>()
                    .is_ok_and(|n| n.abs() > MAX_SAFE_INTEGER)
                {
                    return Err(ValidationError::new(
                        "JSON number",
                        format!("token at byte {start} is outside the binary64 safe-integer range; use a string for larger integers"),
                    ));
                }
                // Serde reports invalid JSON spellings, including malformed numbers.
            }
            _ => i += 1,
        }
    }
    Ok(())
}

// Value's ordinary deserializer keeps only the last occurrence of a duplicate key.
// Validate the JCS input constraints before that could erase conflicting content.
struct StrictJson(Value);

impl<'de> Deserialize<'de> for StrictJson {
    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct JsonVisitor;

        impl<'de> Visitor<'de> for JsonVisitor {
            type Value = StrictJson;

            fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                formatter.write_str("an RFC 8785 JSON value")
            }

            fn visit_unit<E: Error>(self) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::Null))
            }

            fn visit_bool<E: Error>(self, value: bool) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::from(value)))
            }

            fn visit_str<E: Error>(self, value: &str) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::from(value)))
            }

            fn visit_string<E: Error>(self, value: String) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::String(value)))
            }

            fn visit_i64<E: Error>(self, value: i64) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::from(value)))
            }

            fn visit_u64<E: Error>(self, value: u64) -> Result<StrictJson, E> {
                Ok(StrictJson(Value::from(value)))
            }

            fn visit_f64<E: Error>(self, value: f64) -> Result<StrictJson, E> {
                let number = serde_json::Number::from_f64(value)
                    .ok_or_else(|| E::custom("number must be finite"))?;
                Ok(StrictJson(Value::Number(number)))
            }

            fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<StrictJson, A::Error> {
                let mut items = Vec::new();
                while let Some(StrictJson(item)) = seq.next_element()? {
                    items.push(item);
                }
                Ok(StrictJson(Value::Array(items)))
            }

            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<StrictJson, A::Error> {
                let mut items = Map::new();
                while let Some(key) = map.next_key::<String>()? {
                    if items.contains_key(&key) {
                        return Err(A::Error::custom(format!("duplicate JSON member {key:?}")));
                    }
                    let StrictJson(value) = map.next_value()?;
                    items.insert(key, value);
                }
                Ok(StrictJson(Value::Object(items)))
            }
        }

        deserializer.deserialize_any(JsonVisitor)
    }
}

fn resources(bundle: &mut Value) -> &mut [Value] {
    bundle["resources"]
        .as_array_mut()
        .expect("validated envelope")
}

fn content_addressed(kind: ResourceKind) -> bool {
    matches!(
        kind,
        ResourceKind::KeyboardLayout | ResourceKind::Transliteration
    )
}

fn has_hash_prefix(id: &str) -> bool {
    id.get(..7)
        .is_some_and(|prefix| prefix.eq_ignore_ascii_case("sha256."))
}

pub(crate) fn validate_standalone_id(
    bytes: &[u8],
    resource: &ResourceMetadata,
) -> Result<(), ResourceError> {
    // Legacy single resources (including built-ins) retain their named IDs.
    if !has_hash_prefix(&resource.id) {
        return Ok(());
    }
    check_hash_namespace(resource)?;
    let mut value = parse_strict(bytes)?;
    check_hash(resource, &hash(&mut value)?)?;
    Ok(())
}

fn check_hash_namespace(resource: &ResourceMetadata) -> Result<(), ValidationError> {
    if !content_addressed(resource.kind) && has_hash_prefix(&resource.id) {
        return Err(ValidationError::new(
            "resource.id",
            "the sha256. prefix is reserved for layouts and transliteration schemes",
        ));
    }
    Ok(())
}

fn check_hash(resource: &ResourceMetadata, expected: &str) -> Result<(), ValidationError> {
    if resource.id != expected {
        return Err(ValidationError::new(
            "resource.id",
            format!("expected content hash {expected}, found {}", resource.id),
        ));
    }
    Ok(())
}

struct Entry {
    pack: Pack,
    hash: String,
}

fn parse_pack(value: &Value) -> Result<Pack, ResourceError> {
    macro_rules! read {
        ($variant:ident, $module:ident) => {{
            let module = crate::$module::deserialize(value)?;
            module.validate()?;
            Pack::$variant(module)
        }};
    }
    Ok(match Header::deserialize(value)?.resource.kind {
        ResourceKind::Transliteration => read!(Transliteration, TransliterationModule),
        ResourceKind::KeyboardLayout => read!(KeyboardLayout, KeyboardLayoutModule),
        ResourceKind::InputMethod => read!(InputMethod, InputMethodModule),
        ResourceKind::Dictionary => read!(Dictionary, DictionaryModule),
        other => {
            return Err(ValidationError::new(
                "resource.kind",
                format!("unsupported kind {other:?}"),
            )
            .into())
        }
    })
}

fn hash(value: &mut Value) -> Result<String, ResourceError> {
    let id = value["resource"]
        .as_object_mut()
        .expect("validated header")
        .remove("id")
        .expect("validated id");
    let canonical = serde_json_canonicalizer::to_vec(value);
    value["resource"]["id"] = id;
    Ok(format!("sha256.{:x}", Sha256::digest(canonical?)))
}

fn inspect(resources: &mut [Value], enforce_hash: bool) -> Result<Vec<Entry>, ResourceError> {
    let mut entries = Vec::with_capacity(resources.len());
    for (index, value) in resources.iter_mut().enumerate() {
        let pack = parse_pack(value).map_err(|error| contextualize(index, error))?;
        let resource = pack.resource();
        check_hash_namespace(resource).map_err(|error| at(index, &error.path, error.message))?;
        let hash = hash(value)?;
        if enforce_hash && content_addressed(resource.kind) {
            check_hash(resource, &hash).map_err(|error| at(index, &error.path, error.message))?;
        }
        entries.push(Entry { pack, hash });
    }
    let mut hashes = HashMap::new();
    for (index, entry) in entries.iter().enumerate() {
        let id = &entry.pack.resource().id;
        if hashes
            .insert(id, &entry.hash)
            .is_some_and(|hash| hash != &entry.hash)
        {
            return Err(at(
                index,
                "resource.id",
                format!("duplicate id {id} with differing content"),
            ));
        }
    }
    Ok(entries)
}

fn contextualize(index: usize, error: ResourceError) -> ResourceError {
    match error {
        ResourceError::Validation(error) => at(index, &error.path, error.message),
        ResourceError::Json(error) => at(index, "", error.to_string()),
    }
}

fn at(index: usize, path: &str, message: impl Into<String>) -> ResourceError {
    let suffix = if path.is_empty() {
        String::new()
    } else {
        format!(".{path}")
    };
    ValidationError::new(format!("resources[{index}]{suffix}"), message).into()
}

fn report(resources: &mut [Value]) -> Result<Value, ResourceError> {
    let entries = inspect(resources, true)?;
    let warnings = check_dependencies(&entries)?;
    let rows: Vec<_> = entries.iter().map(|entry| {
        let metadata = entry.pack.resource();
        json!({"id": metadata.id, "kind": metadata.kind, "hash": entry.hash, "version": metadata.version})
    }).collect();
    Ok(json!({"resources": rows, "warnings": warnings}))
}

fn check_dependencies(entries: &[Entry]) -> Result<Vec<String>, ResourceError> {
    let by_id: HashMap<_, _> = entries
        .iter()
        .map(|entry| (entry.pack.resource().id.as_str(), &entry.pack))
        .collect();
    let mut warnings = Vec::new();
    for (index, entry) in entries.iter().enumerate() {
        let Pack::InputMethod(method) = &entry.pack else {
            continue;
        };
        let warning = validate_input_method_dependencies(method, |id| by_id.get(id).copied())
            .map_err(|error| at(index, &error.path, error.message))?;
        if let Some(warning) = warning {
            warnings.push(warning);
        }
    }
    Ok(warnings)
}

/// Validate the links from a method against a complete resource graph resolved by ID.
/// A declared dictionary must be present; methods that don't declare one remain valid.
/// Returns a non-fatal warning if the layout lacks declared outputs for scheme letters.
pub fn validate_input_method_dependencies<'a>(
    method: &InputMethodModule,
    lookup: impl Fn(&str) -> Option<&'a Pack>,
) -> Result<Option<String>, ValidationError> {
    let find = |id: &str, path: &str, kind: ResourceKind, name: &str| {
        let pack =
            lookup(id).ok_or_else(|| ValidationError::new(path, format!("missing {name} {id}")))?;
        if pack.resource().kind != kind {
            return Err(ValidationError::new(
                path,
                format!("expected {name}; {id} is {:?}", pack.resource().kind),
            ));
        }
        Ok(pack)
    };
    let Pack::KeyboardLayout(layout) = find(
        &method.input_method.layout,
        "input_method.layout",
        ResourceKind::KeyboardLayout,
        "keyboard_layout",
    )?
    else {
        unreachable!()
    };
    let scheme = if let Some(id) = method.input_method.transliteration.as_deref() {
        let path = "input_method.transliteration";
        let Pack::Transliteration(scheme) =
            find(id, path, ResourceKind::Transliteration, "transliteration")?
        else {
            unreachable!()
        };
        if layout.layout.input == crate::LayoutInput::Direct {
            return Err(ValidationError::new(
                path,
                "a direct layout cannot use transliteration",
            ));
        }
        check_language(
            &scheme.language,
            &method.language,
            path,
            "transliteration",
            id,
        )?;
        Some(scheme)
    } else {
        let path = "input_method.layout";
        match layout.layout.input {
            crate::LayoutInput::Direct => {
                if let Some(language) = &layout.language {
                    check_language(
                        language,
                        &method.language,
                        path,
                        "keyboard layout",
                        &method.input_method.layout,
                    )?;
                }
            }
            crate::LayoutInput::Latin if !method.language.script.eq_ignore_ascii_case("Latn") => {
                return Err(ValidationError::new(
                    path,
                    "a Latin layout without a scheme must use Latin script",
                ));
            }
            crate::LayoutInput::Latin => {}
        }
        None
    };

    if let Some(id) = method.input_method.dictionary.as_deref() {
        let path = "input_method.dictionary";
        let Pack::Dictionary(dictionary) = find(id, path, ResourceKind::Dictionary, "dictionary")?
        else {
            unreachable!()
        };
        check_language(
            &dictionary.language,
            &method.language,
            path,
            "dictionary",
            id,
        )?;
    }
    Ok(scheme.and_then(|scheme| {
        let missing = missing_scheme_letters(&layout.layout, &scheme.schema);
        (!missing.is_empty()).then(|| {
            format!(
                "{}: no declared layout key output for ASCII scheme letter(s): {missing}",
                method.resource.id
            )
        })
    }))
}

fn check_language(
    actual: &LanguageIdentity,
    expected: &LanguageIdentity,
    path: &str,
    name: &str,
    id: &str,
) -> Result<(), ValidationError> {
    if actual.tag.eq_ignore_ascii_case(&expected.tag)
        && actual.script.eq_ignore_ascii_case(&expected.script)
    {
        return Ok(());
    }
    Err(ValidationError::new(
        path,
        format!(
            "{name} {id} language/script {}/{} does not match {}/{}",
            actual.tag, actual.script, expected.tag, expected.script
        ),
    ))
}

fn missing_scheme_letters(layout: &KeyboardLayout, scheme: &TransliterationSchema) -> String {
    fn letters(text: &str) -> impl Iterator<Item = u8> + '_ {
        text.bytes()
            .filter(u8::is_ascii_alphabetic)
            .map(|letter| letter.to_ascii_lowercase())
    }
    let available: BTreeSet<_> = layout
        .pages
        .iter()
        .flat_map(|page| &page.rows)
        .flat_map(|row| &row.keys)
        .flat_map(|key| {
            key.output
                .as_deref()
                .into_iter()
                .chain(key.shift.as_ref().map(|shift| shift.output.as_str()))
                .chain(key.after_consonant.as_deref())
                .chain(key.long_press.iter().map(String::as_str))
        })
        .flat_map(letters)
        .collect();
    let required: BTreeSet<_> = [
        &scheme.consonants,
        &scheme.vowels,
        &scheme.vowel_marks,
        &scheme.special_char,
        &scheme.digits,
    ]
    .into_iter()
    .flat_map(|mapping| mapping.values().flatten())
    .chain(scheme.exceptions.special_combinations.keys())
    .map(String::as_str)
    .flat_map(letters)
    .collect();
    required
        .difference(&available)
        .copied()
        .map(char::from)
        .collect()
}
