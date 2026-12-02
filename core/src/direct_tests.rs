use super::*;
use unsigned_resource_format::{layout::parse_cldr, LayoutInput, LayoutOptions, LayoutRole};

fn layout() -> unsigned_resource_format::KeyboardLayout {
    let xml = r#"<keyboard3 locale="und" conformsTo="49"><info name="Literal tests"/>
    <settings normalization="disabled"/><keys><key id="a" output="a"/></keys>
    <layers formId="touch"><layer id="base"><row keys="a"/></layer></layers>
    <transforms type="simple"><transformGroup>
    <transform from="\u{9cd}\m{dead}\u{9be}" to="আ"/>
    <transform from="\u{9cd}\m{dead}\u{995}" to="\u{9cd}\u{995}"/>
    <transform from="a" to="b"/><transform from="b" to="c"/>
    </transformGroup><transformGroup><transform from="b" to="d"/></transformGroup></transforms>
    </keyboard3>"#;
    parse_cldr(xml, &LayoutOptions { input: LayoutInput::Direct, role: LayoutRole::Letters, frame: Default::default(), numbering: None }).unwrap()
}

fn apply(before: &mut String, context: &mut String, input: &str, delete: bool) -> DirectEdit {
    let edit = edit("test.layout", &layout(), before, context, input, delete).unwrap();
    let mut units: Vec<u16> = before.encode_utf16().collect();
    units.truncate(units.len() - edit.delete_utf16);
    *before = String::from_utf16(&units).unwrap() + &edit.text;
    *context = edit.context.clone();
    edit
}

#[test]
fn pending_dead_key_replaces_visible_virama_without_leaking_marker() {
    let (mut text, mut state) = (String::from("🙂ক"), String::new());
    apply(&mut text, &mut state, "্\\m{dead}", false);
    assert_eq!(text, "🙂ক্");
    let edit = apply(&mut text, &mut state, "া", false);
    assert_eq!(edit.delete_utf16, 1);
    assert_eq!(edit.text, "আ");
    assert_eq!(text, "🙂কআ");
}

#[test]
fn plain_virama_does_not_become_a_dead_key() {
    let (mut text, mut state) = (String::new(), String::new());
    apply(&mut text, &mut state, "্", false);
    apply(&mut text, &mut state, "া", false);
    assert_eq!(text, "্া");
}

#[test]
fn fallback_consumes_marker_before_backspace_can_reveal_it() {
    let (mut text, mut state) = (String::new(), String::new());
    apply(&mut text, &mut state, "্\\m{dead}", false);
    apply(&mut text, &mut state, "ক", false);
    assert_eq!(text, "্ক");
    apply(&mut text, &mut state, "", true);
    assert_eq!(text, "্");
    apply(&mut text, &mut state, "া", false);
    assert_eq!(text, "্া");
}

#[test]
fn backspace_removes_pending_marker_and_one_scalar_not_the_consonant() {
    let (mut text, mut state) = (String::from("ক"), String::new());
    apply(&mut text, &mut state, "্\\m{dead}", false);
    apply(&mut text, &mut state, "", true);
    assert_eq!(text, "ক");
    apply(&mut text, &mut state, "া", false);
    assert_eq!(text, "কা");
}

#[test]
fn editor_reset_and_mismatching_context_discard_pending_markers() {
    let (mut text, mut state) = (String::new(), String::new());
    apply(&mut text, &mut state, "্\\m{dead}", false);
    state.clear(); // caller resets on cursor/editor/method change, even identical visible text
    apply(&mut text, &mut state, "া", false);
    assert_eq!(text, "্া");
    apply(&mut text, &mut state, "্\\m{dead}", false);
    text = "অন্য".into(); // external editor change invalidates saved context
    apply(&mut text, &mut state, "া", false);
    assert_eq!(text, "অন্যা");
}

#[test]
fn groups_are_ordered_and_not_recursive() {
    let (mut text, mut state) = (String::new(), String::new());
    apply(&mut text, &mut state, "a", false);
    assert_eq!(text, "d");
}

#[test]
fn default_backspace_keeps_emoji_clusters_whole_but_deletes_one_indic_scalar() {
    for cluster in ["👩‍💻", "👍🏽", "🇧🇩", "1️⃣"] {
        let (mut text, mut context) = (format!("ক{cluster}"), String::new());
        apply(&mut text, &mut context, "", true);
        assert_eq!(text, "ক");
    }
    let (mut text, mut context) = (String::from("কা"), String::new());
    apply(&mut text, &mut context, "", true);
    assert_eq!(text, "ক");
}

#[test]
fn direct_context_is_layout_scoped_and_malformed_context_is_not_reused() {
    let current = layout();
    let pending = edit("one", &current, "", "", "্\\m{dead}", false).unwrap();
    let edit = edit("two", &current, "্", &pending.context, "া", false).unwrap();
    assert_eq!(edit.delete_utf16, 0);
    assert_eq!(edit.text, "া");
    let edit = super::edit("one", &current, "্", "not JSON", "া", false).unwrap();
    assert_eq!(edit.text, "া");
}

