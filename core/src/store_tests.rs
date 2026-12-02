use unsigned_resource_format::container::{build_pack, read_zip};
use unsigned_resource_format::Manifest;

use super::*;
use crate::testing::fixture;

fn fixtures(ids: &[&str]) -> PackStore {
    let mut store = PackStore::new();
    for id in ids {
        store.load(&fixture(id)).unwrap();
    }
    store
}

/// The fixture Latin dictionary with another word list.
fn latin_words(combined: &str) -> Vec<u8> {
    let mut files = read_zip(&fixture("org.example.dictionary.latin")).unwrap();
    let manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
    build_pack(manifest, vec![("words.combined".into(), combined.as_bytes().to_vec())]).unwrap().1
}

#[test]
fn dictionary_flags_block_suggestions_but_not_typing() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin"]);
    store
        .load(&latin_words("dictionary=main:en,locale=en\n word=hello,f=200,possibly_offensive=true\n word=there,f=150\n word=world,f=100,not_a_word=true\n"))
        .unwrap();
    let method = "org.example.input.latin";
    assert!(store.blocked_word(method, "Hello", true));
    assert!(!store.blocked_word(method, "Hello", false));
    assert!(store.blocked_word(method, "World", false));
    assert!(!store.blocked_word(method, "there", true));
    assert_eq!(store.convert(method, "Hello World"), "Hello World");
}

#[test]
fn bigrams_rank_with_local_counts() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin"]);
    let method = "org.example.input.latin";
    store.load(&latin_words("dictionary=main:en,locale=en\n word=hello,f=200\n  bigram=there,f=180\n  bigram=world,f=160\n word=there,f=150\n word=world,f=100\n")).unwrap();
    assert_eq!(store.next_words(method, "Hello", &[], 3), ["there", "world"]);
    // The fixture's frequency_scale is 0.02, so bigram f=180 is a count of about e^3.6 = 37.
    assert_eq!(store.next_words(method, "hello", &[("world".into(), 300)], 3), ["world", "there"]);
    assert!(store.next_words(method, "there", &[], 3).is_empty());
}

/// A word list adding to the fixture Latin dictionary (`dictionary.extends`), as a pack ZIP.
fn supplement(language: &str, combined: &str) -> Vec<u8> {
    let mut files = read_zip(&fixture("org.example.dictionary.latin")).unwrap();
    let mut manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
    manifest.id = "org.example.dictionary.latin.extra".into();
    manifest.language = Some(language.into());
    manifest.license = "CC-BY-SA-4.0".into();
    manifest.requires = vec![unsigned_resource_format::Requirement {
        id: "org.example.dictionary.latin".into(),
        version: "^1.0.0".into(),
        optional: false,
    }];
    manifest.dictionary.as_mut().unwrap().extends = Some("org.example.dictionary.latin".into());
    build_pack(manifest, vec![("words.combined".into(), combined.as_bytes().to_vec())]).unwrap().1
}

/// Same scale as the fixture list (0.02): f=200 is a count of e^4 = 55. The fixture list's words
/// add up to 141, these to 117, so they count 141/117 times as much once added. (A list's pairs
/// name words of its own list, as in any word list.)
const EXTRA: &str = "dictionary=main:en,locale=en\n word=minnow,f=200\n word=mind,f=200\n  bigram=domain,f=150\n word=domain,f=100\n";
const LATIN: &str = "org.example.input.latin";

#[test]
fn words_of_an_extending_list_complete_as_part_of_the_list() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin", "org.example.dictionary.latin"]);
    assert_eq!(store.latin_predictions(LATIN, "min", 5), ["mind", "mint"]);
    store.load(&supplement("en", EXTRA)).unwrap();
    assert_eq!(store.latin_predictions(LATIN, "min", 5), ["mind", "minnow", "mint"]);
}

#[test]
fn pairs_of_an_extending_list_join_next_word_predictions() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin", "org.example.dictionary.latin"]);
    assert_eq!(store.next_words(LATIN, "mind", &[], 3), ["kit"]);
    store.load(&supplement("en", EXTRA)).unwrap();
    // domain: e^3 = 20 counted 141/117 times = 24, above kit's e^2.56 = 13.
    assert_eq!(store.next_words(LATIN, "mind", &[], 3), ["domain", "kit"]);
}

