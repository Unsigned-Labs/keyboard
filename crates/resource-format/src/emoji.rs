//! Emoji data in Unicode's own formats.
//!
//! - `emoji` packs carry `emoji-test.txt` (https://unicode.org/Public/emoji/latest/emoji-test.txt),
//!   trimmed to the lines we use but in the same format. Groups keep Unicode's order; only
//!   fully-qualified sequences count; the Component group is skipped; a base emoji gets its five
//!   single-skin-tone variants when Unicode lists all five.
//! - `emoji_annotations` packs carry CLDR JSON `annotations.json` and, optionally,
//!   `annotationsDerived.json` for one language (cldr-annotations-full / -derived-full).

use std::collections::HashMap;
use std::fmt;

use serde::de::{MapAccess, Visitor};
use serde::{Deserialize, Deserializer};

use crate::ValidationError;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmojiEntry {
    pub emoji: String,
    pub tones: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmojiGroup {
    /// Unicode's group name in snake case (`smileys_emotion`, `people_body`, …).
    pub id: String,
    pub entries: Vec<EmojiEntry>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmojiCatalog {
    pub version: String,
    pub groups: Vec<EmojiGroup>,
}

const TONES: [char; 5] = ['\u{1F3FB}', '\u{1F3FC}', '\u{1F3FD}', '\u{1F3FE}', '\u{1F3FF}'];

/// The comparison key CLDR and emoji-test share: the emoji without U+FE0F.
pub fn emoji_key(emoji: &str) -> String {
    emoji.chars().filter(|&c| c != '\u{FE0F}').collect()
}

fn group_id(name: &str) -> String {
    name.to_lowercase()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect::<Vec<_>>()
        .join("_")
}

pub fn parse_emoji_test(text: &str) -> Result<EmojiCatalog, ValidationError> {
    let path = "emoji-test.txt";
    let mut version = None;
    let mut groups: Vec<EmojiGroup> = Vec::new();
    let mut in_group = false;
    let mut bases: HashMap<String, (usize, usize)> = HashMap::new();
    let mut variants: HashMap<String, HashMap<char, String>> = HashMap::new();
    for (n, line) in text.lines().enumerate() {
        if let Some(v) = line.strip_prefix("# Version:") {
            version = Some(v.trim().to_string());
            continue;
        }
        if let Some(name) = line.strip_prefix("# group:") {
            let name = name.trim();
            in_group = name != "Component";
            if in_group {
                groups.push(EmojiGroup { id: group_id(name), entries: Vec::new() });
            }
            continue;
        }
        if line.is_empty() || line.starts_with('#') || !in_group {
            continue;
        }
        let at = |m: &str| ValidationError::new(format!("{path}:{}", n + 1), m.to_string());
        let (points, rest) = line.split_once(';').ok_or_else(|| at("expected code points ; status"))?;
        if rest.split('#').next().unwrap_or_default().trim() != "fully-qualified" {
            continue;
        }
        let emoji: String = points
            .split_whitespace()
            .map(|p| u32::from_str_radix(p, 16).ok().and_then(char::from_u32).ok_or_else(|| at("bad code point")))
            .collect::<Result<_, _>>()?;
        let tones: Vec<char> = emoji.chars().filter(|c| TONES.contains(c)).collect();
        let group = groups.len() - 1;
        if tones.is_empty() {
            if bases.contains_key(&emoji_key(&emoji)) {
                return Err(at("duplicate emoji"));
            }
            bases.insert(emoji_key(&emoji), (group, groups[group].entries.len()));
            groups[group].entries.push(EmojiEntry { emoji, tones: vec![] });
        } else if tones.iter().all(|t| *t == tones[0]) {
            let base: String = emoji.chars().filter(|c| !TONES.contains(c)).collect();
            variants.entry(emoji_key(&base)).or_default().insert(tones[0], emoji);
        }
    }
    let version = version.ok_or_else(|| ValidationError::new(path, "missing # Version: line"))?;
    for (base, found) in variants {
        if let (Some(&(g, i)), true) = (bases.get(&base), found.len() == TONES.len()) {
            groups[g].entries[i].tones = TONES.iter().map(|t| found[t].clone()).collect();
        }
    }
    groups.retain(|g| !g.entries.is_empty());
    if groups.is_empty() {
        return Err(ValidationError::new(path, "contains no emoji"));
    }
    Ok(EmojiCatalog { version, groups })
}

/// One CLDR annotation: the short name (`tts`) and keywords (`default`).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Annotation {
    #[serde(default)]
    pub default: Vec<String>,
    #[serde(default)]
    pub tts: Vec<String>,
}

/// A JSON object read in file order (CLDR files list emoji in Unicode order).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ordered<T>(pub Vec<(String, T)>);

impl<'de, T: Deserialize<'de>> Deserialize<'de> for Ordered<T> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct V<T>(std::marker::PhantomData<T>);
        impl<'de, T: Deserialize<'de>> Visitor<'de> for V<T> {
            type Value = Ordered<T>;
            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("an object")
            }
            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
                let mut out = Vec::new();
                while let Some((k, v)) = map.next_entry()? {
                    out.push((k, v));
                }
                Ok(Ordered(out))
            }
        }
        deserializer.deserialize_map(V(std::marker::PhantomData))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmojiAnnotations {
    /// From `annotations.json`, then `annotationsDerived.json`, each in file order.
    pub annotations: Vec<(String, Annotation)>,
    pub derived: Vec<(String, Annotation)>,
}

