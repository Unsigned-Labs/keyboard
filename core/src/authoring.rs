//! Making packs from an editor draft and opening them again (the web pack editor).
//!
//! A draft is one input method with its layout and, optionally, its scheme and word list, as JSON:
//! `{ "method": Manifest, "layout": { "manifest": Manifest, "layout": KeyboardLayout },
//!    "scheme": { "manifest": Manifest, "schema": TransliterationSchema }?,
//!    "dictionary": { "manifest": Manifest, "words": { word: count } }? }`.
//! Layouts are written as CLDR keyboard XML and word lists as AOSP combined files, with
//! manifests, hashes and sizes computed here, so a draft becomes the same packs anyone ships.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};
use unsigned_resource_format::container::{build_pack, split_packs, write_zip};
use unsigned_resource_format::{
    combined, layout, DictionaryOptions, KeyboardLayout, Manifest, Pack, Payload, ResourceKind, Theme, TransliterationSchema,
};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ThemeDraft {
    pub manifest: Manifest,
    pub theme: Theme,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LayoutDraft {
    pub manifest: Manifest,
    pub layout: KeyboardLayout,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SchemeDraft {
    pub manifest: Manifest,
    pub schema: TransliterationSchema,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct DictionaryDraft {
    pub manifest: Manifest,
    pub words: HashMap<String, u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Draft {
    pub method: Manifest,
    pub layout: LayoutDraft,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scheme: Option<SchemeDraft>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dictionary: Option<DictionaryDraft>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub themes: Vec<ThemeDraft>,
}

fn round4(v: f64) -> f64 {
    (v * 10000.0).round() / 10000.0
}

fn insert_token(root: &mut serde_json::Map<String, serde_json::Value>, path: &str, token: serde_json::Value) -> Result<(), String> {
    let parts: Vec<&str> = path.split('.').collect();
    if parts.is_empty() || parts.iter().any(|p| p.is_empty() || p.starts_with('$')) {
        return Err(format!("invalid token name {path}"));
    }
    let mut node = root;
    for part in &parts[..parts.len() - 1] {
        let entry = node
            .entry((*part).to_string())
            .or_insert_with(|| serde_json::Value::Object(serde_json::Map::new()));
        node = entry
            .as_object_mut()
            .ok_or_else(|| format!("token path conflict at {path}"))?;
    }
    node.insert(parts[parts.len() - 1].to_string(), token);
    Ok(())
}

/// Serialize a resolved Theme to W3C Design Tokens Format (DTCG 2025.10) `tokens.json`.
pub fn write_theme_dtcg(theme: &Theme) -> Result<Vec<u8>, String> {
    let mut root = serde_json::Map::new();
    for (name, &argb) in &theme.colors {
        let a = (argb >> 24) & 0xFF;
        let r = (argb >> 16) & 0xFF;
        let g = (argb >> 8) & 0xFF;
        let b = argb & 0xFF;
        let mut val = serde_json::Map::new();
        val.insert("colorSpace".into(), serde_json::json!("srgb"));
        val.insert(
            "components".into(),
            serde_json::json!([round4(r as f64 / 255.0), round4(g as f64 / 255.0), round4(b as f64 / 255.0)]),
        );
        if a < 255 {
            val.insert("alpha".into(), serde_json::json!(round4(a as f64 / 255.0)));
        }
        val.insert("hex".into(), serde_json::json!(format!("#{r:02x}{g:02x}{b:02x}")));
        insert_token(
            &mut root,
            name,
            serde_json::json!({ "$type": "color", "$value": serde_json::Value::Object(val) }),
        )?;
    }
    for (name, &value) in &theme.dimensions {
        insert_token(
            &mut root,
            name,
            serde_json::json!({ "$type": "dimension", "$value": { "value": value, "unit": "px" } }),
        )?;
    }
    if let Some(bg) = &theme.background {
        root.insert(
            "$extensions".into(),
            serde_json::json!({ "in.unsigned.keyboard": { "background": bg } }),
        );
    }
    serde_json::to_vec_pretty(&serde_json::Value::Object(root)).map_err(message)
}

fn theme_part(theme_draft: &ThemeDraft) -> Result<(String, Vec<u8>), String> {
    let mut manifest = theme_draft.manifest.clone();
    manifest.kind = ResourceKind::Theme;
    if manifest.theme.is_none() {
        return Err(format!("{}: theme manifest needs theme.appearance (light or dark)", manifest.id));
    }
    let tokens = write_theme_dtcg(&theme_draft.theme)?;
    part(manifest, vec![("tokens.json".into(), tokens)])
}

/// Build a ZIP of one or more standalone DTCG theme packs.
pub fn build_themes(themes: &[ThemeDraft]) -> Result<Vec<u8>, String> {
    if themes.is_empty() {
        return Err("Include at least one theme.".into());
    }
    let mut packs = Vec::with_capacity(themes.len());
    for theme in themes {
        packs.push(theme_part(theme)?);
    }
    write_zip(&packs).map_err(message)
}

fn message(e: impl std::fmt::Display) -> String {
    e.to_string()
}

/// One pack ZIP per part, checked by reading it back, inside one ZIP named `<id>.zip` each.
pub fn build_draft(draft: &Draft) -> Result<Vec<u8>, String> {
    let mut packs: Vec<(String, Vec<u8>)> = Vec::new();
    let locale = draft.layout.manifest.language.clone().or_else(|| draft.method.language.clone()).unwrap_or_else(|| "und".into());
    let (xml, options) = layout::write_cldr(&draft.layout.layout, &locale).map_err(message)?;
    let mut manifest = draft.layout.manifest.clone();
    manifest.kind = ResourceKind::KeyboardLayout;
    manifest.name = draft.layout.layout.name.clone();
    manifest.layout = Some(unsigned_resource_format::LayoutOptions {
        numbering: manifest.layout.as_ref().and_then(|o| o.numbering.clone()),
        ..options
    });
    packs.push(part(manifest, vec![("layout.xml".into(), xml.into_bytes())])?);
    if let Some(scheme) = &draft.scheme {
        let mut manifest = scheme.manifest.clone();
        manifest.kind = ResourceKind::Transliteration;
        // Through Value (sorted keys) so the same rules always give the same bytes and hash.
        let value = serde_json::to_value(&scheme.schema).map_err(message)?;
        let json = serde_json::to_vec_pretty(&value).map_err(message)?;
        packs.push(part(manifest, vec![("scheme.json".into(), json)])?);
    }
    if let Some(dictionary) = &draft.dictionary {
        let mut manifest = dictionary.manifest.clone();
        manifest.kind = ResourceKind::Dictionary;
        let words = unsigned_resource_format::Dictionary { words: dictionary.words.clone(), ..Default::default() };
        let locale = manifest.language.clone().unwrap_or_else(|| locale.clone());
        let (text, scale) = combined::write(&words, &locale, &manifest.name, 1);
        let word_apostrophe = manifest.dictionary.as_ref().and_then(|d| d.word_apostrophe);
        let spelling_key = manifest.dictionary.as_ref().and_then(|d| d.spelling_key.clone());
        let extends = manifest.dictionary.as_ref().and_then(|d| d.extends.clone());
        manifest.dictionary = Some(DictionaryOptions { frequency_scale: scale, frequency_counts: Some("frequency-counts.json".into()), word_apostrophe, spelling_key, extends });
        let counts = serde_json::to_vec(&serde_json::json!({ "words": dictionary.words })).map_err(message)?;
        packs.push(part(manifest, vec![("words.combined".into(), text.into_bytes()), ("frequency-counts.json".into(), counts)])?);
    }
    let mut method = draft.method.clone();
    method.kind = ResourceKind::InputMethod;
    packs.push(part(method, vec![])?);
    for theme in &draft.themes {
        packs.push(theme_part(theme)?);
    }
    write_zip(&packs).map_err(message)
}

fn part(manifest: Manifest, files: Vec<(String, Vec<u8>)>) -> Result<(String, Vec<u8>), String> {
    let id = manifest.id.clone();
    let (_, bytes) = build_pack(manifest, files).map_err(|e| format!("{id}: {e}"))?;
    Pack::from_zip(&bytes).map_err(|e| format!("{id}: {e}"))?;
    Ok((format!("{id}.zip"), bytes))
}

/// Open a file of packs holding exactly one input method and only the parts it names.
pub fn open_draft(bytes: &[u8]) -> Result<Draft, String> {
    let mut packs: Vec<Pack> = Vec::new();
    for file in split_packs(bytes).map_err(message)? {
        packs.push(Pack::from_zip(&file).map_err(message)?);
    }
    let methods: Vec<&Pack> = packs.iter().filter(|p| p.kind() == ResourceKind::InputMethod).collect();
    let [method] = methods.as_slice() else {
        return Err("Open a file with exactly one input method.".into());
    };
    let Payload::InputMethod(im) = &method.payload else { unreachable!() };
    let find = |id: Option<&String>, kind: ResourceKind| id.and_then(|id| packs.iter().find(|p| &p.manifest.id == id && p.kind() == kind));
    let layout = find(Some(&im.layout), ResourceKind::KeyboardLayout).ok_or("The file must hold the method's layout.")?;
    let scheme = find(im.transliteration.as_ref(), ResourceKind::Transliteration);
    let dictionary = find(im.dictionary.as_ref(), ResourceKind::Dictionary);
    let mut themes: Vec<&Pack> = packs.iter().filter(|p| p.kind() == ResourceKind::Theme).collect();
    themes.sort_by(|a, b| a.manifest.id.cmp(&b.manifest.id));
    if packs.len() != 2 + usize::from(scheme.is_some()) + usize::from(dictionary.is_some()) + themes.len() {
        return Err("Open a single input method with only its layout, scheme, word list and themes.".into());
    }
    let Payload::KeyboardLayout(projection) = &layout.payload else { unreachable!() };
    Ok(Draft {
        method: method.manifest.clone(),
        layout: LayoutDraft { manifest: layout.manifest.clone(), layout: projection.clone() },
        scheme: scheme.map(|p| match &p.payload {
            Payload::Transliteration(schema) => SchemeDraft { manifest: p.manifest.clone(), schema: (**schema).clone() },
            _ => unreachable!(),
        }),
        dictionary: dictionary.map(|p| match &p.payload {
            Payload::Dictionary(d) => DictionaryDraft { manifest: p.manifest.clone(), words: d.words.clone() },
            _ => unreachable!(),
        }),
        themes: themes
            .into_iter()
            .map(|p| match &p.payload {
                Payload::Theme(theme) => ThemeDraft { manifest: p.manifest.clone(), theme: theme.clone() },
                _ => unreachable!(),
            })
            .collect(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::fixture;

    /// The synthetic fixture style: toy scheme on the fixture letters layout.
    fn fixture_draft() -> Draft {
        let bundle = write_zip(&[
            ("a.zip".into(), fixture("org.example.input.toy")),
            ("b.zip".into(), fixture("org.example.layout.letters")),
            ("c.zip".into(), fixture("org.example.transliteration.toy")),
        ])
        .unwrap();
        open_draft(&bundle).unwrap()
    }

    #[test]
    fn the_same_draft_always_gives_the_same_bytes() {
        let draft = fixture_draft();
        let first = build_draft(&draft).unwrap();
        for _ in 0..5 {
            let again = open_draft(&build_draft(&draft).unwrap()).unwrap();
            assert_eq!(build_draft(&again).unwrap(), first);
        }
    }

    #[test]
    fn a_file_with_two_methods_is_not_a_draft() {
        let bundle = write_zip(&[
            ("a.zip".into(), fixture("org.example.input.toy")),
            ("b.zip".into(), fixture("org.example.input.latin")),
        ])
        .unwrap();
        assert_eq!(open_draft(&bundle).unwrap_err(), "Open a file with exactly one input method.");
    }

    #[test]
    fn themes_round_trip_deterministically_through_dtcg_tokens() {
        let mut draft = fixture_draft();
        let dark = Pack::from_zip(&fixture("org.example.theme.dark")).unwrap();
        let Payload::Theme(mut theme) = dark.payload else { unreachable!() };
        theme.dimensions.insert("keyboard.key.radius".into(), 8.0);
        theme.dimensions.insert("keyboard.border.width".into(), 1.0);
        draft.themes.push(ThemeDraft { manifest: dark.manifest, theme });
        let first = build_draft(&draft).unwrap();
        let reopened = open_draft(&first).unwrap();
        assert_eq!(reopened.themes.len(), 1);
        assert_eq!(reopened.themes[0].theme.dimensions["keyboard.key.radius"], 8.0);
        assert_eq!(reopened.themes[0].theme.dimensions["keyboard.border.width"], 1.0);
        assert_eq!(reopened.themes[0].theme.colors["md.sys.color.surface-container"], 0xFF111111);
        assert_eq!(build_draft(&reopened).unwrap(), first);

        let standalone = build_themes(&draft.themes).unwrap();
        let packs = split_packs(&standalone).unwrap();
        assert_eq!(packs.len(), 1);
        let parsed = Pack::from_zip(&packs[0]).unwrap();
        assert_eq!(parsed.kind(), ResourceKind::Theme);
    }
}

/// Round trips pinned to the real Assamese style (`--features pack-sources`).
#[cfg(all(test, feature = "pack-sources"))]
mod source_tests {
    use super::*;
    use crate::testing::{index_entry_json, pack};
    use crate::Engine;

    fn assamese_draft() -> Draft {
        let bundle = write_zip(&[
            ("a.zip".into(), pack("in.unsigned.input.as.phonetic")),
            ("b.zip".into(), pack("in.unsigned.layout.qwerty")),
            ("c.zip".into(), pack("in.unsigned.transliteration.as")),
        ])
        .unwrap();
        open_draft(&bundle).unwrap()
    }

    #[test]
    fn a_draft_round_trips_through_cldr_xml_and_combined_words() {
        let mut draft = assamese_draft();
        assert_eq!(draft.layout.layout.name, "QWERTY");
        draft.method.id = "org.example.input.as.mine".into();
        draft.layout.manifest.id = "org.example.layout.mine".into();
        draft.scheme.as_mut().unwrap().manifest.id = "org.example.transliteration.mine".into();
        let im = draft.method.input_method.as_mut().unwrap();
        im.layout = "org.example.layout.mine".into();
        im.transliteration = Some("org.example.transliteration.mine".into());
        im.dictionary = Some("org.example.dictionary.mine".into());
        draft.method.requires = vec![
            unsigned_resource_format::Requirement { id: "org.example.layout.mine".into(), version: "^1.0.0".into(), optional: false },
            unsigned_resource_format::Requirement { id: "org.example.transliteration.mine".into(), version: "^1.0.0".into(), optional: false },
            unsigned_resource_format::Requirement { id: "org.example.dictionary.mine".into(), version: "^1.0.0".into(), optional: true },
        ];
        draft.layout.layout.pages[0].rows[0].keys[0].output = Some("z".into());
        let mut dictionary_manifest = draft.scheme.as_ref().unwrap().manifest.clone();
        dictionary_manifest.id = "org.example.dictionary.mine".into();
        dictionary_manifest.name = "My words".into();
        dictionary_manifest.dictionary = None;
        draft.dictionary = Some(DictionaryDraft {
            manifest: dictionary_manifest,
            words: HashMap::from([("নদী".to_string(), 1000), ("নদ".to_string(), 10)]),
        });
        let bytes = build_draft(&draft).unwrap();
        let reopened = open_draft(&bytes).unwrap();
        assert_eq!(reopened.layout.layout.pages[0].rows[0].keys[0].output.as_deref(), Some("z"));
        assert_eq!(reopened.dictionary.as_ref().unwrap().words["নদী"], 1000);
        assert_eq!(reopened.dictionary.as_ref().unwrap().words["নদ"], 10);

        let mut engine = Engine::new();
        let qwerty = pack("in.unsigned.layout.qwerty");
        engine.add_bundled_entry(&index_entry_json(&qwerty, false), qwerty).unwrap();
        let plan: serde_json::Value = serde_json::from_str(&engine.plan_import(&bytes).unwrap()).unwrap();
        assert_eq!(plan["packs"].as_array().unwrap().len(), 4);
        engine.import(&bytes, false).unwrap();
        let candidates: serde_json::Value = serde_json::from_str(&engine.candidates("org.example.input.as.mine", "nod", 3)).unwrap();
        assert_eq!(candidates[0]["text"], "নদ");
        assert_eq!(candidates[1]["text"], "নদী");
    }

    #[test]
    fn the_same_draft_always_gives_the_same_bytes() {
        let draft = assamese_draft();
        let first = build_draft(&draft).unwrap();
        for _ in 0..5 {
            let again = open_draft(&build_draft(&draft).unwrap()).unwrap();
            assert_eq!(build_draft(&again).unwrap(), first);
        }
    }

    #[test]
    fn a_file_with_two_methods_is_not_a_draft() {
        let bundle = write_zip(&[
            ("a.zip".into(), pack("in.unsigned.input.as.phonetic")),
            ("b.zip".into(), pack("in.unsigned.input.en")),
        ])
        .unwrap();
        assert_eq!(open_draft(&bundle).unwrap_err(), "Open a file with exactly one input method.");
    }
}
