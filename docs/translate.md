# Offline translation (Android)

Text is translated on the device by [CTranslate2](https://github.com/OpenNMT/CTranslate2)
running AI4Bharat's [IndicTrans2](https://github.com/AI4Bharat/IndicTrans2) distilled 200M
models. Models are **not bundled**: they are `translation` packs downloaded on request from our
own pack registry ([registry.md](registry.md)). The app never contacts upstream model hosts and
has no network access until the user opts in to the registry and confirms a download. Text is
translated on the device only; it is never sent anywhere, stored, logged or learned from.

## Using it

1. Settings → Translate → **Get translation models** opens the pack registry filtered to
   translation models. Allow registry access, Browse, read the licence, confirm the download.
   Two packs exist: English → Indian languages and Indian languages → English.
2. Tap **Translate** in the keyboard toolbar (pinned by default). A bar replaces the suggestion
   strip: *source language* ⇄ *target language*, the text being typed, and its status.
3. Type in the bar with the current keyboard. Phonetic Indian-language styles (such as Assamese,
   Bengali, or Hindi) write each word as the field shows it while composing (the top dictionary-ranked candidate, else
   the scheme's output): `moi bhal asu` with the Assamese style is `মই ভাল আছু` in the bar
   and in the field, translated as "I'm good". The bar has no candidate strip: personal words and alternative
   candidates are not offered there. After a 300 ms pause the text is translated and the translation
   is written straight into the app's field; each newer translation replaces the previous one as
   long as it is still right before the cursor (if the user moved the cursor or edited it,
   nothing is deleted). Back, Enter or the toolbar button closes the bar; the translation stays.
4. Tap a language to choose another; choosing the other side's language swaps them, ⇄ swaps.
   The pickers list the languages the installed models' manifests offer (`translation.source_languages`
   and `target_languages`), alphabetically by name. The pair is remembered while a model offers it.
   Otherwise the bar starts from the typing style's language when a model translates from it, else
   from the first offered language by name, into the first offered target by name (a preview
   direction only when it is the only one). With no model installed, the bar offers *Get models*.
   The language choices are a horizontally scrolling row of chips, so any number of languages fits;
   the chosen one is scrolled into view and announced as selected.

Translation is disabled in password and non-text fields. It works in incognito because nothing
is learned: the bar's text never reaches the prediction engine or history, and the translation
is inserted like a paste. Switching fields, apps or keyboards, hiding the keyboard, rotating or
the service ending cancels the running translation (per token), discards any late result unless
the same input session, package, field id and input type are still current, and frees the model.

Errors are shown in the bar: no model for the chosen direction (*Get models* opens Translate
settings), a model that is missing, damaged or changed (re-verified by SHA-256 when the bar
opens), out of memory, and engine failures. Only timings are logged (`UnsignedTranslate`).

## Model packs

A `translation` pack is an ordinary pack ZIP ([packs.md](packs.md)) with the CTranslate2 model
(`model.bin`, `config.json`, `source_vocabulary.json`, `target_vocabulary.json`), the upstream
SentencePiece models unchanged (`source.spm`, `target.spm`), `LICENSE` and `PROVENANCE.md`:

```json
"translation": {"format": "ctranslate2", "preprocessing": "indictrans2",
                "source_languages": ["en"], "target_languages": ["hi", "bn", "as"],
                "preview_directions": [{"source": "en", "target": "as"}]}
```

Every source/target pair with different languages is offered. `preview_directions` (optional)
marks offered directions published as a preview; each must be one the pack offers, listed once.
The app reads it from the installed manifest: those targets read "Assamese (preview)" in the
pickers, the bar's status and Translate settings, and the bar opens on another direction when
one exists. Where two installed models offer a direction, the one that translates it decides.
The six engine files must be
STORED so the engine reads them in place. The shared Rust verifier
(`translation::open_translation_pack`, JNI `Engine.translationPack`) streams the pack: every
listed size/SHA-256, no unlisted entries, CTranslate2 binary version 1–6 with a
`TransformerSpec`, the IndicTrans2 decoder settings, and a vocabulary tag for each offered
language. Translation packs may be up to 256 MiB, cannot depend on other packs and are refused
by the typing pack store: Android keeps them under `noBackupFilesDir/translate`.

Preparing registry packs (operator side; outputs are never committed):

```sh
tools/build-translate-packs.py /path/to/upstream /scratch/translate-packs   # needs ctranslate2==4.9.1
crates/packtool/target/debug/packtool registry /scratch/catalog /scratch/translate-packs/*
```

`tools/data/translate/models.json` is the lockfile: Hugging Face revision, size and SHA-256 of
every upstream file, and the SHA-256 of every converted file. The tool never downloads, refuses
changed upstream files and refuses to publish unless the int8 conversion reproduces the recorded
hashes. Prepared so far (local registry only; nothing is deployed):

| Pack | Upstream | Directions | Pack size |
|---|---|---|---:|
| `in.unsigned.translate.indictrans2.en-indic` 1.0.0 | `ai4bharat/indictrans2-en-indic-dist-200M` | en → hi, bn, as | ~214 MB |
| `in.unsigned.translate.indictrans2.indic-en` 1.0.0 | `ai4bharat/indictrans2-indic-en-dist-200M` | hi, bn, as → en | ~214 MB |

The Hugging Face repositories are gated (automatic approval). Files were obtained once,
operator side, and checked byte-for-byte against the official repositories' LFS SHA-256 / git
blob ids before conversion.

### Licences (checked at the source)

- **Model checkpoints: MIT** (IndicTrans2 README licence table: "Model checkpoints | MIT";
  `LICENSE` in each model repository, Copyright (c) AI4Bharat). Shipped inside each pack.
- **Training data** (same table): BPCC mined/seed/back-translation corpora CC0; the newly
  created seed corpora (BPCC-H-Wiki/Daily) CC-BY-4.0. No non-commercial or use-restricted terms.
- Engine: CTranslate2 MIT; SentencePiece, Ruy, cpu_features and SentencePiece's Abseil subset
  Apache-2.0; cpuinfo, protobuf-lite and Darts-clone BSD; spdlog and {fmt} MIT. Processing
  ported from IndicTransToolkit, the Indic NLP Library and sacremoses (all MIT). The notices are
  in Settings → Third-party notices.

### Rejected options

- **Mozilla Firefox translation models** (Bergamot/Marian): the release list has en↔hi and
  en↔bn but **no Assamese**, and needs a second engine (bergamot-translator, MPL-2.0; usable as
  a separately licensed library, but it would be a second native stack for two thirds of the
  languages).
- **OPUS-MT / Tatoeba Marian** (Hugging Face `Helsinki-NLP`, Apache-2.0/CC-BY-4.0): no
  en→as, as→en or en→bn model; Assamese only via the multilingual `opus-mt-en-inc`, whose own
  card reports Tatoeba eng→asm BLEU 2.7 / chrF 0.277; `opus-mt-en-hi` reports newsdev2014 BLEU
  6.9 / chrF 0.296. Not competitive (model cards saved with the chunk 9 evidence).
- **IndicTrans2 1B**: ~1 GB per direction int8, far over a phone keyboard's budget.
- **NLLB-200 distilled 600M**: CC-BY-NC-4.0 (non-commercial), excluded by policy.

## Engine

`bindings/translate` builds `libtranslate_ct2.so` for arm64-v8a, armeabi-v7a and x86_64 next to
the voice library (`bindings/native` groups both for Gradle; SDK CMake 3.31.6 because
CTranslate2 needs 3.24+). Sources are **fetched at build time**, not vendored: `deps.cmake` pins
CTranslate2 v4.9.1, its Ruy/cpuinfo/cpu_features/spdlog commits and SentencePiece v0.2.1 as
GitHub archives with SHA-256 (a mismatch fails the build).

- CPU only: Ruy GEMM (int8), no OpenMP/MKL; kernels `-O3` in every variant. CTranslate2's NEON
  kernels on arm64; on 32-bit ARM its generic kernels (Ruy keeps NEON); x86_64 baseline.
  Bionic has no `pthread_setaffinity_np`; `android_compat.h` supplies it (never used: no pinning).
- `NativeTranslator.open(path, names, offsets, sizes, threads)` reads the STORED entries in
  place through seekable region streams. `translate()` takes `\n`-separated processed
  sentences and the IndicTrans2 language tags; greedy search (the app's mode) checks cancel per
  token. Handles live in a `shared_ptr` map: close during translation is safe, a concurrent
  call is refused, cancel is permanent for the handle.
- `core::translation` (Rust, shared with web/Linux) ports IndicProcessor: normalisation,
  placeholders for URLs, e-mail, numbers and handles, Moses tokenisation for English, Indic
  normalisation and tokenisation, Bengali-script ↔ Devanagari transliteration (the model's
  shared script), sentence splitting with the original line breaks and spacing restored.
- Android (`TranslateSession`): one worker thread verifies (full SHA-256) and opens the model
  once per bar session, caches translated sentences in memory (so typing re-translates only the
  changed sentence) and drops results that a newer request superseded. 1–4 threads.

## Quality (measured)

[FLORES-200](https://github.com/facebookresearch/flores) devtest (CC-BY-SA 4.0 per the
repository's README; used only for scoring, never shipped), first 200 sentences per direction in file order,
sacreBLEU chrF++ / BLEU (default tokeniser). *Reference*: AI4Bharat's own Python pipeline
(IndicTransToolkit + CTranslate2 4.9.1 Python, beam 4). *App*: the app's own path on the host —
Rust processing through the real JNI exports and `libtranslate_ct2.so`, greedy like the app.

| Direction | Reference chrF++ / BLEU | App (greedy) chrF++ / BLEU |
|---|---:|---:|
| en → hi | 60.28 / 38.1 | 59.97 / 37.4 |
| en → bn | 50.18 / 18.8 | 49.26 / 18.0 |
| en → as (preview) | 38.78 / 7.5 | 38.27 / 7.2 |
| hi → en | 67.97 / 46.1 | 67.46 / 45.6 |
| bn → en | 62.48 / 38.0 | 62.57 / 38.3 |
| as → en | 57.14 / 32.0 | 56.52 / 30.8 |

The app's greedy search stays within 1 chrF++ of the reference beam-4 pipeline in every
direction.

**English → Assamese is a preview.** It is clearly the weakest direction (chrF++ 38.3, BLEU 7.2;
spot checks show wrong word choices such as "mice" as উৰু). It is published, not hidden,
because the output is Assamese in the correct script (ৰ/ৱ, not Bengali র/ব) that conveys the
gist, and the `en-indic` pack lists it in `translation.preview_directions`
(`tools/data/translate/models.json`), so it is labelled "Assamese (preview)" in the bar's language
picker, the bar and its status, and in Translate settings until Basanta's native review. Native review of the other
directions is pending too.

## Measurements

**VM numbers, not phone numbers:** Android 13 x86_64 VM (4 threads), debug APK, measured
through the real keyboard with independent readback. ARM phone latency is not measured yet.

| What | VM measurement |
|---|---|
| Opening a model (full SHA-256 verification of the ~214 MB pack + load) | 5.2–5.8 s, once per bar session and direction pack |
| Translating one short sentence (engine log) | 0.1–0.4 s |
| Last key tap → translation in the field, model loaded | ≤ 2.5 s (includes the 300 ms pause and the harness's readback polling) |
| Keyboard process memory (total PSS) | 143 MB idle; 478 MB with a model loaded; 260 MB after the bar closed |

The first translation in a bar session waits for the model check; later edits only translate
the changed sentence.

## Tests

```sh
cargo test --manifest-path crates/resource-format/Cargo.toml   # translation pack format
cargo test --manifest-path core/Cargo.toml translation         # IndicTrans2 processing
cargo test --manifest-path crates/packtool/Cargo.toml          # stored ZIP + registry publication
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest tools.test_translate_packs registry.test_server -v
JAVA_HOME=/path/to/jdk17 python3 bindings/translate/tests/smoke.py --en-indic en-indic.zip --indic-en indic-en.zip --out /scratch/translate
cd apps/android && ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

`smoke.py` runs the real Java → JNI → CTranslate2 path on the host (exact outputs against
CTranslate2's Python package, busy refusal, cancel, close, invalid arguments, damaged regions).

## Not done

Web/Linux/Node translation UI (the processing and pack format are shared; engine bindings for
those targets come with that UI); translating the field's existing text; ARM phone latency;
registry deployment and signing; other Indian languages (the models support 22, packs offer
only the evaluated three).
