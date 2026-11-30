//! Keyboard layouts: CLDR Keyboard 3.0 XML (UTS #35 Part 7) in, the runtime projection out.
//!
//! The stored payload is `layout.xml`, a CLDR `keyboard3` document with a `touch` form. CLDR leaves
//! platform keys out of scope ("Fn, Numpad, IME swap keys…"), so delete, enter, the symbols key and
//! the input-method key are `gap` keys in the XML whose ids the manifest's `layout.frame` list names
//! (an empty slot for any other CLDR tool). Everything else is plain CLDR:
//!
//! - layer `base` is the first page; other non-shift layers are further pages, in document order;
//! - a layer with `modifiers="shift"` is the shifted form of the page whose key switches to it;
//! - a key with `layerId` switches to that layer (shift key or page key), its label is a `display`;
//! - `output=" "` is the space bar; leading `gap` keys indent a row;
//! - `longPressKeyIds` lists the long-press alternatives (`longPressDefaultKeyId` first);
//! - `transform from="($[set])X" to="$1Y"` types Y instead of X right after a character in `set`
//!   (the vowel sign after a consonant);
//! - normalization-disabled layouts may instead use ordered literal/marker transform groups.
//!   Other transform syntax is refused rather than silently approximated.
//!
//! Apps never read the XML: they get [`KeyboardLayout`], the same projection as before, from the core.

use std::collections::{BTreeMap, HashMap, HashSet};

use serde::{Deserialize, Serialize};

use crate::ValidationError;

/// How the text a key produces reaches the app.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum LayoutInput {
    /// Keys type Latin letters that the input method's transliteration turns into the script.
    Latin,
    /// Keys type their output directly (a native-script layout).
    Direct,
}

/// What a layout is used for. `letters` layouts are picked by input methods; the others are the
/// pages and pads the app shows for symbols and for particular kinds of text field.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Hash, PartialOrd, Ord, Default)]
#[serde(rename_all = "snake_case")]
pub enum LayoutRole {
    #[default]
    Letters,
    Symbols,
    Numeric,
    NumericSigned,
    Decimal,
    DecimalSigned,
    Tel,
    Email,
    Url,
    Password,
}

/// What a key does besides (or instead of) typing text.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum KeyAction {
    Shift,
    Delete,
    Enter,
    Space,
    /// Show another page of this layout (`target`).
    Page,
    /// Show the app's numbers and symbols pages (or go back to letters from them).
    Symbols,
    /// Switch to the next enabled input method.
    NextInputMethod,
}

/// Platform keys a layout places through its manifest `frame` list.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum FrameAction {
    Delete,
    Enter,
    Symbols,
    NextInputMethod,
}

