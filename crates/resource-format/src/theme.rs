//! Themes: W3C Design Tokens Format Module 2025.10 (DTCG, https://www.designtokens.org/tr/2025.10/)
//! in `tokens.json`. Colour tokens use the DTCG colour module (`colorSpace: "srgb"`, `components`,
//! `alpha`); names follow Material 3 colour roles (`md.sys.color.primary`, `on-surface`, …) plus a
//! `keyboard` group for key colours. Aliases (`"{md.sys.color.primary}"`) are resolved.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::ValidationError;

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Appearance {
    Light,
    Dark,
}

/// The `theme` section of a theme manifest.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct ThemeOptions {
    pub appearance: Appearance,
}

/// A namespaced DTCG extension for content DTCG does not have a token type for.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Background {
    pub image: String,
    pub brightness: f64,
}

/// Resolved tokens: colours as 0xAARRGGBB, dimensions in their unit's numbers.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Theme {
    pub colors: BTreeMap<String, u32>,
    pub dimensions: BTreeMap<String, f64>,
    pub background: Option<Background>,
}

/// Tokens every keyboard theme must define; the keyboard draws with exactly these.
pub const REQUIRED_COLORS: &[&str] = &[
    "md.sys.color.surface-container",
    "md.sys.color.primary",
    "md.sys.color.on-primary",
    "md.sys.color.secondary",
    "md.sys.color.on-surface",
    "md.sys.color.on-surface-variant",
    "md.sys.color.outline",
    "md.sys.color.shadow",
    "keyboard.separator",
    "keyboard.key.normal",
    "keyboard.key.functional",
    "keyboard.key.action",
    "keyboard.key.normal-pressed",
    "keyboard.key.functional-pressed",
    "keyboard.key.action-pressed",
    "keyboard.text.hint",
    "keyboard.text.on-pressed",
];

const PATH: &str = "tokens.json";

fn collect(group: &Map<String, Value>, prefix: &str, inherited: Option<&str>, out: &mut BTreeMap<String, (String, Value)>) -> Result<(), ValidationError> {
    let group_type = group.get("$type").and_then(Value::as_str).or(inherited);
    for (name, value) in group {
        if name.starts_with('$') {
            continue;
        }
        if name.contains(['{', '}', '.']) {
            return Err(ValidationError::new(PATH, format!("token names can't contain {{, }} or .: {name}")));
        }
        let path = if prefix.is_empty() { name.clone() } else { format!("{prefix}.{name}") };
        let Some(object) = value.as_object() else {
            return Err(ValidationError::new(PATH, format!("{path} must be a group or a token")));
        };
        if let Some(token) = object.get("$value") {
            let kind = object.get("$type").and_then(Value::as_str).or(group_type).ok_or_else(|| ValidationError::new(PATH, format!("{path} has no $type")))?;
            out.insert(path, (kind.to_string(), token.clone()));
        } else {
            collect(object, &path, group_type, out)?;
        }
    }
    Ok(())
}

fn channel(value: &Value, path: &str) -> Result<u32, ValidationError> {
    value
        .as_f64()
        .filter(|v| (0.0..=1.0).contains(v))
        .map(|v| (v * 255.0).round() as u32)
        .ok_or_else(|| ValidationError::new(PATH, format!("{path}: colour channels must be numbers from 0 to 1")))
}

fn color(value: &Value, path: &str) -> Result<u32, ValidationError> {
    let bad = |m: &str| ValidationError::new(PATH, format!("{path}: {m}"));
    let object = value.as_object().ok_or_else(|| bad("a colour value is an object"))?;
    if object.get("colorSpace").and_then(Value::as_str) != Some("srgb") {
        return Err(bad("only the srgb colour space is supported"));
    }
    let components = object.get("components").and_then(Value::as_array).filter(|c| c.len() == 3).ok_or_else(|| bad("srgb needs three components"))?;
    let alpha = match object.get("alpha") {
        Some(a) => channel(a, path)?,
        None => 255,
    };
    let [r, g, b] = [channel(&components[0], path)?, channel(&components[1], path)?, channel(&components[2], path)?];
    Ok(alpha << 24 | r << 16 | g << 8 | b)
}

