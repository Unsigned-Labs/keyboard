# Changelog

All notable changes to Keyboard by Unsigned are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [extension-v1.1.0] - 2026-12-12

### Added
- **Add Indian languages**: the extension's Languages page installs ways to type from the signed registry, with an example and download size for each, and More word suggestions. It removes or updates them too. Downloads stay off until you allow them.

### Changed
- **English only built in**: Indian languages come from the registry.
- **Own release**: the extension has its own version and release (`extension-v*`) with Chrome and Firefox ZIPs and SHA-256 sums.
- **Keyboard by Unsigned**: the extension, its popup and its Languages page carry the product name.

## [android-v1.4.0] - 2026-12-12

Update the app before installing packs from the new registry: version 1.3.0 can't install packs in the new pack format.

### Added
- **36 Indian languages** in one A–Z list. English is built in; each Indian language is a pack from the registry.
- **"How do you want to type?"**: each language lists its ways to type with an example (`namaste → नमस्ते`), whether it gives word suggestions, and its download size. Extras offer more word suggestions and emoji search.
- **Packs page**: the same language cards with switches to turn ways to type off and on, delete buttons, "Remove <language>", and "Show all files".
- **Word suggestions on letter keyboards**: native-script layouts suggest and complete words as you type.
- **Sylheti typing** in Syloti Nagri letters, from the Keyman Sylheti keyboard.
- **Local test registry for debug builds**: `tools/local-registry.sh` serves a registry that a debug APK built with `-PregistryTestUrl` reads.

### Changed
- **Registry page reworked**: Add languages, Themes, and Check for updates / Update all.
- **Translation languages come from the installed models**, including which directions are previews.
- **Accessibility labels** for the setup, Packs, and registry screens.

### Fixed
- Generated layouts type their own script instead of Latin letters.

## [linux-v1.4.0] - 2026-12-12

Update the app before installing packs from the new registry: version 1.3.0 can't install packs in the new pack format.

### Added
- **Word suggestions in native scripts**: the engine suggests and completes words for native-script layouts.

### Changed
- **English only built in**: the Linux packages bundle English; install Indian languages from the registry with `unsigned-keyboard registry install <pack-id>`, which also installs the packs that way to type needs.
- **New pack format**: packs describe themselves (description, script, an example per way to type, which dictionary an add-on extends), and the engine reads the bundled index entry of each pack.
- **Registry compatibility** with the new catalog: Indian language packs, themes, and models install from the registry.
- **Keyboard by Unsigned**: the settings app, desktop entry, and IBus and Fcitx5 input sources carry the product name.

### Fixed
- `unsigned-keyboard registry install` installs the newest version of a pack and lists only the newest versions.

## [1.2.0] - 2026-12-03

### Added
- **Unified offline emoji & kaomoji search** on Android (`All`, `Emoji`, and `Kaomoji` filter chips, multilingual and literal symbol matching, accessible from both Emoji and Kaomoji tabs).
- **Offline WordStyles** on Android: render typed Assamese, Bengali, Hindi, and Latin text into 8 local PNG card styles (including active theme colors) and share via `InputConnectionCompat.commitContent` and `FileProvider`.
- **Signed pack registry verification**: Nostr kind `30078` (BIP-340 Schnorr) signature and anti-rollback verification of `catalog.json.sig` against the pinned Unsigned Labs public key in both Android and Rust/Linux, plus Signet NIP-46 signing helper (`tools/sign-registry`) and `packtool verify-catalog`.
- **Private local language memory** on Android: device-only preferred spellings, names, and terminology overrides respected by suggestions and autocorrect (ignored in incognito, included in local backup/restore).
- **Explicit selected-text actions** on Android: preview/diff bar for offline IndicTrans2 translation, case transforms, and 1-tap save to local language memory with explicit Replace / Insert after / Cancel controls.
- **Web Pack Studio & navigation overhaul**: monochrome 3-pane Pack Studio (`/studio`, `/studio/layout`, `/studio/themes`, `/studio/export`), `/guide`, `/browse`, `/download` hub, GitHub Releases download links, and upgraded `/try`, Chrome/Firefox extension, and Linux engine.
- **Cross-distro Linux companion & universal installer**: `unsigned-keyboard doctor`, `setup` (IBus and Fcitx5), signed registry and offline voice/translation model manager (`registry`, `models`, `translate`, `transcribe`), single-file `.run` universal installer, and `nfpm.yaml` for `.deb` / `.rpm`.
- **NIP-34 Nostr Git publishing**: `tools/publish-nip34` (kind `30617` announcement and kind `30618` repository state via Signet NIP-46 bunker).

## [1.1.0] - 2026-12-03

### Added
- Redesigned monochrome Android settings UI (light and dark modes, live layout preview, search, and Privacy Promise card).
- Typing essentials: auto-capitalization, double-space full stop, auto-space after punctuation, optional number row and hints, long-press popups, Backspace swipe/hold word delete, spacebar cursor slide, and key preview popups.
- Autocorrect (Latin and phonetic), next-word prediction, on-device learning (paused in incognito), offensive-word filtering, multilingual typing, and password-manager autofill suggestions.
- Romanized Latin input styles and word lists for Assamese, Bengali, and Hindi.
- Emoji panel with multilingual search (English, Assamese, Bengali, Hindi) and skin tones, kaomoji panel, clipboard history, text-editing panel, undo/redo, and customizable toolbar.
- Keyboard modes (split, one-handed, floating), sizing, custom monochrome/DTCG theme editor, and optional native layouts (InScript, Probhat, Jatiyo, Unijoy).
- Offline swipe (gesture) typing for Latin and phonetic styles.
- Hardware keyboard support with IME subtypes and shortcuts.
- Optional offline Whisper voice input and IndicTrans2 on-device translation packs.
- Open standard resource pack system (`pack.json` ZIPs with CLDR XML layouts, AOSP word lists, DTCG themes), local backup and restore, and opt-in pack registry browsing.

## [1.0.0] - 2025-12-13

### Added
- Initial Android release with phonetic Indian-language transliteration (Assamese, Bengali, Hindi) and English typing.
