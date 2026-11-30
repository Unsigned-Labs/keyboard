//! Shared direct-layout editing with CLDR literal transforms and non-text markers.
//!
//! `context` is opaque, per editor/caret session, never persisted. Clients MUST discard it on
//! selection/caret changes, editor/method changes, paste, Space/Enter, panels and failed writes.
//! The supplied `before` text is independently checked before any context is reused. Returned
//! edits are UTF-16 suffix replacements, so Android and JavaScript apply identical operations.
use serde::{Deserialize, Serialize};
use unsigned_resource_format::{literal::{self, Atom}, KeyboardLayout};
use unicode_segmentation::UnicodeSegmentation;

#[derive(Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Context {
    layout: String,
    atoms: Vec<Atom>,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct DirectEdit {
    pub delete_utf16: usize,
    pub text: String,
    pub context: String,
}

pub fn edit(id: &str, layout: &KeyboardLayout, before: &str, context: &str, input: &str, backspace: bool) -> Result<DirectEdit, String> {
    if before.len() > 16384 || context.len() > 32768 || input.len() > 1024 {
        return Err("direct input/context exceeds limits".into());
    }
    let saved: Option<Context> = serde_json::from_str(context).ok();
    let mut atoms = saved.filter(|c| c.layout == id && c.atoms.len() <= 256 && before.ends_with(&literal::visible(&c.atoms)))
        .map(|c| c.atoms).unwrap_or_else(|| before.chars().rev().take(64).collect::<Vec<_>>().into_iter().rev().map(Atom::Text).collect());
    let old = literal::visible(&atoms);
    if backspace {
        // UTS #35 default: one scalar plus all contiguous markers on either side.
        while matches!(atoms.last(), Some(Atom::Marker(_))) { atoms.pop(); }
        let visible = literal::visible(&atoms);
        let cluster = visible.graphemes(true).next_back().unwrap_or("");
        let emoji = cluster.chars().any(|c| icu_properties::CodePointSetData::new::<icu_properties::props::ExtendedPictographic>().contains(c)
            || ('\u{1f1e6}'..='\u{1f1ff}').contains(&c) || c == '\u{20e3}');
        let count = if emoji { cluster.chars().count() } else { usize::from(!visible.is_empty()) };
        let mut removed = 0;
        while removed < count {
            if let Some(Atom::Text(_)) = atoms.pop() { removed += 1; }
        }
        while matches!(atoms.last(), Some(Atom::Marker(_))) { atoms.pop(); }
    } else {
        atoms.extend(literal::projection_atoms(input)?);
    }
    // Each group makes at most one replacement, in document order. Never recursively reapply.
    for group in &layout.composition.transforms {
        for rule in group {
            let from = literal::parse(&rule.from, true)?;
            if atoms.ends_with(&from) {
                atoms.truncate(atoms.len() - from.len());
                atoms.extend(literal::parse(&rule.to, false)?);
                break;
            }
        }
    }
    let new = literal::visible(&atoms);
    let common = old.chars().zip(new.chars()).take_while(|(a, b)| a == b).count();
    let delete_utf16 = old.chars().skip(common).map(char::len_utf16).sum();
    let text = new.chars().skip(common).collect();
    // Bounded suffix sufficient for all admitted literal patterns (<=128 atoms).
    if atoms.len() > 128 { atoms.drain(..atoms.len() - 128); }
    let context = serde_json::to_string(&Context { layout: id.into(), atoms }).map_err(|e| e.to_string())?;
    Ok(DirectEdit { delete_utf16, text, context })
}

#[cfg(test)]
#[path = "direct_tests.rs"]
mod tests;
