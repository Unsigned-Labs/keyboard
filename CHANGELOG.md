# Changelog

All notable changes to Keyboard by Unsigned are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.2.0] - 2026-12-03

### Added
- **Unified offline emoji & kaomoji search** on Android (`All`, `Emoji`, and `Kaomoji` filter chips, multilingual and literal symbol matching, accessible from both Emoji and Kaomoji tabs).
- **Offline WordStyles** on Android: render typed Assamese, Bangla, Hindi, and Latin text into 8 local PNG card styles (including active theme colors) and share via `InputConnectionCompat.commitContent` and `FileProvider`.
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
- Romanized Latin input styles and word lists for Assamese, Bangla, and Hindi.
- Emoji panel with multilingual search (English, Assamese, Bangla, Hindi) and skin tones, kaomoji panel, clipboard history, text-editing panel, undo/redo, and customizable toolbar.
- Keyboard modes (split, one-handed, floating), sizing, custom monochrome/DTCG theme editor, and optional native layouts (InScript, Probhat, Jatiyo, Unijoy).
- Offline swipe (gesture) typing for Latin and phonetic styles.
- Hardware keyboard support with IME subtypes and shortcuts.
- Optional offline Whisper voice input and IndicTrans2 on-device translation packs.
- Open standard resource pack system (`pack.json` ZIPs with CLDR XML layouts, AOSP word lists, DTCG themes), local backup and restore, and opt-in pack registry browsing.

## [1.0.0] - 2025-12-13

### Added
- Initial Android release with phonetic Indian-language transliteration (Assamese, Bangla, Hindi) and English typing.