impl From<FrameAction> for KeyAction {
    fn from(value: FrameAction) -> Self {
        match value {
            FrameAction::Delete => Self::Delete,
            FrameAction::Enter => Self::Enter,
            FrameAction::Symbols => Self::Symbols,
            FrameAction::NextInputMethod => Self::NextInputMethod,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct FrameKey {
    pub action: FrameAction,
    pub label: String,
}

/// The `layout` section of a keyboard_layout manifest.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct LayoutOptions {
    pub input: LayoutInput,
    #[serde(default)]
    pub role: LayoutRole,
    /// Gap key id in `layout.xml` → the platform key placed there.
    #[serde(default)]
    pub frame: BTreeMap<String, FrameKey>,
    /// CLDR numbering system for the number row and digit hints (`beng`, `deva`, `latn`). Without
    /// it, direct layouts use their language's native numbering system from the CLDR data pack.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub numbering: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ShiftedKey {
    pub label: String,
    pub output: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LayoutKey {
    /// Text shown on the key. Defaults to `output`.
    #[serde(default)]
    pub label: Option<String>,
    /// Text the key types.
    #[serde(default)]
    pub output: Option<String>,
    /// Label/output while shift is active, when it isn't the upper case of `output`.
    #[serde(default)]
    pub shift: Option<ShiftedKey>,
    /// Text typed instead of `output` right after one of `composition.consonants`.
    #[serde(default)]
    pub after_consonant: Option<String>,
    /// Alternatives offered on long press; the first is preselected.
    #[serde(default)]
    pub long_press: Vec<String>,
    /// Width relative to a regular key.
    #[serde(default = "one")]
    pub width: f32,
    #[serde(default)]
    pub action: Option<KeyAction>,
    /// Page id for `action: page`.
    #[serde(default)]
    pub target: Option<String>,
}

fn one() -> f32 {
    1.0
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LayoutRow {
    /// Empty space before the first key, in key widths.
    #[serde(default)]
    pub offset: f32,
    pub keys: Vec<LayoutKey>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LayoutPage {
    pub id: String,
    pub rows: Vec<LayoutRow>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Composition {
    /// Characters after which `after_consonant` outputs apply.
    #[serde(default)]
    pub consonants: Vec<String>,
    /// Ordered CLDR simple-transform groups. Literal/marker subset, normalization disabled.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub transforms: Vec<Vec<crate::literal::LiteralTransform>>,
}

/// The runtime projection apps render.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct KeyboardLayout {
    pub name: String,
    pub input: LayoutInput,
    #[serde(default)]
    pub role: LayoutRole,
    #[serde(default)]
    pub composition: Composition,
    /// The first page is shown first.
    pub pages: Vec<LayoutPage>,
    /// The script's digits 0 to 9 (from CLDR numbering systems), for the number row and hints.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub digits: Vec<String>,
}

fn err(path: impl Into<String>, message: impl Into<String>) -> ValidationError {
    ValidationError::new(path, message)
}

impl KeyboardLayout {
    pub fn validate(&self, path: &str) -> Result<(), ValidationError> {
        if self.composition.transforms.len() > 16 || self.composition.transforms.iter().map(Vec::len).sum::<usize>() > 4096 {
            return Err(err(path, "literal transform program exceeds limits"));
        }
        for group in &self.composition.transforms {
            if group.is_empty() { return Err(err(path, "empty transform group")); }
            for rule in group { rule.validate().map_err(|e| err(path, e))?; }
        }
        for page in &self.pages {
            for key in page.rows.iter().flat_map(|r| &r.keys) {
                for output in key.output.iter().chain(key.shift.iter().map(|s| &s.output)).chain(key.long_press.iter()) {
                    if output.contains("\\m{") {
                        if self.composition.transforms.is_empty() { return Err(err(path, "marker output requires literal transforms")); }
                        crate::literal::projection_atoms(output).map_err(|e| err(path, e))?;
                    }
                }
            }
        }
        if self.name.trim().is_empty() {
            return Err(err(format!("{path}.name"), "cannot be empty"));
        }
        if self.pages.is_empty() {
            return Err(err(format!("{path}.pages"), "must have at least one page"));
        }
        let ids: HashSet<&str> = self.pages.iter().map(|p| p.id.as_str()).collect();
        if ids.len() != self.pages.len() {
            return Err(err(format!("{path}.pages"), "page ids must be unique"));
        }
        for (pi, page) in self.pages.iter().enumerate() {
            let ppath = format!("{path}.pages[{pi}]");
            if page.rows.is_empty() {
                return Err(err(format!("{ppath}.rows"), "must have at least one row"));
            }
            for (ri, row) in page.rows.iter().enumerate() {
                let rpath = format!("{ppath}.rows[{ri}]");
                if row.keys.is_empty() {
                    return Err(err(format!("{rpath}.keys"), "must have at least one key"));
                }
                if !(0.0..=4.0).contains(&row.offset) {
                    return Err(err(format!("{rpath}.offset"), "must be between 0 and 4"));
                }
                for (ki, key) in row.keys.iter().enumerate() {
                    key.validate(&format!("{rpath}.keys[{ki}]"), &ids)?;
                }
            }
        }
        Ok(())
    }
}

impl LayoutKey {
    fn validate(&self, path: &str, page_ids: &HashSet<&str>) -> Result<(), ValidationError> {
        if !(0.25..=10.0).contains(&self.width) {
            return Err(err(format!("{path}.width"), "must be between 0.25 and 10"));
        }
        match self.action {
            None if self.output.as_deref().unwrap_or("").is_empty() => {
                return Err(err(format!("{path}.output"), "a key without an action must type something"));
            }
            Some(KeyAction::Page) if !self.target.as_deref().is_some_and(|t| page_ids.contains(t)) => {
                return Err(err(format!("{path}.target"), "a page key needs the id of a page in this layout"));
            }
            Some(action) if action != KeyAction::Space && self.label.as_deref().unwrap_or("").is_empty() => {
                return Err(err(format!("{path}.label"), "action keys need a label"));
            }
            _ => {}
        }
        Ok(())
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Escaping (UTS #35 Part 7 "Escaping": \u{…} for marks, controls and non-space whitespace)      */
/* -------------------------------------------------------------------------------------------- */

fn unescape(text: &str, path: &str) -> Result<String, ValidationError> {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(i) = rest.find("\\u{") {
        out.push_str(&rest[..i]);
        let tail = &rest[i + 3..];
        let end = tail.find('}').ok_or_else(|| err(path, "unterminated \\u{…} escape"))?;
        for hex in tail[..end].split_whitespace() {
            let c = u32::from_str_radix(hex, 16)
                .ok()
                .and_then(char::from_u32)
                .ok_or_else(|| err(path, format!("bad \\u{{{hex}}} escape")))?;
            out.push(c);
        }
        rest = &tail[end + 1..];
    }
    out.push_str(rest);
    Ok(out)
}

fn needs_escape(c: char) -> bool {
    c == '\\' || (c.is_whitespace() && c != ' ') || c.is_control() || is_mark(c)
}

/// General category M, for the scripts and symbols our layouts use. Unicode marks outside these
/// blocks are still accepted when reading; they are just written unescaped.
fn is_mark(c: char) -> bool {
    matches!(c as u32,
        0x0300..=0x036F | 0x0900..=0x0903 | 0x093A..=0x093C | 0x093E..=0x094F | 0x0951..=0x0957
        | 0x0962..=0x0963 | 0x0981..=0x0983 | 0x09BC | 0x09BE..=0x09C4 | 0x09C7..=0x09C8
        | 0x09CB..=0x09CD | 0x09D7 | 0x09E2..=0x09E3 | 0x09FE | 0x200C..=0x200D | 0xFE00..=0xFE0F)
}

fn escape_output_attr(text: &str) -> String {
    if !text.contains("\\m{") { return escape_attr(text); }
    // Named marker escapes are syntax, not a literal backslash followed by text.
    crate::literal::projection_atoms(text).expect("validated key markers").iter().map(|a| match a {
        crate::literal::Atom::Text(c) => escape_attr(&c.to_string()),
        crate::literal::Atom::Marker(id) => format!("\\m{{{id}}}"),
    }).collect()
}

fn escape_attr(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            c if needs_escape(c) => out.push_str(&format!("\\u{{{:x}}}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/* -------------------------------------------------------------------------------------------- */
/* Reading                                                                                       */
/* -------------------------------------------------------------------------------------------- */

#[derive(Default)]
struct KeyDef {
    output: Option<String>,
    gap: bool,
    width: f32,
    layer: Option<String>,
    long_press: Vec<String>,
    long_press_default: Option<String>,
}

struct Layer {
    id: String,
    shift: bool,
    rows: Vec<Vec<String>>,
}

/// Parse a CLDR keyboard3 document with the manifest options into the runtime projection.
pub fn parse_cldr(xml: &str, options: &LayoutOptions) -> Result<KeyboardLayout, ValidationError> {
    let p = "layout.xml";
    let doc = roxmltree::Document::parse(xml).map_err(|e| err(p, format!("invalid XML: {e}")))?;
    let root = doc.root_element();
    if root.tag_name().name() != "keyboard3" {
        return Err(err(p, "the root element must be <keyboard3>"));
    }
    if root.attribute("locale").is_none() || root.attribute("conformsTo").is_none() {
        return Err(err(p, "<keyboard3> needs locale and conformsTo"));
    }
    let child = |name: &str| root.children().find(|n| n.has_tag_name(name));
    let name = child("info")
        .and_then(|n| n.attribute("name"))
        .filter(|n| !n.trim().is_empty())
        .ok_or_else(|| err(format!("{p}/info"), "needs a name"))?;
    let name = unescape(name, &format!("{p}/info"))?;

    let mut keys: HashMap<String, KeyDef> = HashMap::new();
    for (i, node) in child("keys").into_iter().flat_map(|n| n.children()).filter(|n| n.has_tag_name("key")).enumerate() {
        let kp = format!("{p}/keys/key[{i}]");
        let id = node.attribute("id").ok_or_else(|| err(&kp, "needs an id"))?.to_string();
        let width = match node.attribute("width") {
            Some(w) => w.parse::<f32>().map_err(|_| err(&kp, "width must be a number"))?,
            None => 1.0,
        };
        let output = node.attribute("output").map(|o| unescape(o, &kp)).transpose()?;
        if output.as_ref().is_some_and(|o| o.contains("\\m{")) {
            let atoms = crate::literal::parse(node.attribute("output").unwrap(), false).map_err(|e| err(&kp, e))?;
            if atoms.windows(3).any(|w| w == [crate::literal::Atom::Text('\\'), crate::literal::Atom::Text('m'), crate::literal::Atom::Text('{')]) {
                return Err(err(&kp, "literal marker-looking output is outside the supported subset"));
            }
        }
        let def = KeyDef {
            output,
            gap: node.attribute("gap") == Some("true"),
            width,
            layer: node.attribute("layerId").map(str::to_string),
            long_press: node
                .attribute("longPressKeyIds")
                .map(|ids| ids.split_whitespace().map(str::to_string).collect())
                .unwrap_or_default(),
            long_press_default: node.attribute("longPressDefaultKeyId").map(str::to_string),
        };
        if !def.gap && def.output.is_none() && def.layer.is_none() {
            return Err(err(&kp, format!("key {id} needs output, gap or layerId")));
        }
        if def.gap && (def.output.is_some() || def.layer.is_some() || !def.long_press.is_empty()) {
            return Err(err(&kp, format!("gap key {id} can't have output, layerId or long press")));
        }
        if keys.insert(id.clone(), def).is_some() {
            return Err(err(&kp, format!("duplicate key id {id}")));
        }
    }

    let mut displays: HashMap<String, String> = HashMap::new();
    let mut output_displays: HashMap<String, String> = HashMap::new();
    for (i, node) in child("displays").into_iter().flat_map(|n| n.children()).filter(|n| n.has_tag_name("display")).enumerate() {
        let dp = format!("{p}/displays/display[{i}]");
        let display = unescape(node.attribute("display").ok_or_else(|| err(&dp, "needs display"))?, &dp)?;
        match (node.attribute("keyId"), node.attribute("output")) {
            (Some(id), None) => {
                displays.insert(id.to_string(), display);
            }
            (None, Some(output)) => {
                output_displays.insert(unescape(output, &dp)?, display);
            }
            _ => return Err(err(&dp, "needs exactly one of keyId or output")),
        }
    }

    let layers_node = root
        .children()
        .filter(|n| n.has_tag_name("layers"))
        .find(|n| n.attribute("formId") == Some("touch"))
        .ok_or_else(|| err(p, "needs <layers formId=\"touch\">"))?;
    let mut layers = Vec::new();
    for (i, node) in layers_node.children().filter(|n| n.has_tag_name("layer")).enumerate() {
        let lp = format!("{p}/layers/layer[{i}]");
        let id = node.attribute("id").ok_or_else(|| err(&lp, "touch layers need an id"))?;
        let shift = match node.attribute("modifiers").map(str::trim) {
            None | Some("none") => false,
            Some("shift") => true,
            Some(other) => return Err(err(&lp, format!("unsupported modifiers {other:?}"))),
        };
        let rows = node
            .children()
            .filter(|n| n.has_tag_name("row"))
            .map(|r| r.attribute("keys").unwrap_or("").split_whitespace().map(str::to_string).collect::<Vec<_>>())
            .collect::<Vec<_>>();
        layers.push(Layer { id: id.to_string(), shift, rows });
    }
    if layers.first().map(|l| l.id.as_str()) != Some("base") {
        return Err(err(p, "the first touch layer must be id=\"base\""));
    }
    let layer_ids: HashSet<&str> = layers.iter().map(|l| l.id.as_str()).collect();
    if layer_ids.len() != layers.len() {
        return Err(err(p, "layer ids must be unique"));
    }

    let mut sets: HashMap<String, Vec<String>> = HashMap::new();
    for node in child("variables").into_iter().flat_map(|n| n.children()).filter(|n| n.has_tag_name("set")) {
        let id = node.attribute("id").unwrap_or_default().to_string();
        let value = unescape(node.attribute("value").unwrap_or_default(), &format!("{p}/variables/set"))?;
        sets.insert(id, value.split_whitespace().map(str::to_string).collect());
    }
    let mut after: HashMap<String, String> = HashMap::new();
    let mut consonant_set: Option<String> = None;
    let mut literal_groups: Vec<Vec<crate::literal::LiteralTransform>> = Vec::new();
    let literal_mode = child("settings").and_then(|n| n.attribute("normalization")) == Some("disabled");
    if literal_mode {
        for transforms in root.children().filter(|n| n.has_tag_name("transforms")) {
            if transforms.attribute("type") != Some("simple") {
                return Err(err(p, "only simple literal transforms are supported"));
            }
            for group in transforms.children().filter(|n| n.is_element()) {
                if !group.has_tag_name("transformGroup") {
                    return Err(err(p, "literal transforms require transformGroup"));
                }
                let mut rules = Vec::new();
                for node in group.children().filter(|n| n.is_element()) {
                    if !node.has_tag_name("transform") || node.attributes().any(|a| !["from", "to"].contains(&a.name())) {
                        return Err(err(p, "unsupported literal transform element or attribute"));
                    }
                    let rule = crate::literal::LiteralTransform {
                        from: node.attribute("from").ok_or_else(|| err(p, "transform needs from"))?.into(),
                        to: node.attribute("to").ok_or_else(|| err(p, "transform needs to"))?.into(),
                    };
                    rule.validate().map_err(|e| err(p, e))?;
                    rules.push(rule);
                }
                if rules.is_empty() { return Err(err(p, "empty transform group")); }
                literal_groups.push(rules);
            }
        }
    }
    for (i, node) in root.descendants().filter(|n| !literal_mode && n.has_tag_name("transform")).enumerate() {
        let tp = format!("{p}/transforms/transform[{i}]");
        let parent_type = node.ancestors().find(|n| n.has_tag_name("transforms")).and_then(|n| n.attribute("type"));
        if parent_type != Some("simple") {
            return Err(err(&tp, "only simple transforms are supported"));
        }
        let from = unescape(node.attribute("from").unwrap_or_default(), &tp)?;
        let to = unescape(node.attribute("to").unwrap_or_default(), &tp)?;
        let unsupported = || err(&tp, "supported form: from=\"($[set])X\" to=\"$1Y\"");
        let rest = from.strip_prefix("($[").ok_or_else(unsupported)?;
        let (set, typed) = rest.split_once("])").ok_or_else(unsupported)?;
        let replacement = to.strip_prefix("$1").ok_or_else(unsupported)?;
        if typed.is_empty() || replacement.is_empty() || !sets.contains_key(set) {
            return Err(unsupported());
        }
        if consonant_set.get_or_insert_with(|| set.to_string()) != set {
            return Err(err(&tp, "all transforms must use the same set"));
        }
        after.insert(typed.to_string(), replacement.to_string());
    }
    let consonants = consonant_set
        .as_deref()
        .or(sets.contains_key("consonants").then_some("consonants"))
        .and_then(|s| sets.get(s).cloned())
        .unwrap_or_default();

    let key_def = |id: &str, path: &str| keys.get(id).ok_or_else(|| err(path, format!("unknown key id {id}")));
    // A page's shift layer is the shift layer one of its keys switches to.
    let mut shift_of: HashMap<&str, &Layer> = HashMap::new();
    for layer in layers.iter().filter(|l| !l.shift) {
        for id in layer.rows.iter().flatten() {
            if let Some(target) = keys.get(id).and_then(|k| k.layer.as_deref()) {
                if let Some(shift) = layers.iter().find(|l| l.shift && l.id == target) {
                    shift_of.insert(layer.id.as_str(), shift);
                }
            }
        }
    }

    let mut pages = Vec::new();
    for layer in layers.iter().filter(|l| !l.shift) {
        let shift_layer = shift_of.get(layer.id.as_str());
        if let Some(shift) = shift_layer {
            let shape = |l: &Layer| l.rows.iter().map(Vec::len).collect::<Vec<_>>();
            if shape(shift) != shape(layer) {
                return Err(err(p, format!("shift layer {} must have the same rows as {}", shift.id, layer.id)));
            }
        }
        let mut rows = Vec::new();
        for (ri, row) in layer.rows.iter().enumerate() {
            let rp = format!("{p}/layers/layer[{}]/row[{ri}]", layer.id);
            let mut offset = 0.0;
            let mut out = Vec::new();
            for (ki, id) in row.iter().enumerate() {
                let def = key_def(id, &rp)?;
                if def.gap {
                    match options.frame.get(id) {
                        Some(frame) => out.push(LayoutKey {
                            label: Some(frame.label.clone()),
                            output: None,
                            shift: None,
                            after_consonant: None,
                            long_press: vec![],
                            width: def.width,
                            action: Some(frame.action.into()),
                            target: None,
                        }),
                        None if out.is_empty() => offset += def.width,
                        None => return Err(err(&rp, format!("gap {id} inside a row isn't a frame key"))),
                    }
                    continue;
                }
                let label = displays.get(id).cloned();
                if let Some(target) = &def.layer {
                    if !layer_ids.contains(target.as_str()) {
                        return Err(err(&rp, format!("key {id} switches to unknown layer {target}")));
                    }
                    let is_shift = layers.iter().any(|l| l.shift && &l.id == target);
                    out.push(LayoutKey {
                        label: Some(label.ok_or_else(|| err(&rp, format!("layer key {id} needs a display")))?),
                        output: None,
                        shift: None,
                        after_consonant: None,
                        long_press: vec![],
                        width: def.width,
                        action: Some(if is_shift { KeyAction::Shift } else { KeyAction::Page }),
                        target: (!is_shift).then(|| target.clone()),
                    });
                    continue;
                }
                let output = def.output.clone().expect("checked above");
                if output == " " {
                    out.push(LayoutKey {
                        label: None,
                        output: None,
                        shift: None,
                        after_consonant: None,
                        long_press: vec![],
                        width: def.width,
                        action: Some(KeyAction::Space),
                        target: None,
                    });
                    continue;
                }
                let mut alternates: Vec<String> = Vec::new();
                if let Some(default) = &def.long_press_default {
                    if !def.long_press.contains(default) {
                        return Err(err(&rp, format!("longPressDefaultKeyId of {id} must be in longPressKeyIds")));
                    }
                }
                let ordered = def
                    .long_press_default
                    .iter()
                    .chain(def.long_press.iter().filter(|k| Some(*k) != def.long_press_default.as_ref()));
                for alt in ordered {
                    let alt_def = key_def(alt, &rp)?;
                    alternates.push(alt_def.output.clone().ok_or_else(|| err(&rp, format!("long-press key {alt} needs an output")))?);
                }
                let shift = match shift_layer {
                    Some(shift) => {
                        let shifted_id = &shift.rows[ri][ki];
                        let shifted = key_def(shifted_id, &rp)?;
                        match &shifted.output {
                            Some(o) => {
                                let shifted_label = displays
                                    .get(shifted_id)
                                    .or_else(|| output_displays.get(o))
                                    .cloned()
                                    .unwrap_or_else(|| o.clone());
                                let base_label = label.clone().or_else(|| output_displays.get(&output).cloned()).unwrap_or_else(|| output.clone());
                                (*o != output.to_uppercase() || shifted_label != base_label.to_uppercase())
                                    .then(|| ShiftedKey { label: shifted_label, output: o.clone() })
                            }
                            None => None,
                        }
                    }
                    None => None,
                };
                let marker_label = if output.contains("\\m{") {
                    Some(crate::literal::visible(&crate::literal::projection_atoms(&output).map_err(|e| err(&rp, e))?))
                } else { None };
                out.push(LayoutKey {
                    label: label.or_else(|| output_displays.get(&output).cloned()).or(marker_label).filter(|l| *l != output),
                    after_consonant: after.get(&output).cloned(),
                    output: Some(output),
                    shift,
                    long_press: alternates,
                    width: def.width,
                    action: None,
                    target: None,
                });
            }
            rows.push(LayoutRow { offset, keys: out });
        }
        pages.push(LayoutPage { id: layer.id.clone(), rows });
    }
    let layout = KeyboardLayout {
        name,
        input: options.input,
        role: options.role,
        composition: Composition { consonants, transforms: literal_groups },
        pages,
        digits: vec![],
    };
    layout.validate("layout")?;
    for key in layout.pages.iter().flat_map(|p| &p.rows).flat_map(|r| &r.keys) {
        for output in key.output.iter().chain(key.shift.iter().map(|s| &s.output)).chain(key.long_press.iter()) {
            if output.contains("\\m{") {
                if layout.composition.transforms.is_empty() {
                    return Err(err(p, "marker output requires normalization-disabled literal transforms"));
                }
                crate::literal::projection_atoms(output).map_err(|e| err(p, e))?;
            }
        }
    }
    Ok(layout)
}

/* -------------------------------------------------------------------------------------------- */
/* Writing                                                                                       */
/* -------------------------------------------------------------------------------------------- */

fn format_width(width: f32) -> String {
    format!("{width}")
}

/// Write a projection as CLDR keyboard3 XML plus the manifest `layout` options (frame keys).
/// `locale` is the BCP 47 tag of the layout (`und` for language-neutral ones).
pub fn write_cldr(layout: &KeyboardLayout, locale: &str) -> Result<(String, LayoutOptions), ValidationError> {
    layout.validate("layout")?;
    let page_id = |id: &str| -> String {
        if layout.pages.first().is_some_and(|p| p.id == id) {
            "base".to_string()
        } else {
            id.to_string()
        }
    };
    let mut key_xml: Vec<String> = Vec::new();
    let mut key_attrs: HashMap<String, String> = HashMap::new(); // attrs -> id
    let mut used_ids: HashSet<String> = HashSet::new();
    let mut displays: BTreeMap<String, String> = BTreeMap::new();
    let mut frame: BTreeMap<String, FrameKey> = BTreeMap::new();

    let mut define = |base_id: String, attrs: String, display: Option<String>| -> String {
        let signature = format!("{base_id}|{attrs}|{}", display.clone().unwrap_or_default());
        if let Some(id) = key_attrs.get(&signature) {
            return id.clone();
        }
        let mut id = base_id.clone();
        let mut n = 2;
        while used_ids.contains(&id) {
            id = format!("{base_id}-{n}");
            n += 1;
        }
        used_ids.insert(id.clone());
        key_xml.push(format!("    <key id=\"{}\"{attrs}/>", escape_attr(&id)));
        if let Some(display) = display {
            displays.insert(id.clone(), display);
        }
        key_attrs.insert(signature, id.clone());
        id
    };
    fn text_id(text: &str) -> String {
        if !text.is_empty() && text.chars().all(|c| c.is_alphanumeric() && !needs_escape(c)) {
            text.to_string()
        } else {
            let hex: Vec<String> = text.chars().map(|c| format!("{:x}", c as u32)).collect();
            format!("u{}", hex.join("-"))
        }
    }
    let width_attr = |w: f32| if (w - 1.0).abs() < f32::EPSILON { String::new() } else { format!(" width=\"{}\"", format_width(w)) };
    let shift_page = layout.pages.iter().position(|p| p.rows.iter().flatten_keys().any(|k| k.action == Some(KeyAction::Shift)));
    if layout.pages.iter().enumerate().any(|(i, p)| Some(i) != shift_page && p.rows.iter().flatten_keys().any(|k| k.shift.is_some())) {
        return Err(err("layout", "shifted keys are only supported on the page with the shift key"));
    }

    let mut layer_xml = Vec::new();
    let mut transforms: BTreeMap<String, String> = BTreeMap::new();
    for (pi, page) in layout.pages.iter().enumerate() {
        for shifted in [false, true] {
            if shifted && shift_page != Some(pi) {
                continue;
            }
            let this_layer = if shifted { "shift".to_string() } else { page_id(&page.id) };
            let mut rows = Vec::new();
            for row in &page.rows {
                let mut ids = Vec::new();
                if row.offset > 0.0 {
                    ids.push(define(format!("gap-{}", format_width(row.offset)), format!(" gap=\"true\"{}", width_attr(row.offset)), None));
                }
                for key in &row.keys {
                    let w = width_attr(key.width);
                    let id = match key.action {
                        Some(KeyAction::Shift) => {
                            let target = if shifted { page_id(&page.id) } else { "shift".to_string() };
                            let label = key.label.clone().unwrap_or_default();
                            define(if shifted { "shift-off".into() } else { "shift".into() }, format!(" layerId=\"{target}\"{w}"), Some(label))
                        }
                        Some(KeyAction::Page) => {
                            let target = page_id(key.target.as_deref().unwrap_or_default());
                            define(format!("to-{target}"), format!(" layerId=\"{}\"{w}", escape_attr(&target)), key.label.clone())
                        }
                        Some(KeyAction::Space) => define("space".into(), format!(" output=\" \"{w}"), None),
                        Some(action) => {
                            let action = match action {
                                KeyAction::Delete => FrameAction::Delete,
                                KeyAction::Enter => FrameAction::Enter,
                                KeyAction::Symbols => FrameAction::Symbols,
                                _ => FrameAction::NextInputMethod,
                            };
                            let base = match action {
                                FrameAction::Delete => "delete",
                                FrameAction::Enter => "enter",
                                FrameAction::Symbols => "symbols",
                                FrameAction::NextInputMethod => "globe",
                            };
                            let entry = FrameKey { action, label: key.label.clone().unwrap_or_default() };
                            let mut id = base.to_string();
                            let mut n = 2;
                            while frame.get(&id).is_some_and(|f| *f != entry) {
                                id = format!("{base}-{n}");
                                n += 1;
                            }
                            frame.insert(id.clone(), entry);
                            define(id, format!(" gap=\"true\"{w}"), None)
                        }
                        None => {
                            let base_output = key.output.clone().unwrap_or_default();
                            let (output, label) = if shifted {
                                match &key.shift {
                                    Some(s) => (s.output.clone(), Some(s.label.clone())),
                                    None => (base_output.to_uppercase(), key.label.clone().map(|l| l.to_uppercase())),
                                }
                            } else {
                                (base_output.clone(), key.label.clone())
                            };
                            if let Some(after) = &key.after_consonant {
                                if !shifted {
                                    transforms.insert(output.clone(), after.clone());
                                }
                            }
                            let mut alt_ids = Vec::new();
                            for alt in &key.long_press {
                                alt_ids.push(define(text_id(alt), format!(" output=\"{}\"", escape_output_attr(alt)), None));
                            }
                            let lp = if alt_ids.is_empty() { String::new() } else { format!(" longPressKeyIds=\"{}\"", alt_ids.join(" ")) };
                            let display = label.filter(|l| *l != output);
                            define(text_id(&output), format!(" output=\"{}\"{lp}{w}", escape_output_attr(&output)), display)
                        }
                    };
                    ids.push(id);
                }
                rows.push(format!("      <row keys=\"{}\"/>", ids.join(" ")));
            }
            let modifiers = if shifted { " modifiers=\"shift\"" } else { "" };
            layer_xml.push(format!("    <layer id=\"{}\"{modifiers}>\n{}\n    </layer>", escape_attr(&this_layer), rows.join("\n")));
        }
    }

    let mut xml = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.push_str(&format!(
        "<keyboard3 xmlns=\"https://schemas.unicode.org/cldr/49/keyboard3\" locale=\"{}\" conformsTo=\"49\">\n",
        escape_attr(locale)
    ));
    xml.push_str(&format!("  <info name=\"{}\"/>\n", escape_attr(&layout.name)));
    if !layout.composition.transforms.is_empty() {
        xml.push_str("  <settings normalization=\"disabled\"/>\n");
    }
    if !displays.is_empty() {
        xml.push_str("  <displays>\n");
        for (id, display) in &displays {
            xml.push_str(&format!("    <display keyId=\"{}\" display=\"{}\"/>\n", escape_attr(id), escape_attr(display)));
        }
        xml.push_str("  </displays>\n");
    }
    xml.push_str("  <keys>\n");
    xml.push_str(&key_xml.join("\n"));
    xml.push_str("\n  </keys>\n");
    xml.push_str(&format!("  <layers formId=\"touch\">\n{}\n  </layers>\n", layer_xml.join("\n")));
    if !layout.composition.consonants.is_empty() {
        let set: Vec<String> = layout.composition.consonants.iter().map(|c| escape_attr(c)).collect();
        xml.push_str(&format!("  <variables>\n    <set id=\"consonants\" value=\"{}\"/>\n  </variables>\n", set.join(" ")));
    }
    if !transforms.is_empty() {
        if !layout.composition.transforms.is_empty() {
            return Err(err("layout", "cannot mix literal groups and consonant projection transforms"));
        }
        if layout.composition.consonants.is_empty() {
            return Err(err("layout.composition", "after_consonant keys need consonants"));
        }
        xml.push_str("  <transforms type=\"simple\">\n    <transformGroup>\n");
        for (from, to) in &transforms {
            xml.push_str(&format!(
                "      <transform from=\"($[consonants]){}\" to=\"$1{}\"/>\n",
                escape_attr(from),
                escape_attr(to)
            ));
        }
        xml.push_str("    </transformGroup>\n  </transforms>\n");
    }
    if !layout.composition.transforms.is_empty() {
        let attr = |s: &str| s.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;").replace('>', "&gt;");
        xml.push_str("  <transforms type=\"simple\">\n");
        for group in &layout.composition.transforms {
            xml.push_str("    <transformGroup>\n");
            for rule in group {
                xml.push_str(&format!("      <transform from=\"{}\" to=\"{}\"/>\n", attr(&rule.from), attr(&rule.to)));
            }
            xml.push_str("    </transformGroup>\n");
        }
        xml.push_str("  </transforms>\n");
    }
    xml.push_str("</keyboard3>\n");
    let options = LayoutOptions { input: layout.input, role: layout.role, frame, numbering: None };
    Ok((xml, options))
}

trait FlattenKeys<'a> {
    fn flatten_keys(self) -> Box<dyn Iterator<Item = &'a LayoutKey> + 'a>;
}

impl<'a, I: Iterator<Item = &'a LayoutRow> + 'a> FlattenKeys<'a> for I {
    fn flatten_keys(self) -> Box<dyn Iterator<Item = &'a LayoutKey> + 'a> {
        Box::new(self.flat_map(|r| r.keys.iter()))
    }
}
