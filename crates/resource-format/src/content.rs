//! Small payloads: kaomoji lists (our format; no standard exists) and CLDR numbering data.

use std::collections::{BTreeMap, HashSet};

use serde::{Deserialize, Serialize};

use crate::ValidationError;

/// `kaomoji.json`: `{"categories": [{"id": "happy", "name": {"en": "Happy"}, "items": ["(^_^)"]}]}`.
/// Apps label known category ids with their own translated strings; `name` labels the others.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct KaomojiList {
    pub categories: Vec<KaomojiCategory>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct KaomojiCategory {
    pub id: String,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub name: BTreeMap<String, String>,
    pub items: Vec<String>,
}

pub fn parse_kaomoji(bytes: &[u8]) -> Result<KaomojiList, ValidationError> {
    let path = "kaomoji.json";
    let list: KaomojiList = serde_json::from_slice(bytes).map_err(|e| ValidationError::new(path, format!("{e}")))?;
    if list.categories.is_empty() {
        return Err(ValidationError::new(path, "needs at least one category"));
    }
    let mut ids = HashSet::new();
    let mut items = HashSet::new();
    for (i, category) in list.categories.iter().enumerate() {
        let cp = format!("{path}: categories[{i}]");
        if category.id.is_empty() || !ids.insert(category.id.as_str()) {
            return Err(ValidationError::new(cp, "category ids must be unique and non-empty"));
        }
        if category.items.is_empty() {
            return Err(ValidationError::new(cp, "needs at least one item"));
        }
        for item in &category.items {
            if !(1..=24).contains(&item.chars().count()) || item.contains(['\n', '\t']) || !items.insert(item.as_str()) {
                return Err(ValidationError::new(cp, format!("items must be unique, 1-24 characters, one line: {item:?}")));
            }
        }
    }
    Ok(list)
}

/// From CLDR `supplemental/numberingSystems.json` and `main/<lang>/numbers.json`.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct NumberingData {
    /// Numbering system id → its ten digits (numeric systems only).
    pub digits: BTreeMap<String, Vec<String>>,
    /// Language → its default and native numbering systems.
    pub languages: BTreeMap<String, LanguageNumbering>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct LanguageNumbering {
    pub default: String,
    pub native: Option<String>,
}

impl NumberingData {
    /// The ten digits a language writes natively, if CLDR lists a native numbering system.
    pub fn native_digits(&self, language: &str) -> Option<&[String]> {
        let primary = language.split('-').next().unwrap_or(language);
        let system = self.languages.get(primary)?.native.as_deref()?;
        self.digits.get(system).map(Vec::as_slice)
    }
}

#[derive(Deserialize)]
struct SystemsFile {
    supplemental: Systems,
}

#[derive(Deserialize)]
struct Systems {
    #[serde(rename = "numberingSystems")]
    numbering_systems: BTreeMap<String, System>,
}

#[derive(Deserialize)]
struct System {
    #[serde(rename = "_type")]
    kind: String,
    #[serde(rename = "_digits", default)]
    digits: Option<String>,
}

#[derive(Deserialize)]
struct NumbersFile {
    main: BTreeMap<String, NumbersLocale>,
}

#[derive(Deserialize)]
struct NumbersLocale {
    numbers: Numbers,
}

#[derive(Deserialize)]
struct Numbers {
    #[serde(rename = "defaultNumberingSystem")]
    default: String,
    #[serde(rename = "otherNumberingSystems", default)]
    other: BTreeMap<String, String>,
}

pub fn parse_numbering(systems: &[u8], numbers: &[(&str, &[u8])]) -> Result<NumberingData, ValidationError> {
    let file: SystemsFile = serde_json::from_slice(systems)
        .map_err(|e| ValidationError::new("numberingSystems.json", format!("not CLDR numberingSystems JSON: {e}")))?;
    let mut data = NumberingData::default();
    for (id, system) in file.supplemental.numbering_systems {
        if system.kind != "numeric" {
            continue;
        }
        let digits: Vec<String> = system.digits.unwrap_or_default().chars().map(String::from).collect();
        if digits.len() != 10 {
            return Err(ValidationError::new("numberingSystems.json", format!("{id} must list ten digits")));
        }
        data.digits.insert(id, digits);
    }
    for (path, bytes) in numbers {
        let file: NumbersFile =
            serde_json::from_slice(bytes).map_err(|e| ValidationError::new(*path, format!("not CLDR numbers JSON: {e}")))?;
        for (locale, entry) in file.main {
            let numbering = LanguageNumbering { default: entry.numbers.default, native: entry.numbers.other.get("native").cloned() };
            for system in std::iter::once(&numbering.default).chain(numbering.native.iter()) {
                if !data.digits.contains_key(system) {
                    return Err(ValidationError::new(*path, format!("{locale} uses {system}, which numberingSystems.json doesn't list")));
                }
            }
            data.languages.insert(locale, numbering);
        }
    }
    Ok(data)
}

#[cfg(test)]
mod tests {
    use super::*;

    const SYSTEMS: &str = r#"{"supplemental":{"version":{"_cldrVersion":"49"},"numberingSystems":{"beng":{"_digits":"০১২৩৪৫৬৭৮৯","_type":"numeric"},"latn":{"_digits":"0123456789","_type":"numeric"},"roman":{"_rules":"x","_type":"algorithmic"}}}}"#;
    const AS: &str = r#"{"main":{"as":{"identity":{"language":"as"},"numbers":{"defaultNumberingSystem":"beng","otherNumberingSystems":{"native":"beng"}}}}}"#;

    #[test]
    fn native_digits_come_from_the_language_native_system() {
        let data = parse_numbering(SYSTEMS.as_bytes(), &[("as.json", AS.as_bytes())]).unwrap();
        assert_eq!(data.native_digits("as").unwrap().join(""), "০১২৩৪৫৬৭৮৯");
        assert_eq!(data.native_digits("as-IN").unwrap()[1], "১");
        assert_eq!(data.native_digits("fr"), None);
        let unknown = AS.replace("\"native\":\"beng\"", "\"native\":\"deva\"");
        assert!(parse_numbering(SYSTEMS.as_bytes(), &[("as.json", unknown.as_bytes())]).is_err());
    }

    #[test]
    fn kaomoji_ids_and_items_are_unique() {
        let ok = br#"{"categories":[{"id":"happy","items":["(^_^)","(^o^)"]}]}"#;
        assert_eq!(parse_kaomoji(ok).unwrap().categories[0].items[1], "(^o^)");
        assert!(parse_kaomoji(br#"{"categories":[{"id":"a","items":["x"]},{"id":"a","items":["y"]}]}"#).is_err());
        assert!(parse_kaomoji(br#"{"categories":[{"id":"a","items":["x","x"]}]}"#).is_err());
        assert!(parse_kaomoji(br#"{"categories":[{"id":"a","items":[]}]}"#).is_err());
    }
}
