# Romanized Indian languages

Romanized Latin-letter styles (such as `in.unsigned.input.{as,bn,hi}.latin`) let you type Indian
languages the way people write them in chats — for example, `kemon acho`, `kya kar rahe ho`, or
`ki khobor`. Output stays in Latin letters. Like the native and phonetic styles, they suggest words,
autocorrect on Space, predict the next word, and learn the user's words (never in incognito or
password fields), through the same shared Latin path as English.

## Packs (initial examples)

| Pack | Payload | Licence |
|---|---|---|
| `in.unsigned.dictionary.{as,bn,hi}.latin` | `words.combined` (AOSP list: spellings + word pairs), `PROVENANCE.md` | CC-BY-4.0 AND LicenseRef-CC-BY-2.0-FR AND CC-BY-4.0 (native list + Aksharantar) |
| `in.unsigned.dictionary.{as,bn,hi}.latin.wikipedia` (optional, `extras/`) | the same, spelled from the Wikipedia list; `dictionary.extends` the Latin list | CC-BY-SA-4.0 AND CC-BY-4.0 |
| `in.unsigned.input.{as,bn,hi}.latin` | manifest only: QWERTY, the romanized list, English as a secondary list | MIT |

Both use the standard formats from [packs.md](packs.md). Two optional manifest fields were added
for them and are documented there: `dictionary.spelling_key` (which spellings are the same word)
and `input_method.secondary_dictionaries` (English words mixed into the text).

