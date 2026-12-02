# Android Release & Zapstore Publishing Guide

Keyboard by Unsigned builds **unsigned** release APKs in GitHub Actions, signs them locally on the
maintainer's machine (the release keystore never enters CI), and automatically publishes new GitHub
Releases to [Zapstore](https://zapstore.dev) using `zsp` and the Unsigned Labs NIP-46 bunker
(Signet).

---

## One-time setup (maintainer)

### 1. Publish the static pack registry on Cloudflare R2

Pack sources live outside git (`docs/packs.md`). Both the Android app and GitHub Actions CI
fetch verified packs directly from `https://registry.keyboard.unsigned.in` (`/catalog.json` +
`/objects/<sha256>.zip`) — no separate CI tarball or repository variables are required.

Build and upload the static registry (`docs/registry.md`):

```sh
cargo build --release --manifest-path crates/packtool/Cargo.toml
crates/packtool/target/release/packtool registry /path/to/keyboard-registry \
  "$UNSIGNED_PACK_SOURCES/default" \
  "$UNSIGNED_PACK_SOURCES/extras"
```

Upload `objects/*.zip` first, then `catalog.json` to your Cloudflare R2 bucket connected to
`registry.keyboard.unsigned.in`. (Optional: you can still override CI with `UNSIGNED_PACK_SOURCES_URL`
and `UNSIGNED_PACK_SOURCES_SHA256` if you ever want to build from a private `.tar.gz` archive.)

### 2. Create the one-time Zapstore NIP-C1 certificate proof (locally)

Install [`zsp`](https://github.com/zapstore/zsp/releases) (`v2.1.0` or later) on your machine:

```sh
brew install zapstore/tap/zsp
# or download zsp-2.1.0-linux-amd64 from https://github.com/zapstore/zsp/releases
```

Run the interactive `zsp` wizard once with your Android release keystore on your own machine to
publish the NIP-C1 proof (kind `30509`) binding your Android signing certificate to the Unsigned
Labs Nostr pubkey:

```sh
zsp
```

Do not share your keystore, keystore password, or Nostr `nsec` with CI or any agent.

### 3. Pair a dedicated NIP-46 client key for GitHub Actions in Signet

The `Publish to Zapstore` workflow holds only a dedicated NIP-46 **client key** and the bunker URL
(without the single-use `secret=`). The Unsigned Labs `nsec` never leaves Signet.

1. Generate a fresh 32-byte hex client key locally (never reuse an org `nsec`):
   ```sh
   openssl rand -hex 32
   ```
   Save this 64-character hex string — it becomes `ZSP_BUNKER_CLIENT_KEY`.

2. Create a new bunker connection URL in **Signet** for the Unsigned Labs key (copy the fresh
   `bunker://<ORG_PUBKEY>?relay=wss://...&secret=<ONE_TIME_SECRET>` link).

3. Write your client key to `zsp`'s bunker key path and pair once before the secret expires (~60s):
   ```sh
   ORG_PUBKEY="<64-hex-unsigned-labs-pubkey>"
   mkdir -p ~/.config/zsp/bunker-keys
   chmod 700 ~/.config/zsp ~/.config/zsp/bunker-keys
   printf '%s\n' "<CLIENT_KEY_HEX>" > ~/.config/zsp/bunker-keys/"${ORG_PUBKEY}".key
   chmod 600 ~/.config/zsp/bunker-keys/"${ORG_PUBKEY}".key

   # Pair and verify read-only status (approve the connect prompt in Signet):
   SIGN_WITH="bunker://${ORG_PUBKEY}?relay=wss://...&secret=<ONE_TIME_SECRET>" zsp check zapstore.yaml
   ```

4. **Grant only the exact Zapstore event kinds in Signet** (keep trust level on **Always Ask**,
   never blanket trust and never kind `1`):
   - `32267` — Software Application metadata
   - `30063` — Software Release
   - `3063` — Software Asset
   - `24242` — Blossom upload authorization (icon and screenshots)

5. Strip `&secret=...` from the bunker URL so only `bunker://<ORG_PUBKEY>?relay=wss://...` remains,
   and verify reconnect without the secret:
   ```sh
   SIGN_WITH="bunker://${ORG_PUBKEY}?relay=wss://..." zsp check zapstore.yaml
   ```

6. In `Unsigned-Labs/keyboard` → **Settings → Secrets and variables → Actions → Secrets**, add:
   - `ZSP_BUNKER_URL`: `bunker://<ORG_PUBKEY>?relay=wss://...` (with `&secret=...` removed)
   - `ZSP_BUNKER_CLIENT_KEY`: the 64-character hex client key from step 1

7. Run **Actions → Publish to Zapstore → Run workflow** with `dry_run: true` to confirm CI connects
   and `zsp check` succeeds.

---

## Releasing a new version

1. **Bump version & changelog** (already `1.1.0` / `versionCode 2` for the 1.1.0 release):
   - Update `versionCode` and `versionName` in `apps/android/app/build.gradle` for subsequent releases.
   - Add a `## [X.Y.Z] - YYYY-MM-DD` section to `CHANGELOG.md`.
   - Merge to `main`.

2. **Build the unsigned release APK in GitHub CI**:
   - Either push the tag `v1.1.0` (`git tag v1.1.0 && git push origin v1.1.0`) — which triggers
     `Build Android` automatically in `release` mode — or run **Actions → Build Android → Run workflow**
     with `mode: release`.
   - Download the workflow artifact (`unsigned-keyboard-1.1.0-release-unsigned.apk` and its `.sha256`
     file) and check the SHA-256 against the GitHub Actions job summary:
     ```sh
     sha256sum -c unsigned-keyboard-1.1.0-release-unsigned.apk.sha256
     ```

3. **Sign the APK locally** (note: `zsp` rejects filenames containing the standalone word `unsigned`, so name the signed release asset `keyboard-<version>-release.apk`):
   ```sh
   tools/sign-release-apk.sh \
     unsigned-keyboard-1.1.0-release-unsigned.apk \
     keyboard-1.1.0-release.apk
   ```
   (Pass `--keystore /path/to/release.jks --alias <alias>` or answer the prompts; passwords are read
   interactively by `apksigner`. Verify the printed certificate SHA-256 matches your Zapstore C1 proof.)

4. **Create and publish the GitHub Release**:
   ```sh
   gh release create v1.1.0 \
     keyboard-1.1.0-release.apk \
     keyboard-1.1.0-release.apk.sha256 \
     --repo Unsigned-Labs/keyboard \
     --title "v1.1.0" \
     --notes-from-tag
   ```
   Publishing a non-draft, non-prerelease GitHub Release automatically triggers **Publish to Zapstore**
   (`.github/workflows/zapstore.yml`), which fetches `keyboard-1.1.0-release.apk`, verifies its
   signature against the C1 proof, signs the NIP-82 release events via Signet, and publishes to
   `wss://relay.zapstore.dev`.

5. **Verify**:
   Check the `Publish to Zapstore` workflow summary for the published `version_name`, `version_code`,
   and release event ID, or run `zsp check zapstore.yaml` locally.
