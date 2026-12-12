# Language data: word lists, word pairs, transliteration

How word lists, next-word pairs, offensive-word flags, and transliteration spellings are built and
measured for Indian languages and English. All data lives in the pack sources
(`$UNSIGNED_PACK_SOURCES`, see [packs.md](packs.md#where-packs-live)) and is distributed as
installable packs through the [pack registry](registry.md); the repository holds the generators and
their lockfiles (URL, size, SHA-256 of every input).

The pack tables and held-out evaluations below document the initial Assamese (`as`), Bengali (`bn`),
Hindi (`hi`), and English (`en`) packs; the same pipeline builds dictionaries and schemes for
additional Indian languages.

## Packs (initial evaluation set)

| Pack | Where | Words / pairs from | Licence |
|---|---|---|---|
| `in.unsigned.dictionary.{as,bn,hi}` | `default/` | Sangraha verified web text + Tatoeba sentences | CC-BY-4.0 AND LicenseRef-CC-BY-2.0-FR |
| `in.unsigned.dictionary.{as,bn,hi}.latin` | `default/` | the native list above, spelled in Latin ([romanized.md](romanized.md)) | the native list's AND CC-BY-4.0 (Aksharantar) |
| `in.unsigned.dictionary.en` | `default/` | SCOWL 2020.12.07 words, Tatoeba pairs, LDNOOBW flags | SCOWL notice AND CC-BY-2.0-FR AND CC-BY-4.0 |
| `in.unsigned.transliteration.{as,bn,hi}` | `default/` | our schemes + CLDR loose spellings | MIT AND Unicode-3.0 (CLDR) |
| `in.unsigned.dictionary.{as,bn,hi}.wikipedia` | `extras/` (registry) | Wikipedia dump word and pair counts | CC-BY-SA-4.0 |
| `in.unsigned.dictionary.{as,bn,hi}.latin.wikipedia` | `extras/` (registry) | the Wikipedia list spelled in Latin | CC-BY-SA-4.0 AND CC-BY-4.0 |

The share-alike Wikipedia lists are never bundled. They `extend` the bundled lists
([packs.md](packs.md#word-lists-that-extend-another-list)): installed from the registry, their
words, pairs and flags join the bundled list; removed, the bundled list is as before.

## Sources and licences (checked at the primary source, 2026-12-02)

| Source | Used for | Licence | Decision |
|---|---|---|---|
| [AI4Bharat Sangraha](https://huggingface.co/datasets/ai4bharat/sangraha), revision `8b813c3f`, `verified/{asm,ben,hin}` | native words and word pairs | CC-BY-4.0 (dataset card) | used: `web` documents of the first parquet files (PDF documents left out: OCR errors become words) |
| [Tatoeba](https://tatoeba.org/en/downloads) per-language sentence exports | everyday words and pairs (as/bn/hi), English pairs | CC-BY-2.0-FR (sentences) | used; Tom/Mary stand-in names left out |
| [SCOWL](http://wordlist.aspell.net/) 2020.12.07 | English words | SCOWL copyright notice (permissive, kept in the pack) | used (unchanged from before) |
| [LDNOOBW](https://github.com/LDNOOBW/List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words) `5faf2ba` | offensive flags, `en` and `hi` (Latin) | CC-BY-4.0 | used; single words only |
| [CLDR](https://github.com/unicode-org/cldr) release-49 `96e54b27` transforms | loose spellings in schemes | Unicode-3.0 | used |
| Wikipedia dumps 20261101 (as, bn, hi) | optional lists | CC-BY-SA-4.0 | registry packs only |
| AI4Bharat Aksharantar | Latin spellings | CC-BY-4.0 / CC0 | used (see romanized.md) |
| Leipzig Corpora Collection | — | downloads CC-BY per their terms page, web portal CC-BY-NC | not used: Sangraha + Tatoeba cover it; could be added per file |
| AI4Bharat Samanantar | — | CC-BY-NC-4.0 (card) | rejected: non-commercial |
| OPUS / OpenSubtitles | — | no licence for the subtitle text | rejected: unclear provenance |
| IndicCorp v2 | — | card says CC0 "will be released"; web crawl | not used: licence not settled at the source |
| Google Dakshina | — | CC-BY-SA-4.0 | not used (could be an optional registry pack) |

Exact files and hashes: `tools/data/corpora/sources.json`, `tools/data/schemes/sources.json`,
`tools/data/romanized/sources.json`, and each pack's `PROVENANCE.md`.

## Rebuilding

```
export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
pip install pyarrow                                      # Sangraha is parquet
tools/build-scheme-spellings.py as --downloads <dir>     # and bn, hi
tools/build-corpus-dictionary.py as --downloads <dir>    # and bn, hi
tools/build-english-dictionary.py --downloads <dir>
tools/build-dictionary.py as --downloads <dir>           # optional Wikipedia list, extras/
tools/build-romanized-dictionary.py as --downloads <dir> # bundled Latin list
tools/build-romanized-dictionary.py as --downloads <dir> \
    --native "$UNSIGNED_PACK_SOURCES/extras/in.unsigned.dictionary.as.wikipedia"   # its Latin list
```

Every input is downloaded once into `<dir>` and checked against its pin; `--offline` refuses to
download. Outputs are byte-identical between runs.

How the bundled native lists are counted (`tools/build-corpus-dictionary.py`, `tools/corpora.py`):

- **Held out.** 5 % of Sangraha documents (by a hash of the document id) and 20 % of Tatoeba
  sentences (id divisible by 5) are never counted; `tools/eval-language-data.py` measures on them.
- **Boilerplate.** Each distinct line counts once: a site's self-description under every article
  (1,510 copies of one line in the Assamese file) is not use.
- **Words.** Split and cleaned as for Wikipedia (`tools/build-dictionary.py`: NFC, script letters
  only, Assamese apostrophe forms). Tatoeba's everyday sentences count as 5 % of word uses, since
  news text has few I/you words. The 40,000 (as) / 50,000 (bn, hi) most frequent, 5+ uses.
- **Pairs.** Adjacent words with only spaces between them; Tatoeba's pairs count as 25 % of all
  pairs so conversational pairs are not drowned by news pairs; the 32 most frequent followers per
  word, 60,000 pairs at most.

## Transliteration spellings

`tools/build-scheme-spellings.py` adds two scheme fields ([packs.md](packs.md)): `loose` (other
spellings people type for a letter, read by the candidate model at a slip's cost, never by exact
transliteration) and `optional_signs` (signs people leave out: chandrabindu). Loose spellings come
from the ASCII form of CLDR's InterIndic → Latin transform plus pronunciation spellings in
`tools/data/schemes/spellings.json` (e.g. Assamese `x` for শ/ষ/স, Bengali `sh` for স), minus
listed exclusions with reasons (CLDR reads Assamese ৱ as `r`).

Fixed gap-report misses (each a test in `core/tests/language_data.rs`):

| Style | Typed | Now first | Was |
|---|---|---|---|
| Hindi phonetic | `vidyalay` | विद्यालय | भिद्यलय |
| Assamese phonetic | `pao` | পাওঁ (পাঁও listed) | পাও |
| Assamese phonetic | `axomiya` | অসমীয়া | আসমিয়া |
| Assamese phonetic | `xikkha` | শিক্ষা | সিক্খা |
| Bengali phonetic | `bhalobashi` | ভালবাসি | ভালবাশি |
| Bengali phonetic | `shikkha` | শিক্ষা | শিক্খা |

## Measured

`tools/eval-language-data.py` on the held-out text (2,000 sampled pairs per measure; Sangraha =
held-out news documents, Tatoeba = held-out everyday sentences), through the release engine.
Before = the bundled Wikipedia lists and the old schemes; after = the bundled Sangraha + Tatoeba
lists and the CLDR-derived schemes, without the optional Wikipedia packs (in brackets: with them).

| | as before | as after | bn before | bn after | hi before | hi after |
|---|---|---|---|---|---|---|
| words in the list | 40,000 | 40,000 (55,873) | 50,000 | 50,000 (69,468) | 50,000 | 50,000 (67,177) |
| coverage, Tatoeba | 83.4% | 91.6% (92.2%) | 91.9% | 95.7% (96.4%) | 97.1% | 98.5% (98.7%) |
| coverage, Sangraha | 88.0% | 91.9% (92.7%) | 90.5% | 94.2% (94.8%) | 96.3% | 97.8% (98.1%) |
| next word in top 3, Tatoeba | 0.0% | 18.9% (17.9%) | 0.0% | 17.8% (17.6%) | 0.0% | 25.9% (25.8%) |
| next word in top 3, Sangraha | 0.0% | 14.9% (15.8%) | 0.0% | 14.2% (14.5%) | 0.0% | 25.3% (25.9%) |
| phonetic top 1 (all / in text) | 25.0 / 44.8% | 25.1 / 46.5% | 13.6 / 14.8% | 16.1 / 19.7% | 23.3 / 46.1% | 29.1 / 55.5% |
| phonetic top 3 (all / in text) | 26.2 / 46.7% | 26.4 / 49.0% | 14.6 / 16.2% | 17.9 / 23.3% | 26.6 / 52.9% | 32.5 / 61.0% |
| phonetic typo fixed (all / in text) | 3.6 / 9.3% | 5.1 / 16.8% | 2.3 / 4.1% | 2.2 / 5.3% | 3.3 / 10.3% | 4.6 / 12.5% |
| Latin spellings in the list | 66,733 | 54,872 (77,917) | 97,342 | 92,509 (129,242) | 89,929 | 87,407 (116,303) |
| Latin next word in top 3, Tatoeba | 18.2% | 27.6% (26.1%) | 2.1% | 5.8% (5.5%) | 6.9% | 12.5% (13.3%) |
| Latin next word in top 3, Sangraha | 17.6% | 21.0% (23.2%) | 1.2% | 3.9% (3.9%) | 8.1% | 11.4% (12.6%) |

English: list unchanged (104,278 words; coverage 95.5%); next word in top 3 on Tatoeba 0.0% ->
23.9% (the English list now has word pairs), completion and autocorrect unchanged. The old native
lists had no word pairs, hence the 0.0% next-word rows. Autocorrect never changed a valid word for
as/bn/hi (kept 98.8-100% before and after). Latin next-word pairs are scored against manually typed
human romanizations (`AK-*` and Dakshina, eval-only), not mined/Wikidata pairs whose English
alignment noise (`को -> haque`, `করতে -> create`, `হবে -> how`) previously rewarded uncleaned lists.

`tools/eval-romanized.py` (held-out Aksharantar human spellings, chunk 9c's measure) for the Latin
styles, same sizes and seed as chunk 9c:

| | as 9c | as now | bn 9c | bn now | hi 9c | hi now |
|---|---|---|---|---|---|---|
| common: spelling in the list | 26.9% | 27.7% | 7.0% | 13.4% | 7.9% | 12.9% |
| common: half typed, top 3 same word | 16.9% | 20.0% | 3.9% | 6.4% | 5.8% | 8.3% |
| common: Space changes it to another word | 2.6% | 2.4% | 2.3% | 1.7% | 3.4% | 2.8% |
| own 1,000 most frequent: half typed, top 1 | 49.5% | 46.1% | 49.8% | 47.3% | 47.7% | 46.4% |
| own 1,000 most frequent: half typed, top 3 | 84.2% | 79.8% | 80.5% | 77.6% | 79.2% | 77.5% |
| own 1,000 most frequent: typo fixed | 53.0% | 52.5% | 56.6% | 47.2% | 50.5% | 42.1% |

The "own most frequent" rows test each list against its own top words, which are different words
now (everyday and news text instead of Wikipedia), so they are not a like-for-like comparison.
On held-out human spellings and held-out next-word pairs every language improved.

## Review caveats

The fixed gap-report words and follow-up regressions (Bengali `acho -> আছো`, Assamese `asa -> আছা`,
Assamese Latin `moi -> mur`) are covered by tests in `core/tests/language_data.rs`, but they are not
a general accuracy guarantee across every informal spelling. Keep the per-language review sheets for
a fluent reader's verdict.

Native-key styles use the same optional native dictionary as phonetic native-script output.
Their manifests must reference it: without that link, the new word pairs are installed but
native-key next-word suggestions are empty. `core/tests/language_data.rs` checks actual next
words for all three native-key styles against the bundled packs.

## Additional Indian languages

The same generators build packs for every Indian language with Sangraha verified text, Aksharantar
pairs, and a CLDR InterIndic transform, paired with phonetic scheme and layout packs reviewed by
fluent readers. Source availability checked 2026-12-02:

| Language | Sangraha verified (files, GB) | Aksharantar | CLDR transform | Notes |
|---|---|---|---|---|
| Marathi (mr) | 34, 12.8 | yes | Devanagari | Devanagari scheme close to Hindi's; first candidate |
| Nepali (ne) | 25, 16.9 | yes | Devanagari | as Marathi |
| Gujarati (gu) | 27, 9.9 | yes | Gujarati | new script scheme |
| Odia (or) | 11, 3.9 | yes | Oriya | new script scheme |
| Punjabi (pa) | 12, 4.1 | yes | Gurmukhi | new script scheme |
| Tamil, Telugu, Kannada, Malayalam | 53/41/21/37 files | yes | yes | Dravidian schemes (no inherent-vowel rules as in as/bn/hi) |
| Urdu (ur) | 27, 12.8 | yes | InterIndic-ur | right-to-left, Arabic script: layout and engine work first |
| Bodo, Dogri, Kashmiri, Manipuri, Santali | under 0.01 GB each | partly | — | too little licensed text for a word list |

Tatoeba coverage varies by language and was not checked per language.

### Generated phonetic schemes and layouts

`tools/build-indian-packs.py` builds the phonetic scheme of each language from CLDR's
`<Script>-InterIndic` transform. Every exact input types one letter: the common letter takes the
plain spelling (`n` न, `t` त, `e` े, `o` ो) and its rarer partner the ITRANS capital (`N` ण, `T` ट,
`Sh` ष, `M` anusvara) or the bundled Hindi scheme's spelling (`R` ड़, `rh` ढ़, `*` chandrabindu);
letters with no spelling of their own take `_` (`n_` ऩ). The plain spellings of the rarer letters are
`loose` spellings, so dictionary-ranked candidates still offer them. Kannada, Malayalam, Tamil and
Telugu type short e/o as `e`/`o`, long ones as `E`/`O`, and the alveolar r (ற) as `R`. `..` types
the virama at a word's end (`vaNakkam..` → வணக்கம்). The builder refuses a scheme in which one input
types two letters of a category. Each typing style's `example` (`example` in `languages.json`) is a
natural spelling (`namaskar`, `amma appa`), and `packtool check` confirms that typing it and Space
commits the example's text with the style's scheme and word list.

Sylheti's Syloti Nagri layout comes from the Keyman keyboard `sylheti_nagri` (Sylheti Translation
and Research, MIT), pinned in `tools/data/indian/sources.json`: the builder converts its touch layout
to CLDR Keyboard 3.0, each key typing the output of its `.kmn` rule. Its word list counts the
articles of Sylheti Wikipedia (written in Syloti Nagri; dump pinned under `wikipedia` in
`sources.json`, cached in `<scratch>/wikipedia/`) together with Tatoeba. Wikipedia text is CC BY-SA
4.0, so that list is a registry pack of its own, never bundled. A language opts in with
`"wikipedia": "<code>"` in `languages.json` and a pinned dump.

### The languages the app offers

`tools/data/indian/languages.json` names every Indian language we offer: English and native names,
other ISO 639 codes (`code_aliases`) and other names people search for (`search_aliases`). The
builder generates packs for every entry except the `bundled` ones (as, bn, hi), whose packs are
hand-authored. At build time `tools/generate-android-languages.py` turns it into the Android
onboarding list: each entry without a script subtag whose language has a typing style, alphabetical
by English name. An entry has typing styles when it is `bundled` or declares `layouts`, a
`transliteration` or `latin_native`; the build needs no pack sources for it.
`tools/sources_test_android_languages.py` checks that the list matches the typing styles in the pack
sources.
