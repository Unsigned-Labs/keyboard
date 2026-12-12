# Offline voice typing (Android)

Speech is recognised on the device by [whisper.cpp](https://github.com/ggml-org/whisper.cpp)
running an OpenAI Whisper model. Models are **not bundled**: they are `speech_to_text` packs
downloaded on request from our own pack registry ([registry.md](registry.md)). The app never
contacts upstream model hosts, and there is no network access until the user opts in to the
registry and confirms a download. Audio stays in memory on the device; it is never stored or sent.

## Using it

1. Settings → Voice typing → **Get voice models** opens the pack registry filtered to voice
   models. Allow registry access, Browse, pick a model, read its licence, confirm the download.
2. Tap the **mic** in the keyboard toolbar (pinned by default). The first time, Android asks for
   microphone access in a small activity (an input method cannot show that prompt itself);
   tap the mic again afterwards.
3. Speak. The panel shows *Speak now* / *Listening…* with a level bar, **Stop** and **Cancel**.
   Recording ends on Stop, after the configured silence once speech was heard (Settings → Stop
   after silence: off/1/2/3/5 s, default 2 s), when no speech starts within 8 s, or at 30 s.
4. *Transcribing…* runs on a worker thread; the text is inserted into the same field, with a
   separating space after preceding text. It is inserted as typed text: no learning/autocorrect.

Voice language: *Match typing language* (the typing style's language if the model offers it,
else the model's first language) or an explicit language from the model's list. Whisper's own
language detection is not used.

The mic is disabled — and refuses to record — in password fields, non-text fields and incognito
(manual or editor-requested `IME_FLAG_NO_PERSONALIZED_LEARNING`). Leaving the field, switching
editors, hiding the keyboard, rotating, or the service being destroyed cancels the session;
there is no background recording. A late transcript is discarded unless the same input session,
package, field id and input type are still current.

Errors are shown in the panel with a recovery action: microphone permission denied or revoked
(*Allow microphone*; after a permanent denial app settings open), no model installed, model
missing/damaged/incompatible (re-verified on every session) or out of memory (*Voice typing*
settings), microphone unavailable or busy.

## Model packs

A `speech_to_text` pack is an ordinary pack ZIP ([packs.md](packs.md)): `pack.json`, the
upstream whisper.cpp GGML file as `model.bin`, `LICENSE` and `PROVENANCE.md`, each listed with
SHA-256 and size. The manifest section names the format and the languages the model is
**offered** for (evaluated, see below):

```json
"speech_to_text": {"format": "whisper.cpp-ggml", "languages": ["en"]}
```

`model.bin` must be STORED (uncompressed) so apps read the weights in place. The shared Rust
verifier (`speech::open_speech_pack`, JNI `Engine.speechPack`) streams the file: every listed
size/SHA-256, no unlisted entries, GGML magic and whisper hyper-parameters; English-only
vocabularies may only claim `en`. Speech packs may be up to 192 MiB (typing packs stay at
32 MiB), cannot depend on other packs, and are refused by the typing pack store: Android keeps
them under `noBackupFilesDir/voice` (not in backups) and the typing engine never loads them.
Removal is in Voice typing settings; registry update checks include installed model versions.

Preparing registry packs (operator side, never in the app):

```sh
tools/build-voice-packs.py /path/to/upstream-ggml-files /path/to/voice-packs
crates/packtool/target/debug/packtool registry /path/to/catalog /path/to/voice-packs/*
```

`tools/data/voice/models.json` pins each published model: upstream file, revision, size,
SHA-256, offered languages and evaluation note. The tool refuses files that differ and never
downloads. Prepared so far (local registry only; nothing is deployed):

| Pack | Upstream file | Bytes | SHA-256 | Languages |
|---|---|---:|---|---|
| `in.unsigned.voice.whisper.tiny` 1.0.0 | `ggml-tiny-q8_0.bin` | 43537433 | `c2085835…2d1cca` | en |
| `in.unsigned.voice.whisper.base` 1.0.0 | `ggml-base-q8_0.bin` | 81768585 | `c577b9a8…cbb7d9` | en |

Source: Hugging Face `ggerganov/whisper.cpp` revision `5359861c739e955e79d9a303bcbc70fb988958b1`.
These q8_0 files are byte-identical to `whisper-quantize` output from the pinned engine commit
applied to the same revision's f16 files, so they are reproducible. Weights: OpenAI Whisper,
MIT (`openai/whisper` revision `86098128c0b4f24f0e2aa2994de830614b474227` README: "code and
model weights are released under the MIT License"); GGML conversion by the whisper.cpp
contributors (MIT). FUTO's voice models are not used (non-MIT licence).

## Engine

whisper.cpp (MIT) is not in the repository: CMake fetches its GitHub source archive for commit
`b028db2ee0a4cba654c1699b0f5400d515227365` at build time and checks its SHA-256
(`bindings/voice/deps.cmake`, the same lockfile style as `bindings/translate/deps.cmake`); a
mismatch fails the build. `bindings/voice` builds `libvoice_whisper.so`
for arm64-v8a, armeabi-v7a and x86_64 (NDK 27, minSdk 24) through Gradle/CMake, separate from
the Rust JNI library. The full whisper.cpp MIT notice is in Settings → Third-party notices (`res/raw/third_party_notices.txt`).

- Kernels are compiled `-O3` in every variant. AGP's debug configuration had built ggml at
  `-O0`: that alone made the 11 s JFK sample take 69.9 s on the Android VM.
- `GGML_NATIVE` is off and AVX/AVX2/FMA/F16C/BMI2 are disabled explicitly (upstream defaults
  enabled them; a SIGILL was observed on an AVX-only CPU). x86_64 uses the Android ABI baseline
  (SSE4.2); arm64 uses baseline NEON (no dotprod/fp16 assumption, so Cortex-A53 still works).
- `NativeWhisper.open(path, offset, size)` reads the model region in place through a whisper.cpp
  model loader. Decode is greedy, no timestamps, no translation, explicit language, ≤30 s of
  16 kHz mono float PCM, 1–4 threads (`availableProcessors`, capped at 4), optional ≤1 KiB prompt.
  UTF-8 crosses JNI as byte arrays. Near-silent or <250 ms input returns empty text instead of
  letting the model invent text.
- Handles are IDs into a `shared_ptr` map: close during decode cannot free a running context;
  a second concurrent decode is refused. Cancel uses whisper's abort callbacks; it may wait for
  a running kernel (host observations 30 ms–5.6 s), so the UI never waits for it.
- Android (`VoiceInput`): one recorder thread (AudioRecord `VOICE_RECOGNITION`, bounded 30 s
  buffer) and one worker that verifies, opens, decodes and closes in order, so a new session
  can't load a second model while an old one decodes. Buffers are zeroed after use. Only timing
  is logged (`UnsignedVoice` tag), never text or audio.
- `audio_ctx` trimming (encoding less than the 30 s window) was measured and rejected: tiny f16,
  q5_1 and q8_0 all looped/hallucinated on the JFK sample.

## Measurements

One Intel i7-2600K host (4 cores/8 threads; builds limited to SSE4.2). The Android 13 x86_64 VM
runs on that host's CPU; **these are VM/desktop numbers, not phone numbers.** JFK 11 s sample.

| Where | Model | Threads | Decode | Memory |
|---|---|---:|---:|---|
| VM, decoder-boundary instrumentation, before (`-O0`) | tiny f16 | 4 | 69 917 ms | PSS 203 MB |
| same, `-O3` | tiny f16 | 4 | 4 781 ms | PSS 203 MB |
| same, `-O3` | tiny q5_1 | 4 | 3 755 ms | PSS 160 MB |
| same, `-O3` | tiny q8_0 | 1 / 2 / 4 | 7 500 / 4 004 / 2 125 ms | PSS 170 MB |
| VM, full IME path, injected audio (13 s incl. silence) | tiny q8_0 pack | 4 | 4 468 ms; 6 370 ms while sampling `dumpsys meminfo` | IME PSS 118 MB idle → 196 MB loaded → 285 MB peak → 137 MB after |
| host `whisper-cli` | tiny f16 / q5_1 / q8_0 | 4 | 5.46 / 5.43 / 1.68 s total | — |

On the VM, model verification (full SHA-256) and loading took ~1.4 s, overlapped with speaking.
q8_0 is fastest here because ggml has SSSE3 q8_0 kernels while f16 needs F16C. ARM phones
were not measured.

## Recognition quality (measured)

FLEURS (google/fleurs revision `70bb2e84b976b7e960aa89f1c648e09c59f894dd`, CC-BY-4.0), first
20 test utterances per language in archive order (not cherry-picked), decoded like the app
(greedy, explicit language, no fallback). CER/WER after lower-casing and removing punctuation,
capped at 1.0 per utterance.

| Model | en WER | hi CER | bn CER | as CER |
|---|---:|---:|---:|---:|
| tiny q8_0 | 0.165 | 0.999 (romanised) | 1.000 (romanised) | 1.000 (romanised) |
| base q8_0 | 0.115 | 1.000 (romanised/Urdu script) | 1.000 | 0.999 |
| base q8_0 + native-script prompt | — | 0.837 | 0.972 | 0.984 |
| small q8_0 (264 MB) | — | 0.303 | 1.000 (Devanagari output) | 0.999 (Devanagari output) |

The published packs therefore offer **English only**. Hindi needs at least `small`, which is
over the 192 MiB limit, slow (~15 s per utterance on the host) and still poor. Whisper up to
`small` does **not** produce usable Bengali or Assamese; it writes them in Devanagari. Assamese
support cannot be inferred from the language tag. A better Indic model (MIT/Apache-licensed,
GGML-convertible) can be published as a pack with those languages without code changes.

Evidence (outputs, references, hashes, logs): `builds/keyboard/chunk8-voice-qa/`.

## Tests

```sh
cargo test --manifest-path crates/resource-format/Cargo.toml   # speech pack format
cargo test --manifest-path crates/packtool/Cargo.toml          # stored ZIP + registry publication
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest tools.test_voice_packs -v
JAVA_HOME=/path/to/jdk17 python3 bindings/voice/tests/smoke.py --model ggml-tiny-q8_0.bin --out /scratch/voice
cd apps/android && ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

`smoke.py` runs the real Java → JNI → whisper path on the host against `samples/jfk.wav` from the
fetched, hash-checked whisper.cpp source (silence, short input, invalid arguments/models, model regions inside a larger
file, cancel and busy/close races); `DecodePcm.java` decodes arbitrary PCM the same way. Device
helpers (outputs stay outside Git): `build-android-fixture.py` (decoder-boundary
instrumentation) and `build-ime-injection.py`, an instrumentation that runs inside the **debug**
IME and sets `VoiceInput.debugInjectedPcm`, so the mic key records given PCM instead of the
microphone (release builds ignore it). Results obtained that way are labelled *injected audio*,
not live-microphone acceptance.

## Not done

Streaming partial results (one window of ≤30 s, inserted when final); recordings longer than
30 s; a speech/VAD model (end-pointing is energy-based: steady loud noise keeps recording until
Stop or 30 s); live-microphone acceptance on a phone; ARM/phone latency; registry deployment and
signing; web/Linux voice UI; usable Indian-language speech models.
