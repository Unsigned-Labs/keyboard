# Authoring keyboard packs

A pack is a **ZIP with `pack.json` and data files**. The same Rust loader validates and resolves packs on Android, Linux, the CLI, web and the extension. No executable code, legacy JSON imports, migrations, aliases or signatures are supported. An optional read-only HTTP registry serves these same standard packs; see [registry.md](registry.md). A ZIP containing several pack ZIPs can install a complete typing style in one transaction.

## Formats

| Kind | Payload | Format |
|---|---|---|
| `keyboard_layout` | `layout.xml` | CLDR Keyboard 3.0 XML; manifest supplies platform frame keys |
| `dictionary` | `words.combined` | AOSP LatinIME combined word list |
| `emoji` | `emoji-test.txt` | Unicode emoji-test |
| `emoji_annotations` | `annotations.json`, optional `annotationsDerived.json` | CLDR JSON |
| `cldr_data` | `numberingSystems.json`, `numbers/<language>.json` | CLDR JSON |
| `theme` | `tokens.json` | DTCG 2025.10 tokens, Material 3 color roles and `keyboard.*` tokens |
| `transliteration` | `scheme.json` | Categorised rules; no standard preserves these ranking categories |
| `input_method` | manifest only | A typing style combining a layout, optional transliteration and dictionary |
| `kaomoji` | `kaomoji.json` | Categories of kaomoji |
| `speech_to_text` | `model.bin` | whisper.cpp GGML speech model, stored uncompressed; see [voice.md](voice.md) |
| `translation` | `model.bin`, `config.json`, `source_vocabulary.json`, `target_vocabulary.json`, `source.spm`, `target.spm` | CTranslate2 model directory and SentencePiece models, stored uncompressed; see [translate.md](translate.md) |

UI labels, translations of settings, rendering and typing behaviour belong in platform code. Content belongs in packs. Speech models are packs too, but up to 192 MiB, stream-verified on disk and kept out of the typing pack store ([voice.md](voice.md)).

## Manifest

Example manifest-only English input method (use your own reverse-DNS IDs for published packs):

```json
{
  "format_version": 2,
  "id": "org.example.input.english",
  "kind": "input_method",
  "version": "1.0.0",
  "name": "English",
  "description": "English with word suggestions and autocorrect.",
  "language": "en",
  "script": "Latn",
  "license": "MIT",
  "attribution": "Example author",
  "engine": {"abi": 1},
  "requires": [
    {"id": "in.unsigned.layout.qwerty", "version": "^1.0.0"},
    {"id": "in.unsigned.dictionary.en", "version": "^1.0.0", "optional": true}
  ],
  "input_method": {
    "name": "English",
    "short_label": "EN",
    "layout": "in.unsigned.layout.qwerty",
    "dictionary": "in.unsigned.dictionary.en",
    "capitalized_words": ["I"],
    "full_stop": ".",
    "autospace_after": [".", ",", "?", "!", ":", ";"],
    "example": {"output": "hello, how are you?"}
  }
}
```

