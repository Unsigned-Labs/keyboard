# Optional modern Bengali Jatiyo and Unijoy touch packs

These two layouts and their matching input methods live only in `extras/packs`, never
in any default catalog/assets. Import each layout+method together as an ordinary
ZIP-of-pack-ZIPs. No dictionary, executable code, registry or network feature is needed.

## Exact primary sources and redistribution

Primary repository: https://git.savannah.nongnu.org/git/m17n/m17n-db.git
Pinned revision: `ea13b5a7b3e5e66f98814435fedf74cc3723f247`.

- Modern Jatiyo: `MIM/bn-jatiya.mim`, copyright 2026 Ekushey. The source explicitly
  identifies BSTI BDS 1738:2018 and its logical Unicode adaptation. This is NOT the
  obsolete `bn-national-jatiya.mim` draft, and is not a claim of BSTI certification.
- Unijoy: `MIM/bn-unijoy.mim`, copyright 2005, 2008 AIST, registration H15PRO112.
- Both exact source files explicitly permit redistribution/modification under
  LGPL-2.1-or-later. Each layout remains LGPL-2.1-or-later; the MIT application and
  original method manifests/generator do not relicense the data. No proprietary
  implementation, keyboard screenshot or unlicensed transcription was copied.

Each standalone layout contains its source map, complete upstream `COPYING`, editable
CLDR XML and these adaptation notes, all hashed in its manifest. Source/COPYING trailing
whitespace is normalized; a source comment records this modification. Original source
bytes are recoverable from the pinned revision. XML is the preferred editable touch
form; `python3 tools/build-bangla-layouts.py` deterministically reproduces it from
vendored sources without downloading anything. Modified source must retain its licence
and notices. Full original copyright/licence text is also retained in manifest
attribution, so projection-based authoring exports cannot lose the licence notice
when they omit original auxiliary files. Redistribution does not confer trademark
rights or certification.

## Touch arrangement

Four QWERTY-position rows, matching the source base/Shift positions:

```
1 2 3 4 5 6 7 8 9 0 - =
q w e r t y u i o p [ ] \
a s d f g h j k l ; '
z x c v b n m , . /
```

The control row offers Shift, Base, AltGr, symbols, globe, Space, grave-position,
tilde-position, Delete and Enter. Source Shift outputs are explicit, not Unicode
uppercasing. Alt/AltGr/Ctrl+Alt aliases in Jatiyo must agree; their equivalent outputs
are available on the AltGr touch page. Unijoy's Alt mappings use that page too.
Alt+Shift alternatives are long-presses of the corresponding AltGr key; that page
returns to Base rather than projecting a second unrelated Shift layer. Unmapped
AltGr positions use base outputs, as an explicit touch adaptation. No hardware-mapping
or full m17n interpreter claim is made. All source outputs are represented; unsupported
source syntax/state transitions fail generation rather than silently disappearing.

## Dead key and editing semantics

Base `g` emits visible U+09CD VIRAMA plus a standard invisible CLDR named marker.
AltGr `g` emits the same visible virama WITHOUT the marker, faithfully preserving the
source's explicitly non-dead virama. A suffix-only replacement cannot distinguish
these without marker context; the marker is never committed to an editor or persisted.

Both sources' independent-vowel state removes the pending virama: `gf` → আ, `gd` → ই,
`gD` → ঈ, `gs` → উ, `gS` → ঊ, `ga` → ঋ, `gc` → এ, `gC` → ঐ, `gx` → ও,
`gX` → ঔ. Ordinary `jf` → কা; `jgj` → ক্ক. `gG` → ॥. Modern Jatiyo additionally
retains ALL source historical/currency/punctuation dead-key replacements (e.g. `g1`
→ ৴, `g/` → ়, `g,` → ৰ). Unijoy `gg` → VIRAMA ZWNJ; modern Jatiyo `gg` is two
viramas with the second pending, exactly as the source's nil/init reprocessing states.
There is no invented common mapping to erase that difference.

Specific replacements precede a finite list of literal fallbacks that implements the
source's nil transition (retain old virama, reprocess following key, consume old marker).
This also prevents deletion of an unmatched consonant from reviving a spent dead key.
Explicit `normalization="disabled"` preserves the exact logical source codepoints,
including precomposed nukta letters and ZWJ/ZWNJ strings. This is a standard CLDR setting,
not a custom payload syntax. All transform scalars are escaped to avoid regex ambiguity.

The shared core applies ordered CLDR simple-transform groups once each, not recursively.
Only literal Unicode/escaped literals and named markers are supported; regex classes,
quantifiers, captures, reordering, imports and explicit backspace transforms are refused.
For these layouts, the standard default backspace deletes one scalar and contiguous
markers on either side (emoji clusters remain whole). Thus Backspace after `jg` leaves
ক, after `jgj` leaves ক্, and after `gf` leaves empty text, not an invented undo vowel.
Moving the caret, changing editor/style, Space/Enter, paste or a panel discards marker
context. Editing an existing visible virama therefore does NOT treat it as a fresh dead
key. This context lifecycle follows UTS #35 Part 7; it is not Android-only behaviour.

The JSON projection retains transforms; authoring writes them back as standard XML.
`Engine::direct_edit` / JNI `directEdit` / WASM and Node `PackStore.directEdit` return
UTF-16 suffix replacement plus opaque caller-owned context. Clients must reset context
on editor/caret/session transitions and apply it only after successful editor writes.
Android uses this same operation for native text and its internal search editor;
the web pack editor also uses it for marker-bearing preview keys and backspace.
Textarea edits/focus/caret activity reset preview context. Linux
can call the public Rust API; its existing phonetic-only IBus UI is not expanded here.
Native browser/extension typing remains subject to the pre-existing approval limitation;
a binding test is not a claim of native browser UI verification.