#[derive(Deserialize)]
struct AnnotationsFile {
    annotations: Option<AnnotationsBody>,
    #[serde(rename = "annotationsDerived")]
    annotations_derived: Option<AnnotationsBody>,
}

#[derive(Deserialize)]
struct AnnotationsBody {
    identity: Identity,
    annotations: Ordered<Annotation>,
}

#[derive(Deserialize)]
struct Identity {
    language: String,
}

fn read_annotations(bytes: &[u8], path: &str, derived: bool, language: &str) -> Result<Vec<(String, Annotation)>, ValidationError> {
    let file: AnnotationsFile =
        serde_json::from_slice(bytes).map_err(|e| ValidationError::new(path, format!("not CLDR annotations JSON: {e}")))?;
    let body = if derived { file.annotations_derived } else { file.annotations }
        .ok_or_else(|| ValidationError::new(path, if derived { "expected annotationsDerived" } else { "expected annotations" }))?;
    let primary = language.split('-').next().unwrap_or(language);
    if !body.identity.language.eq_ignore_ascii_case(primary) {
        return Err(ValidationError::new(path, format!("annotations are for {}, the pack is {language}", body.identity.language)));
    }
    Ok(body.annotations.0)
}

pub fn parse_annotations(annotations: &[u8], derived: Option<&[u8]>, language: &str) -> Result<EmojiAnnotations, ValidationError> {
    Ok(EmojiAnnotations {
        annotations: read_annotations(annotations, "annotations.json", false, language)?,
        derived: match derived {
            Some(bytes) => read_annotations(bytes, "annotationsDerived.json", true, language)?,
            None => vec![],
        },
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const TEST: &str = "# Version: 18.0\n# group: Smileys & Emotion\n# subgroup: face-smiling\n1F600 ; fully-qualified # 😀 E1.0 grinning face\n263A FE0F ; fully-qualified # ☺️ E0.6 smiling face\n263A ; unqualified # ☺ E0.6 smiling face\n# group: People & Body\n1F44B ; fully-qualified # 👋 E0.6 waving hand\n1F44B 1F3FB ; fully-qualified # 👋🏻\n1F44B 1F3FC ; fully-qualified # 👋🏼\n1F44B 1F3FD ; fully-qualified # 👋🏽\n1F44B 1F3FE ; fully-qualified # 👋🏾\n1F44B 1F3FF ; fully-qualified # 👋🏿\n1F91D 1F3FB 200D 1FAF2 1F3FC ; fully-qualified # 🫱🏻‍🫲🏼\n# group: Component\n1F3FB ; component # 🏻\n";

    #[test]
    fn reads_groups_fully_qualified_emoji_and_tones() {
        let c = parse_emoji_test(TEST).unwrap();
        assert_eq!(c.version, "18.0");
        let ids: Vec<_> = c.groups.iter().map(|g| g.id.as_str()).collect();
        assert_eq!(ids, ["smileys_emotion", "people_body"]);
        assert_eq!(c.groups[0].entries.iter().map(|e| e.emoji.as_str()).collect::<Vec<_>>(), ["😀", "☺\u{FE0F}"]);
        assert_eq!(c.groups[1].entries[0].tones, ["👋🏻", "👋🏼", "👋🏽", "👋🏾", "👋🏿"]);
        assert_eq!(c.groups[1].entries.len(), 1);
    }

    #[test]
    fn rejects_files_without_a_version_or_emoji() {
        assert!(parse_emoji_test("# group: Smileys & Emotion\n1F600 ; fully-qualified # 😀\n").is_err());
        assert!(parse_emoji_test("# Version: 18.0\n").is_err());
        assert!(parse_emoji_test("# Version: 18.0\n# group: X\nZZZZ ; fully-qualified\n").is_err());
    }

    #[test]
    fn reads_annotations_in_file_order_for_the_pack_language() {
        let json = r#"{"annotations":{"identity":{"language":"hi"},"annotations":{"🍕":{"default":["पिज़्ज़ा"],"tts":["पिज़्ज़ा स्लाइस"]},"😀":{"default":["मुस्कान"],"tts":["मुस्कुराता चेहरा"]}}}}"#;
        let a = parse_annotations(json.as_bytes(), None, "hi").unwrap();
        assert_eq!(a.annotations[0].0, "🍕");
        assert_eq!(a.annotations[1].1.tts, ["मुस्कुराता चेहरा"]);
        assert!(parse_annotations(json.as_bytes(), None, "bn").is_err());
        assert!(parse_annotations(json.as_bytes(), Some(json.as_bytes()), "hi").is_err());
    }
}