- `id`: stable reverse-DNS identifier, lower-case letters/digits/`-`/`_` in dot-separated components; 3–128 bytes. No content-addressed IDs.
- `version`: SemVer. `requires[].version` is a SemVer range. Required dependencies must be present, usable and compatible; optional word lists may be absent.
- `language`: BCP 47 tag; `script`: ISO 15924 code. Supply both for language-specific packs, neither for neutral packs. Input-method output script must match its scheme/dictionary, and direct layouts cannot use a transliteration scheme.
- `license`: SPDX expression. Include redistribution notices in attribution and/or payload files as required by your data source. App code being MIT does not relicense bundled data.
- `engine.abi`: currently 1 for implemented kinds. Unsupported ABIs/kinds are refused.
- `files`: each payload's `path`, lowercase SHA-256 and byte `size`. `packtool hash` refreshes existing entries. Every referenced payload must be listed; paths must be relative, without `..`, absolute paths or backslashes.
- `name` is a display string, not a map. Unknown manifest fields are rejected.
- `description` (optional, any kind): one plain sentence saying what the pack does for the person using it, such as "Type how it sounds in English letters. You get Hindi script." or "Adds words from Hindi Wikipedia to word suggestions." 1–200 characters, one line, no surrounding spaces. Apps show it in pack lists and the registry catalog carries it.
- `translation` (translation packs only): `format` (`ctranslate2`), `preprocessing` (`indictrans2`), `source_languages` and `target_languages` (1–50 unique bare BCP 47 language subtags each; every source/target pair of different languages is offered). Optional `preview_directions`, such as `[{"source": "en", "target": "as"}]`, lists offered directions published as a preview (measured clearly weaker, awaiting review): apps keep them available, label them "(preview)" and open on another direction when one exists. Each must be a direction the pack offers, listed once. See [translate.md](translate.md).
- `input_method.example` (optional): a short typing sample, `{"input", "output"}`, each 1–64 characters on one line. A style with a `transliteration` gives the Latin `input` the way people naturally write it, in plain lowercase letters (`namaskar`, `pranam`), and the `output` the keyboard commits when each word is ended with Space: the top word suggestion, ranked with the style's own word list (`dictionary`). `packtool check` and `packtool registry` verify it with the engine's own ranking (`PackStore::convert`), with the style's word list among the packs checked, so the example shows exactly what typing it on the keyboard gives. A style without a transliteration gives only the `output` its keys produce; the checks accept letters of the manifest `script` (Unicode Script property), spaces, punctuation and joiners.
- `name` of an `input_method` (and its `input_method.name`, the same text): see [Typing style names](#typing-style-names).

### Typing style names

Every typing style is named `<Language> · <Way>`, in English: apps show the language's own name next to it, so the style name says only how you type.

- `<Language>` is the English language name, as in `tools/data/indian/languages.json` (`English` for English).
- `<Way>` is one of these, so the same way of typing has the same name in every language:

  | Way | You type with |
  |---|---|
  | Phonetic | English letters, and get the language's own script (the style has a `transliteration`) |
  | Letters | the language's own letters on the keys |
  | English letters | English letters, and the text stays in English letters (`script` `Latn`) |
  | InScript | the Indian standard layout |
  | Compact | the language's letters on bigger keys, fewer to a row |
  | Probhat, Jatiyo, Unijoy | the Bengali layouts of those names |
  | Traditional | the traditional Nepali layout |

- A language written in more than one script adds the script after the way: `Kashmiri · Phonetic (Devanagari)`, `Manipuri · InScript (Bengali)`. English-letter styles name only the language: `Manipuri · English letters`.
- The layout a style types with is named after it: `Hindi · InScript layout`. Language-neutral layouts (QWERTY, number pads) keep their plain names.

Examples: `Hindi · Phonetic`, `Hindi · Letters`, `Hindi · English letters`, `Bengali · Jatiyo`, `Tamil · InScript`, `Sylheti · Letters`, `English · Letters`. The builders take names from `tools/style_names.py`, which holds the list of ways; `tools/sources_test_style_names.py` checks every style and layout in the pack sources against it. A new well-known layout name joins the list there and in this table.

## Where packs live

Pack sources are **not in this repository** (and models never are). They live in one plain directory outside git, for now without history; eventually every pack comes only from the [registry](registry.md). The repository keeps the schemas, validators, `packtool`, the generators in `tools/` (with their source lockfiles in `tools/data`), small synthetic test packs in `fixtures/packs` and the docs.

```text
<pack sources>/
  default/            base pack sources indexed by catalog.json (Android and Linux bundle English and core packs; Indian language packs are installable from the registry)
    catalog.json      which of them are unremovable; per platform the default method and excluded kinds
    in.unsigned.*/    one directory per pack id: pack.json + payload files
  extras/             optional packs (themes, additional native layouts, Wikipedia dictionaries) served via the registry
    in.unsigned.*/
```

Every build and every test that needs real packs reads that directory from **one setting, the environment variable `UNSIGNED_PACK_SOURCES`**:

```sh
export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
```

Android (Gradle `copyPacks`), the web app (`scripts/copy-assets.mjs` in `pnpm dev`/`build`/`test`), the extension build, `apps/linux/build.sh`, the CLI's `npm run packs` and the N-API test all call `packtool build`, which bundles `$UNSIGNED_PACK_SOURCES/default` as its `catalog.json` says. The data generators (`tools/build-dictionary.py`, `build-english-dictionary.py`, `build-romanized-dictionary.py`, `build-emoji-data.py`, `build-optional-layouts.py`, `build-bangla-layouts.py`) write into the same directory. When the variable is unset, or the directory has no `default/catalog.json`, every one of them stops with the same message naming `UNSIGNED_PACK_SOURCES`. Android Studio needs the variable in its own environment (or start it from a shell that has it).

Builds that cannot see a local directory (CI) use a reproducible archive of it: `tools/archive-pack-sources.sh <pack sources> <out.tar.gz>` prints its SHA-256; put the file at a URL of your choice and `tools/fetch-pack-sources.sh <url> <sha256> <dir>` downloads, verifies and unpacks it. The workflows read that URL and hash from the repository variables `UNSIGNED_PACK_SOURCES_URL` and `UNSIGNED_PACK_SOURCES_SHA256` (the Android workflow also takes them as inputs); without them they stop at "Fetch pack sources". No hosting location is configured yet.

### Versions

Every pack's version is recorded in one place, `tools/data/pack-versions.json` (`default` for packs not listed). The generators and `packfiles.update_pack` write it into each `pack.json` they produce, and hand-authored manifests carry it too; `sources_test_pack_versions.py` checks that every pack in the pack sources matches. When a pack's content changes after it was released in an app or published to a registry, raise its entry (a patch version for data fixes) together with the change, so installed copies are offered the update. `requires` ranges change only when a dependant needs the newer content (`^1.0.0` already accepts `1.0.1`). Translation and voice models keep their own versions in their `models.json`.

### Tests

Unit tests use the synthetic packs in `fixtures/packs` (`org.example.*`: a few Latin keys, a five-consonant toy scheme, made-up word lists; not language data). Tests that pin real typing output need the real packs and are kept apart, so CI can run them whenever the pack sources are available:

```sh
cargo test --manifest-path core/Cargo.toml                                # fixtures only
cargo test --manifest-path core/Cargo.toml --features pack-sources        # + real packs (parity, gestures, …)
cargo test --manifest-path crates/packtool/Cargo.toml --features pack-sources
cargo test --manifest-path bindings/android/Cargo.toml --features pack-sources
python3 -m unittest discover -s tools                                     # fixtures only
python3 -m unittest discover -s tools -p 'sources_test*.py'               # real packs
```

The web tests (`pnpm test`), the N-API test and the binding smoke tests run against packtool output, so they need the pack sources too.

## Build, validate and bundle

Run from the repository root (Rust toolchain required). `<pack sources>` is `$UNSIGNED_PACK_SOURCES`:

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- check
cargo run --manifest-path crates/packtool/Cargo.toml -- hash <pack sources>/default/<pack id>
cargo run --manifest-path crates/packtool/Cargo.toml -- zip <pack sources>/default/<pack id> pack.zip
cargo run --manifest-path crates/packtool/Cargo.toml -- build out/packs --platform android
cargo run --manifest-path crates/packtool/Cargo.toml -- build out/packs --platform linux --packs fixtures/packs
```

`check` and `build` default to `$UNSIGNED_PACK_SOURCES/default`; `check <dir>` and `build … --packs <dir>` take another directory of packs with its own `catalog.json`. `build` accepts `android`, `linux`, `web` and `extension`. It writes ZIPs and `index.json`, using that directory's `catalog.json` for platform exclusions, the default method and unremovable IDs. The catalog is distribution policy, not a claim an imported manifest can make. Use `zip` for individual authored packs. Combine pack ZIPs with any ordinary ZIP utility; imports validate the entire proposed set before changing the live store. The web pack editor downloads this same ZIP-of-packs format and can open it again.

## Layouts

Use the bundled `default/in.unsigned.layout.*` pack sources as working examples. The loader supports a validated CLDR Keyboard 3.0 subset: touch layers, keys, display labels, widths, gaps, long-press alternatives, layer switching and the supported consonant-following vowel transform. With explicit standard `<settings normalization="disabled"/>`, it also supports ordered simple-transform groups of literal Unicode/escaped literals and named markers (`\m{dead}`), including suffix deletion/replacement. Regex/captures, reordering, imports and explicit backspace transforms remain unsupported and are refused. Literal programs are bounded to 16 groups/4096 rules/128 atoms per rule. The shared direct-edit runtime implements the standard default backspace (one scalar and adjacent markers, whole emoji clusters), not an invented undo stack. The projection retains these groups and marker outputs through CLDR authoring roundtrips; clients must call the shared edit operation rather than commit marker-bearing key output directly.

Manifest `layout` has `input` (`latin` or `direct`), `role`, optional `numbering`, and a `frame` map. CLDR gap keys reserve positions for frame IDs; the manifest maps those IDs to platform actions (`shift`, `delete`, `enter`, `next_input_method`, `symbols`, `emoji`, `arrow`). Normal characters, space, long-press alternatives and layer switches stay in XML. The core projects the XML into the JSON layout renderers consume; clients must use returned page IDs/targets rather than assume names like `main` or `numbers`.

Roles: `letters`, `symbols`, `numeric`, `numeric_signed`, `decimal`, `decimal_signed`, `tel`, `email`, `url`, `password`. Android maps editor InputType to a role, keeping numeric pads free of extra digit rows. Script digits are supplied by CLDR data unless overridden by the layout. The always-installed base Latin layout provides plain typing if all language packs are unavailable.

## Dictionaries and ranking precision

`words.combined` remains the vocabulary, flags and bigram source:

```text
dictionary=main:en,locale=en,description=Example,version=1
 word=hello,f=255
  bigram=there,f=128
 word=there,f=128
 word=example,f=10,possibly_offensive=true
 word=typo,f=1,not_a_word=true
```

`f` is 0–255. `dictionary.frequency_scale` converts it to natural-log count units. Offensive words use **`possibly_offensive=true`**, not a compiled blocklist and not an assumption that `f=0` means offensive. `not_a_word=true` prevents suggestions. Unknown AOSP attributes are ignored; shortcut lines are not used. Bigrams must name words in the list. `dictionary.word_apostrophe: "canonical"` permits word-internal apostrophe aliases for the pack's script.

Quantising source counts to 256 bins can reorder near-tied candidates. To preserve exact ranking, optional manifest metadata `dictionary.frequency_counts` names a **hashed** supplementary JSON file:

```json
{"words":{"hello":1000,"there":999},"bigrams":{}}
```

The supplement cannot introduce a word, pair or flag: each count must be positive and quantise to its existing AOSP frequency bin. It is precision metadata, not an alternative word-list payload. Without it the standard list works alone using reconstructed counts. Bundled dictionaries and editor exports preserve source counts this way.

### Spelling variants (romanized word lists)

A Latin word list for an Indian language written in Latin letters (for example, romanized Assamese, Bengali, or Hindi) has several accepted spellings per word: `kemon`/`kemun`, `accha`/`achha`, `khobor`/`khabar`. Optional manifest metadata `dictionary.spelling_key` says which spellings are the same word. There is no standard for this, so it is our own small format, written in the manifest:

```json
"dictionary": {
  "frequency_scale": 0.05,
  "spelling_key": {"collapse_repeats": true, "rules": [["ee", "i"], ["sh", "s"], ["ph", "f"], ["a$", ""]]}
}
```

A word's key is the lower-cased word rewritten by each rule in order (`[from, to]`, every occurrence left to right; `^`/`$` anchor `from` at the start/end). With `collapse_repeats`, a run of one repeated letter becomes one letter after every rule, so a first rule still sees `ee` while later ones see `kyaa` as `kya`. Rules are 1–8 lower-case letters into 0–8, at most 128. Words with the same key are spellings of one word. The engine (every platform) then:

- suggests: after the typed text, the most common spellings with the same key (only more common ones when the typed spelling is listed itself), then completions by text or by key (rules anchored with `$` wait for the end of the word), then one-edit corrections. A typed word found only in a secondary list (English, below) gets no respelling by key;
- autocorrects on Space only a misspelling: listed spellings and unlisted spellings with a listed key are variants and stay as typed (the strip offers the usual spelling). For anything else a word one edit away is considered, more strictly than for English because romanized words are dense: the first letter stays, the typed word has at least 4 letters, every candidate stands for its whole group (the uses of all spellings add up), and the winning group must be used at least once in about 60,000 words of the list and clearly beat the next one. A listed spelling is never changed to another one;
- predicts the next word from the pairs of any spelling of the previous word.

The key belongs to the word list, so a dictionary without one keeps plain one-edit behaviour (English). How the bundled romanized lists are built and measured: [romanized.md](romanized.md).

### Word lists that extend another list

Data under a different licence (share-alike Wikipedia counts, say) can ship as its own optional pack that adds to a bundled list instead of replacing it. Its manifest names the list it extends, and requires it:

```json
"requires": [{"id": "in.unsigned.dictionary.hi", "version": "^1.0.0"}],
"dictionary": {"frequency_scale": 0.05, "extends": "in.unsigned.dictionary.hi"}
```

While both are in use (same language and script), the engine treats the extending list's words, pairs and flags as part of the base list, so every typing style using the base list improves without naming the new pack. Counts are scaled to the base list's size (each list keeps the weight of its own relative frequencies). The extending list's own `words.combined` is an ordinary AOSP list: its pairs name words of its own list. Removing or disabling it restores the base list as its pack has it. There is no standard for this, so `extends` is our own field.

### Secondary word lists

People mix languages that share a script, such as English words in romanized Indian-language chat. An input method may name such lists in `input_method.secondary_dictionaries` (at most 4; each also in `requires` with `optional: true`, same script as the method, any language). Their words are accepted as typed and never autocorrected, and they complete after the method's own words when the strip has room and the typed text is not a word of the method's own list. Next-word pairs and learning stay with the method's own language.

## Themes, emoji and other content

Theme manifests declare light/dark appearance. DTCG color tokens use sRGB components/alpha and may alias other tokens. Android maps `md.sys.color.*` and `keyboard.*` roles to the view; see bundled light/dark packs for the full set. Cyclic/unresolved aliases are errors. Emoji groups use Unicode group IDs (for example `smileys_emotion` and `people_body`); group labels are Android UI strings. Annotation packs add language-specific names/search keywords. Emoji-test keycap `#` is content, not a comment.

Transliteration schemes retain consonants, vowels, vowel marks, special characters, digits and exception categories, so loose readings can be dictionary-ranked. Two optional scheme fields describe how people actually type, without changing the exact transliteration:

```json
"loose": {"व": ["v"], "অ": ["a"], "ক্ষ": ["kkh"]},
"optional_signs": ["ঁ"]
```

- `loose`: more spellings for an output the scheme already has (any category, or a `special_combinations` output). Dictionary-ranked candidates read them in the output's own category at the same cost as a case or doubled-letter slip, so the scheme's own spelling wins between equally common words; the exact transliteration (no dictionary, or the typed reading) never uses them.
- `optional_signs`: `special_char` outputs people leave out (the chandrabindu). A candidate reading may add one after a written vowel or vowel sign (not the inherent vowel) where a listed word has it, at half the cost of a slip, so `pao` finds পাওঁ when that spelling is clearly more common than পাও. Signs not listed here are only typed with their own spelling.

A loose spelling is not loosened further (no case or doubled-letter slip on top), and a loose spelling of a vowel letter only stands for the letter (word start, after a vowel); after a consonant only the vowel signs' own loose spellings apply. Phonetic transliteration schemes (such as Assamese, Bengali, and Hindi) get both fields from `tools/build-scheme-spellings.py`: the plain-letter form of CLDR's transliteration of each output to Latin (pinned CLDR release, `tools/data/schemes/sources.json`; `ś` → `s`, `v` for व), plus the pronunciation spellings, left-out signs and exclusions in `tools/data/schemes/spellings.json`, each with its reason (`sh` for Bengali স, `kkh` for ক্ষ, no CLDR `a` for the inherent vowel).

The shared offline [swipe decoder](swipe.md) also derives bounded Latin readings from these same installed schemes and dictionaries; authors do not maintain separate gesture dictionaries or hardcoded word paths. Kaomoji categories have stable IDs and item arrays. Consult the bundled packs and `crates/resource-format` tests for the supported schema.

### Authored themes

Android Settings → Keyboard themes lists active theme packs, selects a specific pack independently of app appearance, exports the exact standard ZIP, and creates an editable copy. The editor starts from the selected pack's resolved colors, accepts AARRGGBB values, crops a local PNG/JPEG, adjusts background brightness, and writes a new pack through the same shared validator/import transaction. It requires explicit image redistribution permission, an SPDX license and attribution. Re-encoding strips source image metadata; no gallery path or content URI is stored in the pack. Imported themes use Language resources → Import from file. Only the existing light/dark packs remain in the default catalog.

Borders use the standard DTCG dimension token `keyboard.border.width`, with a value of 0–8 and unit `px`. Border color is the existing `md.sys.color.outline` role. An image is not a DTCG token type, so the tokens document uses the standard namespaced `$extensions` mechanism:

```json
{"$extensions":{"in.unsigned.keyboard":{"background":{"image":"background.png","brightness":0.6}}}}
```

`image` must name a hashed manifest file, have a safe relative PNG/JPEG path and a raster signature, and be at most 8 MiB. `brightness` is a finite number from 0 (black) to 1 (unaltered). All platforms validate and project this metadata through the core; Android renders it. The Android decoder additionally limits dimensions to 16,384 per side / 40 million source pixels and downsamples to at most 2,048 per side. The editor exports a metadata-free 1,280×720 crop. Disabled/removed selected themes fall back to the mandatory appearance pack without hardcoded colors.

Optional authored themes live in the pack sources' `extras/`, outside every default build input. Build them individually with `packtool zip` (see [optional-packs.md](optional-packs.md)); they are not a registry or network feature.

### Optional native touch layouts

The pack sources' `extras/` directory also contains separately importable optional native touch layouts — including Assamese, Bengali, and Hindi InScript and Bengali Probhat adaptations of pinned, LGPL-2.1-or-later m17n source maps — each with its matching input-method pack. Sources, full licence and adaptation notes are hashed payloads in each layout ZIP; the app's MIT licence does not relicense them. [native-layouts.md](native-layouts.md) specifies positional/Shift/AltGr behaviour and the deliberate desktop-to-touch differences. Original MIT Hindi compact uses an explicitly specified eight-column arrangement, not a claimed standard; its own `PROVENANCE.md` lists every row. Each of these methods suggests from the word list its language's bundled native method names (`input_method.dictionary`, required as optional), so InScript, Probhat, Jatiyo, Unijoy and Compact get the same word suggestions as Letters. None enter default catalogs or default builds. Import each layout together with its method in an outer ZIP.

Modern Bengali Jatiyo and Unijoy are separate optional layout+method pairs in `extras/`. [bangla-deadkeys.md](bangla-deadkeys.md) supersedes the historical runtime-blocker section in the original five-layout conversion notes: exact pinned LGPL-2.1-or-later m17n sources, full licences, complete dead-key replacements, non-dead AltGr virama, nil-state fallbacks, touch differences and `tools/build-bangla-layouts.py` regeneration are included. No obsolete Jatiyo draft or proprietary map is substituted. `Engine::direct_edit`, JNI `directEdit`, and WASM/Node `PackStore.directEdit` expose identical UTF-16 suffix edits plus opaque, caller-owned context. Reset context on caret/selection/editor/style change, Space/Enter, paste/panels and failed writes; never persist it. Android uses the shared runtime for native typing and internal search; the existing Linux phonetic-only IBus UI is not expanded. Binding/runtime parity does not assert native-browser typing verification.

## Android hardware input and subtypes

[Physical keyboard integration](hardware-keyboards.md) consumes the same shared typing and
native-transform paths. System subtypes are generated from the Android distribution's pack
metadata; downloaded languages use an IME-owned unified subtype because Android's dynamic
additional-subtype API is deprecated. Runtime pack removal does not rewrite the APK's static
system subtype list.

## Backups are a separate format

Settings → Backup and restore uses a local, selectable Android backup ZIP with
`backup.json`, typed settings and explicitly selected private data. It is **not**
a `pack.json` content pack or ZIP-of-packs. Imported packs inside a backup retain
this standard unchanged. See [backup.md](backup.md) for selection/privacy defaults,
strict validation limits, replacement semantics and rollback/startup recovery.

## Installed state and removal

The core distinguishes bundled/imported origin, enabled/disabled, removed, active and dependency problems. Disabled packs stay on disk but do not participate. Removing a bundled language pack records its ID so it can be restored; removing an imported override reveals a bundled copy when applicable. Removing a required dependency is refused. Disabling it requires a UI warning that dependent styles may become unavailable. Optional dictionaries can be removed without removing their typing styles. Unremovable QWERTY, symbols/editor pads, light/dark themes, emoji catalogue and CLDR digits cannot be disabled or removed.

Every app loads its bundled packs the same way: it reads the platform's `index.json` from `packtool build` and hands each pack file to the core together with its index entry (`add_bundled_entry` in Rust, `addBundled(entry, bytes)` in the Android, wasm and Node bindings). A file the core can't read (damaged, or written for a newer pack format) is listed from its entry as inactive with its problem, and the other packs still load. Pack lists show that problem: Android settings, `ibus-engine-unsigned packs list` and the Linux settings app, and the CLI at start; the web app and the extension report it when that input method is chosen.

Android stores pack ZIPs and `state.json` under app-private `files/packs`. Linux installs bundled files under `/usr/share/unsigned-keyboard/packs`; user ZIPs are under `$XDG_DATA_HOME/unsigned-keyboard/packs` (default `~/.local/share/...`) and state is in the parent directory. `UNSIGNED_KEYBOARD_PACKS` overrides Linux bundled search directories. The CLI also accepts explicit pack directories. Web/extension retain disabled/removed state in local storage; their import UI is deferred.

Linux examples:

```sh
ibus-engine-unsigned packs list
ibus-engine-unsigned packs import keyboard-pack.zip
ibus-engine-unsigned packs disable org.example.input.english
ibus-engine-unsigned packs enable org.example.input.english
ibus-engine-unsigned packs remove org.example.input.english
ibus-engine-unsigned packs restore org.example.input.english
ibus-engine-unsigned --ibus-xml
```

The IBus component generates engines from active installed phonetic methods, not a fixed language list. Restart/reload IBus after changing installed methods. Pack hashes detect corruption; they are not publisher authentication. Review untrusted pack provenance before confirming replacement. Older installed versions cannot be silently downgraded.