#[test]
fn an_extending_list_loaded_first_still_adds_to_its_base() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin"]);
    store.load(&supplement("en", EXTRA)).unwrap();
    store.load(&fixture("org.example.dictionary.latin")).unwrap();
    assert_eq!(store.latin_predictions(LATIN, "min", 5), ["mind", "minnow", "mint"]);
}

#[test]
fn removing_the_extending_list_restores_the_base_list() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin", "org.example.dictionary.latin"]);
    store.load(&supplement("en", EXTRA)).unwrap();
    store.remove("org.example.dictionary.latin.extra");
    assert_eq!(store.latin_predictions(LATIN, "min", 5), ["mind", "mint"]);
    assert_eq!(store.next_words(LATIN, "mind", &[], 3), ["kit"]);
}

#[test]
fn flags_of_an_extending_list_apply_to_the_base_words() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin", "org.example.dictionary.latin"]);
    assert!(!store.blocked_word(LATIN, "mint", true));
    store.load(&supplement("en", "dictionary=main:en,locale=en\n word=mint,f=10,possibly_offensive=true\n")).unwrap();
    assert!(store.blocked_word(LATIN, "mint", true));
    assert!(!store.blocked_word(LATIN, "mint", false));
}

#[test]
fn a_list_of_another_language_does_not_extend_the_base() {
    let mut store = fixtures(&["org.example.layout.letters", "org.example.input.latin", "org.example.dictionary.latin"]);
    store.load(&supplement("de", EXTRA)).unwrap();
    assert_eq!(store.latin_predictions(LATIN, "min", 5), ["mind", "mint"]);
}

#[test]
fn theme_background_requires_a_hashed_raster_payload() {
    let mut files = read_zip(&fixture("org.example.theme.light")).unwrap();
    let manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
    let mut tokens: serde_json::Value = serde_json::from_slice(&files.remove("tokens.json").unwrap()).unwrap();
    tokens["$extensions"] = json!({"in.unsigned.keyboard":{"background":{"image":"background.png","brightness":0.6}}});
    let token_bytes = serde_json::to_vec(&tokens).unwrap();
    assert!(build_pack(manifest.clone(), vec![("tokens.json".into(), token_bytes.clone())]).is_err());
    assert!(build_pack(manifest.clone(), vec![("tokens.json".into(), token_bytes.clone()), ("background.png".into(), b"not an image".to_vec())]).is_err());
    tokens["$extensions"]["in.unsigned.keyboard"]["background"]["image"] = json!("../background.png");
    assert!(build_pack(manifest, vec![("tokens.json".into(), serde_json::to_vec(&tokens).unwrap())]).is_err());
}

/// Behaviour pinned to the real default packs (`--features pack-sources`).
#[cfg(feature = "pack-sources")]
mod sources {
    use unsigned_resource_format::container::{build_pack, read_zip};
    use unsigned_resource_format::{Appearance, LayoutRole, Manifest};

    use super::super::*;
    use crate::testing::pack;

    fn store(ids: &[&str]) -> PackStore {
        let mut store = PackStore::new();
        for id in ids {
            store.load(&pack(id)).unwrap();
        }
        store
    }

    #[test]
    fn bundled_english_flags_the_six_offensive_words() {
        let store = store(&["in.unsigned.layout.qwerty", "in.unsigned.input.en", "in.unsigned.dictionary.en"]);
        for word in ["fuck", "fucking", "fucker", "shit", "bullshit", "motherfucker"] {
            assert!(store.blocked_word("in.unsigned.input.en", word, true), "{word}");
            assert!(!store.blocked_word("in.unsigned.input.en", word, false), "{word}");
        }
        assert!(!store.blocked_word("in.unsigned.input.en", "damn", true));
    }

