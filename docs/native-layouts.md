# Optional m17n native layout packs

These optional m17n touch layout packs live in `extras/` (available via the pack registry or manual ZIP import) and cover an initial set of Indian-script desktop adaptations: Assamese, Bengali, and Hindi InScript plus Bengali Probhat. Import each layout ZIP and its matching input-method ZIP together; they have no dictionary dependency. Build each directory with `packtool zip` and combine both ZIPs in an ordinary outer ZIP for a one-picker transaction.

## Source and licence

The four source maps are from the m17n project's own repository, not a layout screenshot, a proprietary keyboard or a third-party transcription:

- Repository: https://git.savannah.nongnu.org/git/m17n/m17n-db.git
- Exact revision: `ea13b5a7b3e5e66f98814435fedf74cc3723f247`
- `MIM/as-inscript.mim`: Copyright 2006–2007 Red Hat, Inc.
- `MIM/bn-inscript.mim` and `MIM/hi-inscript.mim`: Copyright 2003 Sun Microsystems, Inc.; source identifies scim-tables / iiimf unitLE ancestry.
- `MIM/bn-probhat.mim`: Copyright 2004–2006, 2024 Red Hat, Inc.; source credits Taneem Ahmed / Ankur's arrangement and Jatin Nansi's implementation.

Each file explicitly permits redistribution and modification under **LGPL-2.1-or-later**. Each derived layout stays LGPL-2.1-or-later; it is NOT relicensed MIT by the application. Each layout pack contains its upstream `source.mim` (whitespace-only formatting normalized) (including copyright and licence notice), the complete upstream `COPYING` (whitespace-only formatting normalized), and these adaptation notes, all hashed in `pack.json`. The standalone method manifest and conversion tool are original MIT work. The editable XML is the preferred form for this touch adaptation; the original m17n source and reproducible generator remain available with it. No proprietary image or vendor keyboard data is included. Redistribution does not imply certification against a government standard or trademark rights.

## Touch arrangement and deliberate differences

The base and Shift rows follow the source's QWERTY positions, left to right:

```
1 2 3 4 5 6 7 8 9 0 - =
q w e r t y u i o p [ ] \
a s d f g h j k l ; '
z x c v b n m , . /
```

The final control row contains Shift, Base, AltGr, symbols, globe, Space, grave-position output, tilde-position output, Delete and Enter. Shift uses the source's shifted outputs, not Unicode uppercasing. AltGr is an explicit touch page, not a hardware modifier; AltGr+Shift outputs are available by long-press of the corresponding AltGr cell. Positions without an explicit AltGr map retain their base output. A letter key the source maps in only one case types that output with and without Shift; a letter key it maps in neither case is left out, so every key types the layout's own script. Keypad duplicates are not repeated; the base digit row and system numeric layouts cover digits. These are **touch adaptations of named m17n maps**, not claims of exact desktop input-method/state-machine emulation.

Every explicit base/Shift/AltGr output is retained at its position or documented long-press. Hindi source `dd → VIRAMA ZWNJ` is available by long-press of the base virama key; touching virama twice does not run the desktop m17n state machine. There is no automatic consonant-vowel conversion in these InScript/Probhat packs: keys emit the source's exact Unicode strings in logical order. For example, Assamese k,d,j emits ক্ৰ; Probhat k,/,Shift+s emits ক্ষ. Combining marks have a dotted-circle display label but emit only the mark.

Regenerate from the vendored sources with `python3 tools/build-optional-layouts.py`. The generator rejects unsupported direct mappings or unrepresented source outputs instead of silently dropping them. `tools/test_optional_layouts.py` pins independent positional examples. The core's pack loader separately validates the generated CLDR XML, hashes and method dependencies.

## Not shipped: Jatiyo and Unijoy

Pinned upstream now contains both `bn-jatiya.mim` (2026 Ekushey adaptation identifying BDS 1738:2018, LGPL-2.1-or-later) and the older `bn-national-jatiya.mim` (obsolete 2004 draft, per its own description). Do not substitute the obsolete layout or relabel a guessed map as the modern standard. Upstream `bn-unijoy.mim` is explicitly LGPL-2.1-or-later (AIST 2005, 2008), not an unlicensed proprietary copy.

The immediate blocker for modern Jatiyo and Unijoy is **faithful dead-key behaviour**, not an assertion that no licensed source exists. Both use g/virama plus a following key to delete/replace the pending virama and produce independent vowels (and other outputs). The current portable CLDR subset only supports retaining a preceding consonant and changing the following output; it cannot express deleting the pending virama. Silently dropping the state machine, inventing substitute mappings, or changing the core only on Android would be incorrect. They remain unimplemented pending shared-core support plus parser, renderer/IME and cross-platform tests. No permission request has been sent or falsely claimed necessary; the above files already grant redistribution rights. Broader legal clearance/certification beyond those express source grants has not been obtained.
