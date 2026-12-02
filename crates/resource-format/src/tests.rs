use super::container::{build_pack, read_zip, split_packs, write_zip};
use super::layout::{parse_cldr, write_cldr};
use super::*;

#[test]
fn backup_envelopes_cannot_be_mistaken_for_content_pack_bundles() {
    let bytes = write_zip(&[("backup.json".into(), br#"{"format":"unsigned-keyboard-backup","version":1}"#.to_vec()),
        ("packs/org.example.theme.zip".into(), vec![1, 2, 3])]).unwrap();
    assert!(split_packs(&bytes).unwrap_err().to_string().contains("use Backup and restore"));
}

fn manifest(kind: ResourceKind) -> Manifest {
    Manifest {
        format_version: 2,
        id: "test.pack".into(),
        kind,
        version: "1.0.0".into(),
        name: "Test".into(),
        language: None,
        script: None,
        license: "MIT".into(),
        attribution: None,
        engine: Engine { abi: 1 },
        requires: vec![],
        files: vec![],
        layout: None,
        input_method: None,
        dictionary: None,
        theme: None,
        speech_to_text: None,
    }
}

fn key(output: &str) -> LayoutKey {
    LayoutKey {
        label: None,
        output: Some(output.into()),
        shift: None,
        after_consonant: None,
        long_press: vec![],
        width: 1.0,
        action: None,
        target: None,
    }
}

fn action(action: KeyAction, label: &str, width: f32) -> LayoutKey {
    LayoutKey { label: Some(label.into()), output: None, action: Some(action), width, ..key("") }
}

/// A layout with everything the projection can express: two pages, shift, an indented row,
/// labels for combining marks, long press, a vowel sign after consonants and frame keys.
fn sample_layout() -> KeyboardLayout {
    let mut vowel = key("আ");
    vowel.after_consonant = Some("া".into());
    vowel.long_press = vec!["া".into(), "'".into()];
    let mut virama = key("্");
    virama.label = Some("◌্".into());
    let mut dot = key(".");
    dot.long_press = vec![",".into(), "\\".into()];
    let mut com = key(".com");
    com.shift = Some(ShiftedKey { label: ".com".into(), output: ".com".into() });
    com.width = 1.5;
    KeyboardLayout {
        name: "Sample".into(),
        input: LayoutInput::Direct,
        role: LayoutRole::Letters,
        composition: Composition { consonants: vec!["ক".into(), "য়".into()], ..Default::default() },
        pages: vec![
            LayoutPage {
                id: "main".into(),
                rows: vec![
                    LayoutRow { offset: 0.0, keys: vec![key("ক"), vowel, virama] },
                    LayoutRow { offset: 0.5, keys: vec![action(KeyAction::Shift, "⇧", 1.5), key("q"), com] },
                    LayoutRow {
                        offset: 0.0,
                        keys: vec![
                            action(KeyAction::Symbols, "?123", 1.5),
                            action(KeyAction::NextInputMethod, "🌐", 1.0),
                            LayoutKey { label: None, ..action(KeyAction::Space, "", 4.0) },
                            dot,
                            LayoutKey { target: Some("more".into()), ..action(KeyAction::Page, "১/২", 1.0) },
                            action(KeyAction::Delete, "⌫", 1.5),
                        ],
                    },
                ],
            },
            LayoutPage {
                id: "more".into(),
                rows: vec![LayoutRow {
                    offset: 0.0,
                    keys: vec![
                        LayoutKey { target: Some("main".into()), ..action(KeyAction::Page, "২/২", 1.5) },
                        key("১"),
                        action(KeyAction::Enter, "↵", 1.5),
                    ],
                }],
            },
        ],
        digits: vec![],
    }
}

#[test]
fn cldr_layout_round_trips_to_the_same_projection() {
    let layout = sample_layout();
    let (xml, options) = write_cldr(&layout, "as").unwrap();
    assert!(xml.contains("<keyboard3 xmlns=\"https://schemas.unicode.org/cldr/49/keyboard3\" locale=\"as\" conformsTo=\"49\">"));
    assert!(xml.contains("<layer id=\"shift\" modifiers=\"shift\">"));
    assert!(xml.contains("from=\"($[consonants])আ\" to=\"$1\\u{9be}\""), "{xml}");
    assert!(xml.contains("output=\"\\u{5c}\""), "a backslash is escaped: {xml}");
    assert_eq!(options.frame["delete"], FrameKey { action: FrameAction::Delete, label: "⌫".into() });
    let back = parse_cldr(&xml, &options).unwrap();
    let mut expected = layout;
    expected.pages[0].id = "base".into();
    expected.pages[1].rows[0].keys[0].target = Some("base".into());
    assert_eq!(back, expected);
}

#[test]
fn literal_marker_transforms_survive_projection_and_authoring() {
    let (xml, options) = write_cldr(&sample_layout(), "bn").unwrap();
    let start = xml.find("  <transforms").unwrap();
    let end = xml.find("</keyboard3>").unwrap();
    let xml = format!("{}<settings normalization=\"disabled\"/><transforms type=\"simple\"><transformGroup><transform from=\"\\u{{9cd}}\\m{{dead}}\\u{{9be}}\" to=\"আ\"/></transformGroup></transforms>{}", &xml[..start], &xml[end..]);
    let xml = xml.replace(r#"output="\u{9cd}""#, r#"output="\u{9cd}\m{dead}""#);
    let layout = parse_cldr(&xml, &options).expect("standard literal replacement with marker");
    let (written, options) = write_cldr(&layout, "bn").unwrap();
    assert!(written.contains("normalization=\"disabled\""));
    assert!(written.contains(r#"output="\u{9cd}\m{dead}""#), "marker remains syntax: {written}");
    assert_eq!(parse_cldr(&written, &options).unwrap(), layout);
}

#[test]
fn cldr_layouts_with_unsupported_parts_are_refused() {
    let (xml, options) = write_cldr(&sample_layout(), "as").unwrap();
    let transform = xml.replace("to=\"$1\\u{9be}\"", "to=\"\\u{9be}\"");
    assert!(parse_cldr(&transform, &options).unwrap_err().message.contains("supported form"));
    let mut no_frame = options.clone();
    no_frame.frame.remove("delete");
    assert!(parse_cldr(&xml, &no_frame).unwrap_err().message.contains("isn't a frame key"));
    let unknown = xml.replacen("keys=\"ক ", "keys=\"nope ", 1);
    assert!(parse_cldr(&unknown, &options).unwrap_err().message.contains("unknown key id nope"));
    let no_base = xml.replace("layer id=\"base\"", "layer id=\"first\"");
    assert!(parse_cldr(&no_base, &options).is_err());
}

fn layout_pack() -> (Manifest, Vec<u8>) {
    let (xml, options) = write_cldr(&sample_layout(), "as").unwrap();
    let mut m = manifest(ResourceKind::KeyboardLayout);
    m.language = Some("as".into());
    m.script = Some("Beng".into());
    m.layout = Some(options);
    build_pack(m, vec![("layout.xml".into(), xml.into_bytes())]).unwrap()
}

#[test]
fn a_built_pack_reads_back_with_hashes_checked() {
    let (written, bytes) = layout_pack();
    let pack = Pack::from_zip(&bytes).unwrap();
    assert_eq!(pack.manifest, written);
    assert_eq!(pack.manifest.files[0].size as usize, read_zip(&bytes).unwrap()["layout.xml"].len());
    let Payload::KeyboardLayout(layout) = pack.payload else { panic!("expected a layout") };
    assert_eq!(layout.pages[1].rows[0].keys[1].output.as_deref(), Some("১"));
}

#[test]
fn a_changed_payload_file_is_refused() {
    let (_, bytes) = layout_pack();
    let mut files = read_zip(&bytes).unwrap();
    let xml = String::from_utf8(files.remove("layout.xml").unwrap()).unwrap().replace("১", "২");
    let tampered = write_zip(&[("pack.json".into(), files.remove("pack.json").unwrap()), ("layout.xml".into(), xml.into_bytes())]).unwrap();
    let error = Pack::from_zip(&tampered).unwrap_err().to_string();
    assert!(error.starts_with("layout.xml: content doesn't match pack.json"), "{error}");
}

#[test]
fn a_file_with_several_packs_splits_into_them() {
    let (_, one) = layout_pack();
    let both = write_zip(&[("b.zip".into(), one.clone()), ("a.zip".into(), one.clone()), ("readme.txt".into(), b"x".to_vec())]).unwrap();
    assert_eq!(split_packs(&both).unwrap().len(), 2);
    assert_eq!(split_packs(&one).unwrap(), [one.clone()]);
    let neither = write_zip(&[("readme.txt".into(), b"x".to_vec())]).unwrap();
    assert!(split_packs(&neither).is_err());
    assert!(split_packs(b"{\"format_version\": 1}").is_err());
}

fn check(edit: impl FnOnce(&mut Manifest)) -> String {
    let (mut m, _) = layout_pack();
    edit(&mut m);
    m.validate().map(|_| String::new()).unwrap_or_else(|e| e.to_string())
}

#[test]
fn manifests_use_standard_identifiers() {
    assert_eq!(check(|_| {}), "");
    assert!(check(|m| m.language = Some("assamese".into())).starts_with("language:"));
    assert!(check(|m| m.language = Some("as-XQ-x".into())).starts_with("language:"));
    assert_eq!(check(|m| m.language = Some("bn-IN".into())), "");
    assert!(check(|m| m.script = Some("Bngl".into())).contains("ISO 15924"));
    assert!(check(|m| m.license = "MIT AND".into()).contains("SPDX"));
    assert_eq!(check(|m| m.license = "CC-BY-SA-4.0 OR LicenseRef-SCOWL".into()), "");
    assert!(check(|m| m.version = "1.0".into()).contains("SemVer"));
    assert!(check(|m| m.id = "In.Unsigned".into()).contains("reverse-DNS"));
    assert!(check(|m| m.format_version = 1).contains("unsupported format version 1"));
    assert!(check(|m| m.engine.abi = 2).contains("ABI 2"));
    assert!(check(|m| m.files.clear()).contains("needs layout.xml"));
    assert!(check(|m| m.files[0].path = "../layout.xml".into()).contains("relative path"));
    assert!(check(|m| m.script = None).contains("go together"));
    assert!(check(|m| m.kind = ResourceKind::SpeechToText).contains("needs model.bin"));
}

#[test]
fn input_methods_list_their_parts_as_requirements() {
    let mut m = manifest(ResourceKind::InputMethod);
    m.language = Some("as".into());
    m.script = Some("Beng".into());
    m.input_method = Some(InputMethod {
        name: "অসমীয়া".into(),
        short_label: Some("অ".into()),
        layout: "in.unsigned.layout.qwerty".into(),
        transliteration: Some("in.unsigned.transliteration.as".into()),
        dictionary: Some("in.unsigned.dictionary.as".into()),
        capitalized_words: vec![],
        full_stop: Some("।".into()),
        autospace_after: None,
    });
    let requirement = |id: &str, optional| Requirement { id: id.into(), version: "^1.0.0".into(), optional };
    m.requires = vec![requirement("in.unsigned.layout.qwerty", false), requirement("in.unsigned.transliteration.as", false)];
    assert!(m.validate().unwrap_err().to_string().contains("in.unsigned.dictionary.as must also be listed"));
    m.requires.push(requirement("in.unsigned.dictionary.as", false));
    assert!(m.validate().unwrap_err().to_string().contains("optional: true"));
    m.requires[2].optional = true;
    m.validate().unwrap();
    m.requires[0].version = "one".into();
    assert!(m.validate().unwrap_err().to_string().contains("SemVer range"));
}

#[test]
fn versions_compare_and_match_by_semver() {
    assert_eq!(compare_versions("1.10.0", "1.9.9"), std::cmp::Ordering::Greater);
    assert_eq!(compare_versions("1.0.0-beta", "1.0.0"), std::cmp::Ordering::Less);
    assert!(version_matches("^1.0.0", "1.4.2"));
    assert!(!version_matches("^1.0.0", "2.0.0"));
    assert!(!version_matches(">=1.2.0", "1.1.9"));
}

/// A synthetic whisper.cpp GGML header followed by filler. A format fixture, not a model.
fn ggml(n_vocab: i32) -> Vec<u8> {
    let mut bytes = 0x6767_6d6cu32.to_le_bytes().to_vec();
    for value in [n_vocab, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1008] {
        bytes.extend_from_slice(&value.to_le_bytes());
    }
    bytes.extend((0..4096u32).map(|i| (i * 7) as u8));
    bytes
}

fn speech_manifest(model: &[u8], languages: &[&str]) -> Manifest {
    let mut m = manifest(ResourceKind::SpeechToText);
    m.license = "MIT".into();
    m.speech_to_text = Some(SpeechOptions { format: "whisper.cpp-ggml".into(), languages: languages.iter().map(|s| s.to_string()).collect() });
    m.files = vec![
        PackFile { path: "model.bin".into(), sha256: container::sha256_hex(model), size: model.len() as u64 },
        PackFile { path: "LICENSE".into(), sha256: container::sha256_hex(b"MIT"), size: 3 },
    ];
    m
}

fn speech_zip(m: &Manifest, model: &[u8], stored: &[&str], extra: Option<(&str, &[u8])>) -> Vec<u8> {
    let mut files = vec![
        ("pack.json".to_string(), container::manifest_json(m).into_bytes()),
        ("model.bin".to_string(), model.to_vec()),
        ("LICENSE".to_string(), b"MIT".to_vec()),
    ];
    if let Some((name, data)) = extra {
        files.push((name.to_string(), data.to_vec()));
    }
    container::write_zip_storing(&files, stored).unwrap()
}

#[test]
fn speech_packs_are_verified_in_place_and_locate_the_stored_model() {
    let model = ggml(51865);
    let m = speech_manifest(&model, &["en", "hi"]);
    let bytes = speech_zip(&m, &model, &["model.bin"], None);
    let pack = speech::open_speech_pack(std::io::Cursor::new(&bytes)).unwrap();
    let start = pack.model_offset as usize;
    assert_eq!(&bytes[start..start + pack.model_size as usize], model.as_slice());
    assert_eq!(pack.sha256, container::sha256_hex(&bytes));
    assert!(pack.header.multilingual);
    assert_eq!(pack.header.ftype, 8);
    // The ordinary loader reads small speech packs too, keeping only the header.
    assert!(matches!(Pack::from_zip(&bytes).unwrap().payload, Payload::SpeechToText(h) if h.n_mels == 80));
}

#[test]
fn speech_packs_refuse_compressed_tampered_unlisted_and_mislabelled_models() {
    let model = ggml(51865);
    let m = speech_manifest(&model, &["en", "hi"]);
    let open = |bytes: Vec<u8>| speech::open_speech_pack(std::io::Cursor::new(bytes)).unwrap_err().to_string();
    assert!(open(speech_zip(&m, &model, &[], None)).contains("stored uncompressed"));
    let mut tampered = speech_zip(&m, &model, &["model.bin"], None);
    let at = tampered.windows(4).position(|w| w == [0x6c, 0x6d, 0x67, 0x67]).unwrap() + 200;
    tampered[at] ^= 1;
    let damaged = open(tampered);
    assert!(damaged.contains("checksum") || damaged.contains("doesn't match pack.json"), "{damaged}");
    assert!(open(speech_zip(&m, &model, &["model.bin"], Some(("extra.so", b"x")))).contains("isn't listed"));
    let english = ggml(51864);
    let m = speech_manifest(&english, &["en", "hi"]);
    assert!(open(speech_zip(&m, &english, &["model.bin"], None)).contains("English-only"));
    let mut bad = ggml(51865);
    bad[0] = 0;
    let m = speech_manifest(&bad, &["en"]);
    assert!(open(speech_zip(&m, &bad, &["model.bin"], None)).contains("bad magic"));
    let not_speech = write_zip(&[("pack.json".into(), container::manifest_json(&layout_pack().0).into_bytes())]).unwrap();
    assert!(open(not_speech).contains("not a speech_to_text pack"));
}

#[test]
fn speech_manifests_need_bare_unique_languages_and_their_section() {
    let model = ggml(51865);
    let check = |edit: &dyn Fn(&mut Manifest)| {
        let mut m = speech_manifest(&model, &["en"]);
        edit(&mut m);
        m.validate().map(|_| String::new()).unwrap_or_else(|e| e.to_string())
    };
    assert_eq!(check(&|_| {}), "");
    assert!(check(&|m| m.speech_to_text.as_mut().unwrap().languages = vec!["hi-IN".into()]).contains("bare language"));
    assert!(check(&|m| m.speech_to_text.as_mut().unwrap().languages = vec!["hi".into(), "hi".into()]).contains("unique"));
    assert!(check(&|m| m.speech_to_text.as_mut().unwrap().languages.clear()).contains("1–100"));
    assert!(check(&|m| m.speech_to_text.as_mut().unwrap().format = "onnx".into()).contains("whisper.cpp-ggml"));
    assert!(check(&|m| m.speech_to_text = None).contains("speech_to_text section"));
    assert!(check(&|m| { m.language = Some("hi".into()); m.script = Some("Deva".into()); }).contains("speech_to_text.languages"));
}