    #[test]
    fn native_layouts_get_their_script_digits_from_cldr() {
        let mut store = store(&["in.unsigned.layout.hi.native", "in.unsigned.layout.qwerty"]);
        assert!(store.layout("in.unsigned.layout.hi.native").unwrap().digits.is_empty(), "no CLDR data, no script digits");
        store.load(&pack("in.unsigned.cldr")).unwrap();
        assert_eq!(store.layout("in.unsigned.layout.hi.native").unwrap().digits.concat(), "०१२३४५६७८९");
        assert!(store.layout("in.unsigned.layout.qwerty").unwrap().digits.is_empty());
        let json: serde_json::Value = serde_json::from_str(&store.pack_json("in.unsigned.layout.hi.native").unwrap()).unwrap();
        assert_eq!(json["layout"]["digits"][1], "१");
    }

    #[test]
    fn role_layouts_prefer_an_imported_one() {
        let mut store = store(&["in.unsigned.layout.symbols", "in.unsigned.layout.pad.tel"]);
        assert_eq!(store.layout_for_role(LayoutRole::Symbols), Some("in.unsigned.layout.symbols"));
        assert_eq!(store.layout_for_role(LayoutRole::Tel), Some("in.unsigned.layout.pad.tel"));
        assert_eq!(store.layout_for_role(LayoutRole::Email), None);
        let mut files = read_zip(&pack("in.unsigned.layout.symbols")).unwrap();
        let mut manifest: Manifest = serde_json::from_slice(&files.remove("pack.json").unwrap()).unwrap();
        manifest.id = "org.example.layout.symbols".into();
        let xml = files.remove("layout.xml").unwrap();
        store.load(&build_pack(manifest, vec![("layout.xml".into(), xml)]).unwrap().1).unwrap();
        assert_eq!(store.layout_for_role(LayoutRole::Symbols), Some("org.example.layout.symbols"));
    }

    #[test]
    fn themes_resolve_to_argb_colours() {
        let store = store(&["in.unsigned.theme.light", "in.unsigned.theme.dark"]);
        let light = store.theme(Appearance::Light).unwrap();
        assert_eq!(light.colors["keyboard.key.action"], 0xFF2196F3);
        assert_eq!(light.colors["md.sys.color.on-surface-variant"], 0xB2101828);
        assert_eq!(light.colors["keyboard.separator"], 0x00000000);
        let dark = store.theme(Appearance::Dark).unwrap();
        assert_eq!(dark.colors["md.sys.color.surface-container"], 0xFF121212);
        assert_eq!(dark.colors["md.sys.color.on-surface"], 0xF2FFFFFF);
    }

    #[test]
    fn emoji_search_needs_the_emoji_pack_and_uses_every_annotation_language() {
        let mut store = store(&["in.unsigned.emoji.annotations.hi"]);
        assert!(store.emoji().is_none());
        store.load(&pack("in.unsigned.emoji")).unwrap();
        assert_eq!(store.emoji().unwrap().search("भारत", 1), ["🇮🇳"]);
        assert_eq!(store.emoji().unwrap().languages(), ["hi"]);
        store.load(&pack("in.unsigned.emoji.annotations.en")).unwrap();
        assert_eq!(store.emoji().unwrap().languages(), ["en", "hi"]);
        assert_eq!(store.emoji().unwrap().suggestions("en", "pizza", 1), ["🍕"]);
        store.remove("in.unsigned.emoji.annotations.hi");
        assert!(store.emoji().unwrap().search("भारत", 1).is_empty());
    }

    #[test]
    fn assamese_apostrophes_mark_vowels_and_quotes_keep_ranking() {
        let store = store(&["in.unsigned.layout.qwerty", "in.unsigned.transliteration.as", "in.unsigned.dictionary.as", "in.unsigned.input.as.phonetic"]);
        let im = "in.unsigned.input.as.phonetic";
        assert_eq!(store.transliterate("in.unsigned.transliteration.as", "noh'le h'y"), "নহ'লে হ'য়");
        assert_eq!(store.convert(im, "'nodi' ‘nodi’"), "'নদী' ‘নদী’");
        assert!(store.candidates(im, "noh'l", 8).iter().any(|c| c.kind == crate::CandidateKind::Completion && c.text == "নহ'লে"));
        assert!(store.input_alphabet("in.unsigned.transliteration.as").contains('\''));
    }
}

/// The synthetic romanized style: spelling key `oo`->`u`, `ph`->`f`, final `a` dropped, repeats
/// collapsed; `phalina` is the common spelling of `falina`; English-like secondary list.
const ROMAN: &str = "org.example.input.roman";