**Distribution:** `.latin` dictionaries are optional dependencies of their corresponding Romanized
input methods (removing one leaves its style typing plain Latin). On Android, Indian language packs
are installed from the signed [pack registry](registry.md) during onboarding or in Settings; the
share-alike `.latin.wikipedia` lists are optional registry packs that extend a base Latin list
(`dictionary.extends`, [packs.md](packs.md#word-lists-that-extend-another-list)). Sizes and
measurements for the initial Assamese, Bengali, and Hindi packs are in
[language-data.md](language-data.md).

## How the word lists are made

`tools/build-romanized-dictionary.py <lang> --downloads <dir>` (for example `as`, `bn`, or `hi`; pinned inputs in
`tools/data/romanized/sources.json`, size + SHA-256 checked; outputs are byte-identical between
runs):

1. **Spelling model.** AI4Bharat Aksharantar gives native ↔ Latin word pairs. Its training split
   barely covers frequent words (those sit in its test split), so the generator does not look
   words up there; it learns how each native letter is spelled in Latin (`tools/romanized.py`: EM
   alignment of 0–4 Latin letters per native letter, then the spelling of a letter given its
   neighbours, Witten-Bell back-off). A consonant's chunk carries its inherent vowel, so where the
   hidden `a`/`o` is said is learned, not written as rules. Up to 100k mined pairs plus every
   manually written pair (counted three times) from the train and valid splits.
   - Pairs whose Latin side is an English word (the bundled English list) are not trained on: the
     mined data contains English loan words written in Indic script (केस → case), which otherwise
     teach English spellings for native words (कैसे → case).
   - A consonant's spelling must start with a letter our own phonetic scheme
     (`in.unsigned.transliteration.<tag>`) types it with, or one the spelling key treats as the
     same (`w`/`v`): no `c` for क.
2. **Words and weights.** Every word of the native dictionary pack (`--native`, by default the
   bundled `in.unsigned.dictionary.<tag>`, see [language-data.md](language-data.md)) gets up to
   three spellings (two after the 10,000 most frequent): attested Aksharantar spellings of that
   word share 70 % of its uses, the model's spellings within 1/5 of the best share the rest by
   probability. The most common spelling also gets a short-vowel variant (`aapuni` → `apuni`) with
   40 % of its share, as chats write doubled vowels once. A Latin spelling's count is the sum over
   the native words it spells. A guessed (not attested) spelling that is a word of the English
   list is dropped: guesses such as `theyre` or `take` for Bengali words otherwise read as English
   and showed up as English next words after `ami`.
3. **Next word.** The native list's own word pairs (its `frequency-counts.json`; Sangraha news
   text plus Tatoeba's everyday sentences for the bundled lists), mapped onto each word's most
   common spelling. The user's own pairs are learned on the device as for English.
4. **Spelling key** (`tools/data/romanized/spelling-keys.json`, copied into the manifest): only
   merges spellings of one sound (doubled vowels, `ee`/`i`, `oo`/`u`, `ph`/`f`, `z`/`j`, `w`/`v`
   for Hindi, `bh`/`v` and `sh`/`s` for Bengali, `x`/`s`/`ch`/`sh` for Assamese). Aspiration and
   `a`/`o` stay apart: merging them made `accha` the same word as `ac` and `kha` as `ka`.

## Sources and licences (checked at the primary source)

| Source | Used for | Licence | Decision |
|---|---|---|---|
| AI4Bharat Aksharantar, HF revision `e418c1f` ([card](https://huggingface.co/datasets/ai4bharat/Aksharantar)) | spelling model | manually collected pairs (AK-*) CC-BY-4.0; mined (IndicCorp, Samanantar) and existing sources CC0 per the card | used: IndicCorp, Samanantar, Wikidata, AK-Freq/Uni/NEI/NEF |
| — its `Dakshina` pairs | — | Google Dakshina is CC-BY-SA-4.0 ([README](https://github.com/google-research-datasets/dakshina#license)); AI4Bharat's CC0 statement cannot drop the share-alike term | left out |
| — its `Existing` pairs | — | older datasets not named one by one | left out (licence not checkable) |
| Google Dakshina | — | CC-BY-SA-4.0; no Assamese | not used. Could become an optional registry pack (share-alike data only as separate packs) |
| Native word lists (see [language-data.md](language-data.md)) | which words exist, how common, word pairs | bundled: CC-BY-4.0 (Sangraha) + CC-BY-2.0-FR (Tatoeba); optional: CC-BY-SA-4.0 (Wikipedia) | the Latin list carries its native list's licence |
| LDNOOBW `hi` list, commit `5faf2ba` | `possibly_offensive` flags on Hindi Latin words | CC-BY-4.0 | used |
| AI4Bharat IndicXlit models | — | MIT | not used: needs PyTorch/fairseq at build time; the stdlib model is enough to start |

Each pack's `PROVENANCE.md` lists the exact input files and hashes. Rebuild the Latin lists after
the native ones; they follow the native lists' words, pairs and licence.

## English in the same text

Chats mix English into romanized text. The Latin styles list `in.unsigned.dictionary.en` in
`input_method.secondary_dictionaries`, so:

- an English word is never autocorrected (`meeting`, `call` stay as typed),
- English completions fill the strip after the romanized ones when the typed text is not a
  romanized word,
- a typed English word gets no romanized respelling by key (`meeting` is not offered `miting`),
- next-word pairs and learning stay in the style's own language scope (`as`/`Latn` etc.).

Words in both lists (`the` is also Hindi थे) count as romanized. Chunk 2's secondary-language
setting still works on top (e.g. Hindi phonetic suggestions while typing romanized Bengali).

## Suggest vs accept

The strip shows the typed text, then the most common spelling of the same word (only when it is
more common than the typed one), then completions. Space never changes a spelling in the list, nor
an unlisted spelling that has a listed word's key (a variant: `kemoon` stays, the strip offers
`kemon`). Space corrects only misspellings: one edit away from a word, first letter kept, 4+
letters, and the word must be common enough to win clearly (thresholds in `core/src/correction.rs`,
tuned on the Aksharantar validation split). The system spell checker ignores romanized lists.

## Measured

`tools/eval-romanized.py` drives the real engine (`core/examples/latin_eval.rs`) on the
Aksharantar test split, which the generator never reads. Its "AK-Freq" words are mostly rare and
long words (for Hindi, under 5 % of them are among the 40–50k dictionary words), so the held-out
numbers mostly measure behaviour on unknown words; the list's own 1,000 most frequent words show
behaviour on what people type most (self-consistency, not held-out). Full tables:
`builds/keyboard/chunk9c-romanized-qa/eval/metrics.md`.
