# Offline voice engine checkpoint (chunk 8, incomplete)

**Voice typing is not available in the IME yet.** This change integrates the real,
CPU-only whisper.cpp decoder and exercises Java → JNI → model inference on Linux
and Android. It intentionally adds no nonfunctional microphone button or fake
transcript. Existing typing/hardware behaviour and pack/registry formats are unchanged.
Chunk7 physical USB/Bluetooth acceptance remains open independently.

## Dependency and build

`third_party/whisper.cpp` is a Git submodule pinned to
`b028db2ee0a4cba654c1699b0f5400d515227365`, MIT (ggml authors). Initialize with:

```sh
git submodule update --init --recursive
```

Android Gradle builds `libvoice_whisper.so` for arm64-v8a, armeabi-v7a and x86_64,
NDK27.0.12077973 / minSdk24. This is separate from the unchanged Rust JNI library.
The native dependency is compiled into the APK; **model weights are not**. Full
upstream MIT notice is included in `assets/licenses/whisper.cpp-MIT.txt`.

CPU/GPU/provider downloads are not runtime dependencies. GPU, OpenMP, BLAS and
host-native instruction assumptions are disabled. In particular `GGML_NATIVE=OFF`
alone is insufficient: upstream defaults still enable AVX2/FMA/F16C/BMI2. These
caused an observed SIGILL on the test host and are explicitly disabled. whisper/ggml
and the JNI adapter are compiled with `-O3` in every variant, including debug APKs
(AGP's debug configuration otherwise builds them unoptimized).

## Engine boundary

`in.unsigned.keyboard.voice.NativeWhisper` accepts an **already verified local**
standard whisper.cpp GGML file and normalized mono16kHz float PCM. It has no
microphone, network, registry, editor, dictionary or personal-data access.

- Call open/decode/close on a worker, never on the UI thread. The IME does not call
  this adapter yet; the bounded microphone/session worker is still to be implemented.
- Each segment is at most30seconds, each call1–4CPU threads, explicit supported
  Whisper language (not translation), optional UTF8 prompt capped1024bytes.
- Sub250ms fragments and effectively zero-energy audio return empty, not a fabricated
  transcript. This energy gate is **not** a speech detector or a silence auto-stop UI.
- Cancel permanently invalidates that instance. Close is idempotent. An in-flight
  native call owns its context until it exits, even if another thread cancels/closes.
  Concurrent decode on the same context is refused, not queued or raced.
- Cancellation uses the official encoder/graph callbacks, but can wait for a large
  noninterruptible kernel. Observed host latency included5.6seconds; do not block the
  main thread waiting for it. No stale editor insertion is implemented at this layer.
- Invalid inputs, missing/basic-invalid GGML, incompatible model loading, C++ allocation
  exceptions and inference errors surface as Java exceptions. This does not guarantee
  recovery from the OS low-memory killer or every malformed native tensor file. A512MiB
  file ceiling is not an Android memory-availability guarantee; full verified provenance,
  streaming hash validation and model-specific memory admission remain required above it.

UTF8 crosses JNI as byte arrays, avoiding JNI modified-UTF8 corruption of Indic text.
Raw audio is never persisted or transmitted by the adapter. Explicit test tools read
licensed fixture files; they are not production audio storage or download code.

## Reproduce real host inference

Provide weights prepared server-side; the test does not fetch them. JDK17, CMake3.22+,
Ninja and a C/C++ compiler are required. Keep output and models outside Git:

```sh
JAVA_HOME=/path/to/jdk17 python3 bindings/voice/tests/smoke.py \
  --model /operator-prepared/ggml-tiny.bin --out /scratch/voice-smoke
```

This exercises the actual Java adapter/native decoder against the pinned upstream
`samples/jfk.wav`, checks its independently known speech, silence/short segments,
invalid inputs/model/closed handles, permanent cancellation and busy/close races.
In-flight tests observe native execution/CPU use rather than sleeping or adding
production test hooks. `DecodePcm.java` evaluates arbitrary signed16mono16kHz PCM
through the same adapter without substituting expected text.

`bindings/voice/tests/build-android-fixture.py IME_DEBUG_APK OUT` builds a **disposable**
Android test package, using the exact packaged x86_64 JNI bytes and the repository's
public debug key. Its instrumentation accepts `model_uri`, `pcm_uri`, `model_sha256`
from operator-created user-specific MediaStore fixtures. It verifies the model hash,
executes inference off the main thread and reports the actual output/performance.
It records no microphone input. Remove its package/data and restore the prior user
when done; this is not permission/download/editor/mic UI acceptance.

## Observed models and quality, not a product default

Weights were fetched by test preparation, not by the keyboard, from the official
whisper.cpp model location, Hugging Face `ggerganov/whisper.cpp` revision
`5359861c739e955e79d9a303bcbc70fb988958b1`. They use standard upstream GGML, no custom
model payload. Model card says MIT; OpenAI Whisper revision
`86098128c0b4f24f0e2aa2994de830614b474227` README explicitly applies MIT to model
weights, with copyright2022OpenAI. No model is bundled or committed here.

| Model | Bytes | SHA256 |
|---|---:|---|
| multilingual tiny | 77691713 | `be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21` |
| multilingual small | 487601967 | `1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b` |

Tiny transcribed the11second JFK fixture correctly on Linux and Android:

> And so my fellow Americans ask not what your country can do for you ask what you can do for your country.

Host i7-2600K/4CPU threads: ~5.9s decode; earlier smoke JVM peak240136KiBRSS.
Android13x86_64 VM: ~69.9s decode; loaded process PSS203294KiB. These are different
metrics/environments, not device-wide/mobile benchmarks. Small required~58–61s and
~776–778MiBRSS on the host for9–16s Indic clips.

**Language-token acceptance does not establish Assamese support or usable accuracy.**
One fixed first-test-archive sample per language from Google FLEURS revision
`70bb2e84b976b7e960aa89f1c648e09c59f894dd` (CC-BY-4.0, Google/FLEURS contributors)
was decoded with explicit as/bn/hi. Tiny emitted romanized text for all3; small emitted
Devanagari for Assamese/Bangla and inaccurate Hindi. Thus neither is an accepted
multilingual default. These are severe observed spot-check failures, not corpus WER
or proof that every utterance fails. No synthetic speech or invented recognition
output is used. Retained external QA evidence has exact filenames, references,
attributions, hashes, actual transcripts and logs; do not infer accuracy from tags.

## Still required before voice typing is usable

1. Extend the existing validated ZIP manifest/artifact scheme for speech metadata and
   standard GGML with per-file verified licences/attribution; large-file streaming and
   memory admission. Current `speech_to_text` kind is still refused by shared validation.
2. On-demand models only through our own read-only registry and explicit consent.
   The current32MiB registry limit is too small; do not silently raise every pack limit.
   No local model catalog/download acceptance has been completed in this checkpoint.
3. Android toolbar/mic action, first-use permission/model selection/download, recording
   indicator, local AudioRecord/routing, bounded segmented worker and long-form flow.
4. Guard partial/final insertion by current field/editor/user/session identity; cancel
   on switching/rotation/hide/revoke/unsupported/password fields; no background recording.
   Privacy-gated optional personal-word prompt, configurable silence auto-stop, errors/retry.
5. Real user10 touch download/permissions/mic/stop/cancel/editor switching and independent
   text readback. Physical Bluetooth microphone quality and live VM audio remain unverified.
6. Suitable multilingual model evaluation, especially actual Assamese transcription/script.

No cloud speech API, provider proxy, secret, deployment, signing/security design,
localization, version bump or physical-hardware workaround is introduced.