fn roman(with_secondary: bool) -> PackStore {
    let mut ids = vec!["org.example.layout.letters", "org.example.dictionary.roman", "org.example.input.roman"];
    if with_secondary {
        ids.push("org.example.dictionary.latin");
    }
    fixtures(&ids)
}

#[test]
fn romanized_prefix_completes_every_spelling_most_common_first() {
    assert_eq!(roman(true).latin_compose(ROMAN, "fal", 4), ["fal", "phalina", "falina"]);
}

#[test]
fn a_listed_variant_is_kept_and_the_common_spelling_offered_after_it() {
    let store = roman(true);
    assert_eq!(store.latin_compose(ROMAN, "falina", 4), ["falina", "phalina"]);
    assert_eq!(store.latin_compose(ROMAN, "phalina", 4), ["phalina"]);
    assert_eq!(store.latin_correction(ROMAN, "falina"), None);
}

#[test]
fn an_unlisted_spelling_of_a_listed_word_is_kept_and_the_common_one_offered() {
    let store = roman(true);
    assert_eq!(store.latin_correction(ROMAN, "phalinna"), None);
    assert_eq!(store.latin_correction(ROMAN, "Falinaa"), None);
    assert_eq!(store.latin_compose(ROMAN, "phalinna", 4), ["phalinna", "phalina", "falina"]);
}

#[test]
fn space_corrects_a_misspelling_to_the_common_spelling_of_its_word() {
    let store = roman(true);
    assert_eq!(store.latin_correction(ROMAN, "phlaina").as_deref(), Some("phalina"));
    // One edit from the less common spelling still gives the common one.
    assert_eq!(store.latin_correction(ROMAN, "fqlina").as_deref(), Some("phalina"));
    assert_eq!(store.latin_correction(ROMAN, "Phlaina").as_deref(), Some("Phalina"));
}

#[test]
fn romanized_corrections_by_edit_keep_the_first_letter_and_skip_short_words() {
    let store = roman(true);
    assert_eq!(store.latin_correction(ROMAN, "kelpo").as_deref(), Some("kelapo"));
    assert_eq!(store.latin_correction(ROMAN, "belapo"), None);
    assert_eq!(store.latin_correction(ROMAN, "tor"), None);
}

#[test]
fn words_of_a_secondary_list_are_never_corrected_and_complete_last() {
    assert_eq!(roman(true).latin_correction(ROMAN, "mint"), None);
    assert_eq!(roman(true).latin_compose(ROMAN, "mi", 4), ["mi", "minto", "mind", "mint"]);
    assert_eq!(roman(true).latin_compose(ROMAN, "dom", 4), ["dom", "doma", "domain"]);
    // Without the optional English-like list one edit would turn it into the romanized word.
    assert_eq!(roman(false).latin_correction(ROMAN, "mint").as_deref(), Some("minto"));
}

#[test]
fn the_spell_checker_does_not_judge_romanized_spellings() {
    let store = roman(true);
    assert_eq!(store.spell("qaa", "falina", 4).status, crate::latin::Spelling::Neutral);
    assert_eq!(store.spell("qaa", "phalinna", 4).status, crate::latin::Spelling::Neutral);
}

#[test]
fn a_typed_word_of_the_list_gets_no_secondary_completions() {
    assert_eq!(roman(true).latin_compose(ROMAN, "doma", 4), ["doma"]);
}

#[test]
fn a_typed_secondary_word_is_not_offered_a_romanized_respelling() {
    // "mmada" has the key of the English-like "mad"; typing "mad" means the English word.
    assert_eq!(roman(true).latin_compose(ROMAN, "mad", 4), ["mad"]);
    assert_eq!(roman(false).latin_compose(ROMAN, "mad", 4), ["mad", "mmada"]);
}

#[test]
fn another_spelling_of_a_word_shares_its_listed_pairs() {
    let store = roman(true);
    assert_eq!(store.next_words(ROMAN, "falina", &[], 3), ["toru"]);
    assert_eq!(store.next_words(ROMAN, "Phalina", &[], 3), ["toru"]);
    assert_eq!(store.next_words(ROMAN, "kelapo", &[], 3), Vec::<String>::new());
}