#[test]
fn direct_edit_refuses_unbounded_context_and_inactive_layouts() {
    assert!(edit("test", &layout(), &"a".repeat(16385), "", "a", false).is_err());
    assert!(edit("test", &layout(), "", &"a".repeat(32769), "a", false).is_err());
    assert!(edit("test", &layout(), "", "", &"a".repeat(1025), false).is_err());
    assert_eq!(crate::Engine::new().direct_edit("missing", "", "", "a", false).unwrap_err(), "layout is not active");
}

#[cfg(feature = "pack-sources")]
fn optional_engine(style: &str) -> crate::Engine {
    let mut engine = crate::Engine::new();
    let dir = crate::testing::extras_dir();
    for kind in ["layout", "input"] {
        engine.add_imported(crate::testing::zip_dir(&dir.join(format!("in.unsigned.{kind}.bn.{style}")))).unwrap();
    }
    engine.rebuild();
    engine
}

#[cfg(feature = "pack-sources")]
fn positional(layout: &unsigned_resource_format::KeyboardLayout, key: &str) -> String {
    let (page, ch) = key.strip_prefix("ALT:").map_or(("base", key), |ch| ("altgr", ch));
    let base = "`1234567890-=qwertyuiop[]\\asdfghjkl;'zxcvbnm,./";
    let shift = "~!@#$%^&*()_+QWERTYUIOP{}|ASDFGHJKL:\"ZXCVBNM<>?";
    let ch = ch.chars().next().unwrap();
    let shifted = page == "base" && shift.contains(ch);
    let physical = if shifted { base.chars().nth(shift.chars().position(|s| s == ch).unwrap()).unwrap() } else { ch };
    let rows = ["1234567890-=", "qwertyuiop[]\\", "asdfghjkl;'", "zxcvbnm,./"];
    let p = layout.pages.iter().find(|p| p.id == page).unwrap();
    for (r, row) in rows.iter().enumerate() {
        if let Some(c) = row.chars().position(|s| s == physical) {
            let k = &p.rows[r].keys[c];
            return if shifted { k.shift.as_ref().map(|s| s.output.clone()).unwrap_or_else(|| k.output.as_ref().unwrap().to_uppercase()) } else { k.output.clone().unwrap() };
        }
    }
    // Grave/tilde are explicit keys at the end of the control row, before Delete/Enter.
    let row = &p.rows[4].keys;
    row[row.len() - if ch == '`' { 4 } else { 3 }].output.clone().unwrap()
}

#[cfg(feature = "pack-sources")]
#[test]
fn optional_bangla_source_sequences_match_independent_oracles() {
    let fixture: serde_json::Value = serde_json::from_str(include_str!("../../bindings/tests/bangla-native-cases.json")).unwrap();
    let mut count = 0;
    for style in ["jatiyo", "unijoy"] {
        let engine = optional_engine(style);
        let id = format!("in.unsigned.layout.bn.{style}");
        let layout: unsigned_resource_format::KeyboardLayout = serde_json::from_str(&engine.layout(&id).unwrap()).unwrap();
        for case in fixture["cases"].as_array().unwrap().iter().filter(|c| c["layouts"].as_array().unwrap().iter().any(|s| s == style)) {
            let (mut text, mut context) = (String::new(), String::new());
            for step in case["steps"].as_array().unwrap() {
                if step["reset"] == true { context.clear(); continue; }
                if let Some(before) = step["before"].as_str() { text = before.into(); continue; }
                let input = step["key"].as_str().map(|k| positional(&layout, k)).unwrap_or_default();
                let response = engine.direct_edit(&id, &text, &context, &input, step["delete"] == true).unwrap();
                let edit: DirectEdit = serde_json::from_str(&response).unwrap();
                let mut units: Vec<u16> = text.encode_utf16().collect();
                units.truncate(units.len() - edit.delete_utf16);
                text = String::from_utf16(&units).unwrap() + &edit.text;
                context = edit.context;
            }
            assert_eq!(text, case["expected"].as_str().unwrap(), "{style}: {}", case["name"]);
            count += 1;
        }
    }
    assert_eq!(count, 87);
}

#[cfg(feature = "pack-sources")]
#[test]
fn optional_bangla_authoring_keeps_transforms_and_marker_keys() {
    for style in ["jatiyo", "unijoy"] {
        let engine = optional_engine(style);
        let id = format!("in.unsigned.layout.bn.{style}");
        let layout: unsigned_resource_format::KeyboardLayout = serde_json::from_str(&engine.layout(&id).unwrap()).unwrap();
        let (xml, options) = unsigned_resource_format::layout::write_cldr(&layout, "bn").unwrap();
        let mut expected = layout;
        // PackStore adds CLDR digits to projections; those are distribution data, not XML.
        expected.digits.clear();
        assert_eq!(unsigned_resource_format::layout::parse_cldr(&xml, &options).unwrap(), expected);
    }
}