pub fn parse(bytes: &[u8]) -> Result<Theme, ValidationError> {
    let root: Value = serde_json::from_slice(bytes).map_err(|e| ValidationError::new(PATH, format!("invalid JSON: {e}")))?;
    let root = root.as_object().ok_or_else(|| ValidationError::new(PATH, "must be a JSON object"))?;
    let mut tokens = BTreeMap::new();
    collect(root, "", None, &mut tokens)?;
    let resolve = |start: &str| -> Result<(String, Value), ValidationError> {
        let mut name = start.to_string();
        for _ in 0..16 {
            let (kind, value) = tokens.get(&name).ok_or_else(|| ValidationError::new(PATH, format!("unknown token {name}")))?;
            match value.as_str().and_then(|s| s.strip_prefix('{')).and_then(|s| s.strip_suffix('}')) {
                Some(alias) => name = alias.to_string(),
                None => return Ok((kind.clone(), value.clone())),
            }
        }
        Err(ValidationError::new(PATH, format!("{start}: alias chain too long")))
    };
    let mut theme = Theme::default();
    if let Some(background) = root.get("$extensions").and_then(|v| v.get("in.unsigned.keyboard")).and_then(|v| v.get("background")) {
        let background: Background = serde_json::from_value(background.clone())
            .map_err(|e| ValidationError::new(PATH, format!("background: {e}")))?;
        if !crate::safe_path(&background.image) || !(0.0..=1.0).contains(&background.brightness)
            || !(background.image.ends_with(".png") || background.image.ends_with(".jpg")) {
            return Err(ValidationError::new(PATH, "background needs a safe PNG/JPEG path and brightness from 0 to 1"));
        }
        theme.background = Some(background);
    }
    for name in tokens.keys() {
        let (kind, value) = resolve(name)?;
        match kind.as_str() {
            "color" => {
                theme.colors.insert(name.clone(), color(&value, name)?);
            }
            "dimension" => {
                let number = value.get("value").and_then(Value::as_f64).ok_or_else(|| ValidationError::new(PATH, format!("{name}: a dimension needs a value")))?;
                if !number.is_finite() || number < 0.0 {
                    return Err(ValidationError::new(PATH, format!("{name}: dimension must be finite and nonnegative")));
                }
                if name == "keyboard.border.width" && (number > 8.0 || value.get("unit").and_then(Value::as_str) != Some("px")) {
                    return Err(ValidationError::new(PATH, "keyboard.border.width must be 0–8 px"));
                }
                theme.dimensions.insert(name.clone(), number);
            }
            _ => {}
        }
    }
    for required in REQUIRED_COLORS {
        if !theme.colors.contains_key(*required) {
            return Err(ValidationError::new(PATH, format!("missing colour token {required}")));
        }
    }
    Ok(theme)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tokens(extra: &str) -> String {
        let mut groups = Vec::new();
        for name in REQUIRED_COLORS {
            let (group, leaf) = name.rsplit_once('.').unwrap();
            groups.push((group.to_string(), leaf.to_string()));
        }
        let mut root = serde_json::json!({});
        for (group, leaf) in groups {
            let mut node = &mut root;
            for part in group.split('.') {
                node = node.as_object_mut().unwrap().entry(part).or_insert(serde_json::json!({}));
            }
            node[leaf] = serde_json::json!({"$type": "color", "$value": {"colorSpace": "srgb", "components": [1, 1, 1]}});
        }
        let mut text = root.to_string();
        if !extra.is_empty() {
            text.insert_str(1, &format!("{extra},"));
        }
        text
    }

    #[test]
    fn preserves_bounded_background_extension() {
        let json = tokens(r#""$extensions":{"in.unsigned.keyboard":{"background":{"image":"background.png","brightness":0.6}}}"#);
        let resolved = serde_json::to_value(parse(json.as_bytes()).unwrap()).unwrap();
        assert_eq!(resolved["background"], serde_json::json!({"image":"background.png","brightness":0.6}));
        for value in [-0.1, 1.1] {
            let json = tokens(&format!(r#""$extensions":{{"in.unsigned.keyboard":{{"background":{{"image":"background.png","brightness":{value}}}}}}}"#));
            assert!(parse(json.as_bytes()).is_err());
        }
    }

    #[test]
    fn resolves_colours_alpha_and_aliases() {
        let json = tokens(r##""brand":{"$type":"color","base":{"$value":{"colorSpace":"srgb","components":[0.1294,0.5882,0.9529],"alpha":0.698,"hex":"#2196f3"}},"alias":{"$value":"{brand.base}"}},"gap":{"$type":"dimension","$value":{"value":6,"unit":"px"}}"##);
        let theme = parse(json.as_bytes()).unwrap();
        assert_eq!(theme.colors["brand.base"], 0xB22196F3);
        assert_eq!(theme.colors["brand.alias"], 0xB22196F3);
        assert_eq!(theme.colors["keyboard.key.normal"], 0xFFFFFFFF);
        assert_eq!(theme.dimensions["gap"], 6.0);
    }

    #[test]
    fn rejects_missing_tokens_bad_colours_and_alias_loops() {
        assert!(parse(br#"{"keyboard":{}}"#).unwrap_err().to_string().contains("missing colour token"));
        let bad = tokens(r#""x":{"$type":"color","$value":{"colorSpace":"display-p3","components":[1,1,1]}}"#);
        assert!(parse(bad.as_bytes()).is_err());
        let wide = tokens(r#""x":{"$type":"color","$value":{"colorSpace":"srgb","components":[2,1,1]}}"#);
        assert!(parse(wide.as_bytes()).is_err());
        let loop_ = tokens(r#""a":{"$type":"color","$value":"{b}"},"b":{"$type":"color","$value":"{a}"}"#);
        assert!(parse(loop_.as_bytes()).is_err());
    }
}
