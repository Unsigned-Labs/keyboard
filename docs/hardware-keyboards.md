# Android physical keyboards

Physical keyboard events use the selected installed typing style and the same Rust/JNI
transliteration, candidate ranking and native `directEdit` path as touch input. There is no
second hardware transliterator or language list. Android's selected physical keyboard layout
converts keys into Unicode (`KeyEvent.getUnicodeChar`); Unsigned processes that text. Shift
and Caps Lock are supplied by Android, not the touch keyboard's auto-capitalization.

For native styles, Unicode arriving from the system layout goes through the pack's native
transforms. **Touch CLDR packs do not declare desktop scan-code mappings.** A Latin system
keyboard layout is not automatically converted into InScript/Probhat/Jatiyo positions. Select
the appropriate physical keyboard layout in Android for native Unicode; no arbitrary QWERTY
positional mapping is inferred from touch key order. Alt/AltGr combinations are left to the
editor/system, including native characters supplied through AltGr.

## Candidates, controls and visibility

- Ordinary physical typing composes in the editor and shows the normal candidate strip.
  When the soft keys are hidden, Android's separate candidates area contains a horizontally
  scrollable strip with typing-style, system-keyboard-picker and emoji controls.
- While a word has candidates, Down/Up cycles the choices (visible underline with soft keys,
  `›` in the hardware-only strip). Enter chooses the highlighted choice, or the first choice
  if none is highlighted, using the same separator behaviour as a candidate tap. Space uses
  the existing Space commit/correction path. Held Space inserts spaces, not double-space
  punctuation. Backspace uses the shared deletion/transform path and supports repeats.
- **Shift + Space** cycles currently usable/enabled pack styles. The dedicated **Language**
  key also cycles them when Android forwards it; some systems intercept it to switch the
  physical keyboard layout before the IME sees it. **Shift + Language** opens Android's
  system input-method picker when forwarded. Long-press the on-screen style key/Space and
  choose **System keyboard picker** for a system-independent fallback. The dedicated **Symbol**
  (`KEYCODE_PICTSYMBOLS`) key opens emoji. These keys are not available on every keyboard;
  on-screen controls are the fallback. No Ctrl/Alt shortcut is reserved.
- Left/Right, Home/End, ordinary Up/Down with no active word candidates, Tab, Enter without
  candidates, modifier keys, Ctrl/Alt/Meta/Sym/Fn combinations and unrelated input devices
  remain with the editor. Passed navigation/shortcuts finish IME composition and discard
  editor-local transform/undo context. A consumed down owns only its matching device/key/
  down-time up; repeat downs type repeatedly. Dead-key accents and the following printable
  key stay with Android's editor dead-key handling instead of being transliterated.
- Password, email, URL, numeric, phone and `TYPE_NULL` fields bypass hardware transformations.
  Incognito and no-personalized-learning fields still transliterate but have no candidates,
  personalization or learning, following the existing privacy policy.
- Settings → Configure → Physical keyboard → **Show on-screen keyboard with physical
  keyboard** defaults off. Off follows Android's standard visibility policy (including the
  system's own “show virtual keyboard” override); it does not forcibly override explicit
  user/system requests. On permits the full keyboard alongside a physical QWERTY keyboard.
  The setting is included in portable settings backup/reset. Emoji is an explicit show request.

Session setup belongs to `onStartInput`, not only `onStartInputView`: hardware-only input
must work before soft keys ever appear. Editor/restart/caret/style changes reset the same
composition, direct-edit, learning and undo guards as touch typing.

## Android subtypes: static metadata and dynamic packs

`tools/generate-android-subtypes.py` reads the actual **packtool Android output index and
ZIP manifests**, after catalog platform filtering. Gradle generates `xml/method.xml` and
string resources: one unified “Installed pack languages” subtype plus one subtype for each
bundled input method. BCP 47 language/script, name and method ID come from the packs. A
stable nonzero SHA-256-derived subtype ID survives label changes; collisions fail the build.
All styles retain ASCII credential fallback. The generator and service discover languages
dynamically from installed pack metadata.

Selecting a generated pack subtype activates it only if that method is still usable and
enabled. Removed/disabled methods cannot be restored through an Android subtype callback;
the existing preference/mandatory fallback is used. System subtype choices are not the
same as the app's style-enable preferences.

**Downloaded/imported packs cannot reliably add/remove Android's system subtype list at
runtime.** Android deprecated `InputMethodManager.setAdditionalInputMethodSubtypes` in API
29 and recommends a unified subtype with IME-owned switching for downloadable languages.
We use that supported design on all API 24+ versions rather than promise obsolete dynamic
registration on some devices. New usable packs appear in the in-app style list/Language-key
cycle immediately; removal/disable removes them there. The APK's static system subtypes
change only when its bundled distribution is rebuilt/reinstalled. A removed bundled pack
can therefore leave a stale system subtype entry; selecting it safely falls back. Registry
network access is not involved in any subtype generation or selection.

## Primary platform references

- Android `InputMethodService`: `onStartInput`, `onStartInputView`, `onKeyDown`,
  `onEvaluateInputViewShown`, `setCandidatesViewShown`, `requestShowSelf` (API 28;
  older releases use `showWindow`).
  <https://developer.android.com/reference/android/inputmethodservice/InputMethodService>
- Android `InputMethodManager.setAdditionalInputMethodSubtypes` deprecation and unified-subtype guidance:
  <https://developer.android.com/reference/android/view/inputmethod/InputMethodManager#setAdditionalInputMethodSubtypes(java.lang.String,%20android.view.inputmethod.InputMethodSubtype[])>
- `KeyEvent.getUnicodeChar`, including the `KeyCharacterMap.COMBINING_ACCENT` flag:
  <https://developer.android.com/reference/android/view/KeyEvent#getUnicodeChar(int)>
- BCP 47 language tags (API 24), stable IDs and ASCII capability:
  <https://developer.android.com/reference/android/view/inputmethod/InputMethodSubtype.InputMethodSubtypeBuilder>

Verification and limitations are recorded separately under
`builds/keyboard/chunk7-hardware-qa/` in the owning Workspace directory. Synthesized key
events are not evidence of USB/Bluetooth or a physical/emulated input-device path.
