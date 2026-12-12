# Offline swipe typing

Android can swipe across the visible letters, then lift to commit the first dictionary candidate.
The strip keeps alternatives for that committed word. Picking one replaces only the unchanged,
collapsed-cursor suffix; moving the caret or changing editors/styles ends that opportunity.
A following gesture inserts one separator lazily, so punctuation attaches to the preceding word.
An immediate Backspace removes the last gesture word; after Space/caret movement ordinary deletion
resumes. Taps, long-press alternatives, Backspace word-delete and Space cursor-slide keep their
separate input paths. Multi-pointer/cancel, outside release and oversized strokes are discarded.
No match commits nothing and announces that the user can tap instead. There is no invented raw
word automatically inserted from a noisy path.

Settings → Swipe typing offers enable, trail and sensitivity (50–150, neutral 100). Enable and
trail default **on**, checked against the locally installed Gboard 12.4.05 preload's settings;
this is not a claim about the latest Play release. Google's primary help describes letter-to-letter
sliding and lifting to type, but does not specify numerical sensitivity defaults. Our neutral 100
is an original conservative threshold, not a claimed Gboard equivalent. Evidence of the local
read-only comparison is in `builds/keyboard/chunk6-swipe-qa/gboard-settings-readback.json` outside
this repository. Primary help: <https://support.google.com/gboard/answer/2811346?hl=en>.

## Architecture and privacy

* Original MIT implementation; no GPL/FUTO or third-party gesture source/dependency copied.
* Shared `PackStore::gesture` / `Engine::gesture`, JNI `Engine.gesture`, and wasm/Node
  `PackStore.gesture` consume the same bounded JSON request. Web/extension/Linux gesture **UI**
  is not added here; those clients can call the new core API.
* Only installed, active dictionaries contribute vocabulary/frequency/flags. Layouts and
  transliteration schemes remain pack content. Missing/disabled dictionaries yield no candidates;
  native/direct and non-letter roles are not decoded. There are no word-to-path examples,
  language tables, external models or server calls in the decoder.
* Android suppresses swipe typing for password/numeric/email/URL editors, incognito,
  no-personalized-learning fields, suggestions-off, dictionary-free styles and internal panel
  searches. TalkBack touch exploration keeps ordinary virtual-key actions, not gesture capture.
* Gesture typing does not learn, even in ordinary fields. Strokes and suffixes are ephemeral,
  never written to preferences, history, backup, telemetry or pack state. Only the three user
  preferences participate in the existing explicit backup allow-list.

## API

Request (coordinates use one caller-local coordinate system):

```json
{"keys":[{"text":"a","x":0,"y":0,"width":40,"height":50}],
 "points":[{"x":20,"y":25,"time_ms":0},{"x":60,"y":25,"time_ms":100}],
 "limit":5,"sensitivity":1.0,"case":"lower","block_offensive":true}
```

A real request must supply **all actual active letter key rectangles**, including split gaps and
floating/resized offsets, not an assumed QWERTY grid. Case is `lower`, `title` or `upper`; it changes
output casing, not dictionary search. Result is `{"candidates":[{"text":"…","score":0.0}],"raw":"…"}`.
Lower score ranks first. `raw` is diagnostic nearest-sampled-key text, **not a guaranteed spelling or
an automatic commit**. Candidate limit is capped at 12, requests at 256,000 bytes, keys at 128,
points at 2,048, stroke duration at 40–10,000 ms, word readings at 32 Latin bytes. Invalid JSON is
an error in binding APIs; invalid geometry/time/unsupported methods return no candidates.

## Algorithm and limits

Endpoint distance and path-length gates prune vocabulary. The remaining words' key-center
polylines collapse adjacent equal letters (dictionary spelling restores repeats), are resampled
by arc length to 32 points and compared with banded dynamic time warping. Absolute proximity,
ordered shape, start/end and a modest log-frequency prior determine rank. This is not a neural
language model and has no sentence-context rescoring or personalized vocabulary.

Phonetic indexing inverts the installed scheme's categories, vowel marks, explicit virama,
combination and joined-consonant metadata. The bounded 16-reading beam includes inherent-vowel
omission and alternate spellings, so Latin paths can retrieve Indian-language dictionary outputs
(for example Assamese, Bengali, or Hindi). It is deliberately **not exhaustive**: unusual long spellings, punctuation/apostrophes,
unsupported scheme inversions and out-of-vocabulary names can be missed. Same-path homophones,
repeated-letter ambiguity and very short words depend heavily on frequency and alternatives.

Indexes are lazy and invalidated with pack changes. Decoding currently runs synchronously on
Android lift; cold phonetic indexing and ambiguous paths can pause the UI. No physical-device
latency or human-gesture accuracy claim is made. The QA report records cold/warm host release
latency and a frozen, held-out synthetic corpus with curved/noisy paths at three widths. That
benchmark is useful for regression, **not** a substitute for a broad human typing study or a
claim of Gboard-quality recognition.

Reproducible API smoke after packtool build:

```sh
node bindings/tests/gesture.smoke.mjs /path/to/fresh.node /path/to/packtool-output
node bindings/tests/gesture.smoke.mjs bindings/wasm/pkg/transliterator_wasm.js /path/to/packtool-output
```

The Android host runner also invokes actual compiled Kotlin → JNI calls with independent,
hand-plotted English/repeated-letter and Assamese/Bengali/Hindi fixtures, and checks every ABI
export against Kotlin external methods. Device editor readback remains a separate requirement.
