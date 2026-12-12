# Maintainer Runbook

Minimal reference for signing, NIP-46 bunker setup, static R2 registry publishing, multi-platform releases, NIP-34, and CI workflows.

> **Security rule**: Never put the Android release keystore, keystore passwords, or the organization Nostr `nsec` in CI or git. CI only ever receives dedicated, kind-restricted NIP-46 **client keys** and secret-less `bunker://` URLs.

---

## 1. CI Workflows & Secrets

| Workflow | Trigger | Purpose | Required GitHub Secrets |
|---|---|---|---|
| `build-android.yml` | Manual (`mode: debug\|release`) | Builds **unsigned** release APK from static R2 packs | *(none)* |
| `release-assets.yml` | GitHub Release published (`linux-v*`) or manual (`tag`) | Builds & attaches Linux `.run` / `.deb` / `.rpm` / `.tar.gz` and `SHA256SUMS-linux.txt` | *(none; uses `GITHUB_TOKEN`)* |
| `release-extension.yml` | GitHub Release published (`extension-v*`) or manual (`tag`) | Builds & attaches `extension-chrome.zip`, `extension-firefox.zip` and `SHA256SUMS-extension.txt` | *(none; uses `GITHUB_TOKEN`)* |
| `zapstore.yml` | GitHub Release published (`android-v*`) or manual (`dry_run`) | Publishes signed release APK (`keyboard-<ver>-release.apk`) to Zapstore via patched `zsp` | `ZSP_BUNKER_URL`, `ZSP_BUNKER_CLIENT_KEY` |
| `nip34.yml` | Push to `main` or manual (`action`, `dry_run`) | Publishes NIP-34 kind `30618` repo state (or `30617` announcement) to Nostr relays | `NIP34_BUNKER_URL`, `NIP34_BUNKER_CLIENT_KEY` |
| `nextjs.yml` | Push to `main` or manual | Builds WASM + Next.js static export and deploys to GitHub Pages | *(none)* |

All workflows fetch verified default packs directly from `https://registry.keyboard.unsigned.in` via `tools/fetch-pack-sources.sh` (no repository variables required unless overriding with a custom archive URL/SHA-256).

---

## 2. NIP-46 Bunker Setup (Signet or any NIP-46 Signer)

Create a **separate client key** per purpose and keep signer trust on **Always Ask** (never blanket trust, never kind `1`).

| Purpose | GitHub Secrets | Local Client Key Path | Allowed Kinds (Strict) |
|---|---|---|---|
| **Zapstore CI** (`zapstore.yml`) | `ZSP_BUNKER_URL`, `ZSP_BUNKER_CLIENT_KEY` | `~/.config/zsp/bunker-keys/<ORG_PUBKEY>.key` | `32267`, `30063`, `3063`, `24242` *(plus one-time local `30509` NIP-C1 proof)* |
| **NIP-34 CI** (`nip34.yml`) | `NIP34_BUNKER_URL`, `NIP34_BUNKER_CLIENT_KEY` | `~/.config/unsigned-nip34/bunker-keys/<ORG_PUBKEY>.key` | `30617`, `30618` |
| **Registry catalog signing** (`tools/sign-registry`) | *(local only — never in CI)* | Reuses `~/.config/zsp/bunker-keys/<ORG_PUBKEY>.key` or `--client-key` | `30078` |

### Pairing a new CI client key

1. Generate a fresh 32-byte hex client key locally (never an `nsec`):
   ```sh
   CLIENT_KEY=$(openssl rand -hex 32)
   ```
2. Create a new bunker connection URL in your NIP-46 signer (`bunker://<ORG_PUBKEY>?relay=wss%3A%2F%2F<RELAY>&secret=<ONE_TIME_SECRET>`).
3. Pair once before the single-use `secret=` expires (~60s):
   - **Zapstore**:
     ```sh
     mkdir -p ~/.config/zsp/bunker-keys && chmod 700 ~/.config/zsp ~/.config/zsp/bunker-keys
     printf '%s\n' "$CLIENT_KEY" > ~/.config/zsp/bunker-keys/<ORG_PUBKEY>.key
     chmod 600 ~/.config/zsp/bunker-keys/<ORG_PUBKEY>.key
     SIGN_WITH="bunker://<ORG_PUBKEY>?relay=...&secret=<ONE_TIME_SECRET>" zsp check zapstore.yaml
     ```
   - **NIP-34**:
     ```sh
     cd tools/publish-nip34
     SIGN_WITH="bunker://<ORG_PUBKEY>?relay=...&secret=<ONE_TIME_SECRET>" \
       NIP34_BUNKER_CLIENT_KEY="$CLIENT_KEY" \
       go run . state --repo ../.. --dry-run
     ```
4. In the signer, restrict permissions to **only the exact kinds in the table above** (auto-approve only the unattended CI kinds).
5. **Strip `&secret=...`** from the `bunker://` URL (single-use secrets cannot be replayed) and re-run the check above to confirm secret-less reconnect works.
6. Save the secret-less URL and client key in **GitHub → Settings → Secrets and variables → Actions**:
   ```sh
   gh secret set <PREFIX>_BUNKER_URL --repo Unsigned-Labs/keyboard --body "bunker://<ORG_PUBKEY>?relay=..."
   gh secret set <PREFIX>_BUNKER_CLIENT_KEY --repo Unsigned-Labs/keyboard --body "$CLIENT_KEY"
   ```
7. Verify CI connectivity with `workflow_dispatch` (`dry_run=true`).

### Rotation & known gotchas

- **Rotating a client key**: Revoke the old client pubkey in your NIP-46 signer, repeat steps 1–7, and overwrite the two GitHub Secrets.
- **Single-use secret reconnect**: Some bunkers (including Signet) return `"Not authorized"` if a client sends `connect` again after the one-time secret is consumed. `tools/sign-registry`, `tools/publish-nip34`, and the patched `zsp` build in `.github/workflows/zapstore.yml` handle this automatically by falling back to a secret-less session and verifying via `get_public_key`.
- **Zapstore APK filename rule**: `zsp` v2.1.0 ignores any APK filename containing the standalone word `unsigned`. Always name signed release APKs **`keyboard-<version>-release.apk`** (matched by `zapstore.yaml`).

---

## 3. Static Pack Registry (Cloudflare R2) & Catalog Signing

Android and Linux clients verify `/catalog.json` against `/catalog.json.sig` (Nostr kind `30078`, BIP-340 Schnorr) using the pinned organization pubkey and anti-rollback `created_at` check.

1. Build the static registry locally from `$UNSIGNED_PACK_SOURCES`:
   ```sh
   cargo run --release --manifest-path crates/packtool/Cargo.toml -- \
     registry /path/to/keyboard-registry \
     "$UNSIGNED_PACK_SOURCES/default" "$UNSIGNED_PACK_SOURCES/extras"
   ```
2. Sign `catalog.json` via NIP-46 bunker (writes `catalog.json.sig`):
   ```sh
   (cd tools/sign-registry && \
     SIGN_WITH="bunker://<ORG_PUBKEY>?relay=..." go run . /path/to/keyboard-registry/catalog.json)
   ```
3. Verify offline before uploading:
   ```sh
   cargo run --release --manifest-path crates/packtool/Cargo.toml -- \
     verify-catalog /path/to/keyboard-registry/catalog.json
   ```
4. Upload immutable `objects/*.zip` first, then `catalog.json` and `catalog.json.sig` to your R2 bucket (`<R2_BUCKET>`):
   ```sh
   cd /path/to/keyboard-registry
   export CLOUDFLARE_ACCOUNT_ID="<CLOUDFLARE_ACCOUNT_ID>"
   for f in objects/*.zip; do
     wrangler r2 object put "<R2_BUCKET>/$f" --file="./$f" --content-type=application/zip --remote
   done
   wrangler r2 object put "<R2_BUCKET>/catalog.json" --file=./catalog.json --content-type=application/json --remote
   wrangler r2 object put "<R2_BUCKET>/catalog.json.sig" --file=./catalog.json.sig --content-type=application/json --remote
   ```
5. The website and the browser extension read the registry from the browser. The extension asks for
   the registry host as a permission; the website needs a CORS rule on the bucket allowing `GET` from
   `https://keyboard.unsigned.in` (one-time, in the R2 bucket settings).

### Test a local registry on a device or emulator

To try a registry before publishing, serve it locally and build a debug APK that reads it. One
command builds the registry from the pack sources (or copies an existing one with
`--from <registry-dir>`), prints the Gradle and adb commands, and serves it on `127.0.0.1:8765`.
The debug build reads that `catalog.json` without a signature and checks each pack's size and
SHA-256; release builds always require the Unsigned Labs signature. Details are in
[registry.md](registry.md#test-a-local-registry-on-a-device-or-emulator):

```sh
UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources tools/local-registry.sh
```

The web app's development server (`NEXT_PUBLIC_REGISTRY_TEST_URL=http://127.0.0.1:8765 pnpm dev`)
and a development build of the extension (`NODE_ENV=development REGISTRY_TEST_URL=http://127.0.0.1:8765 npm run build`)
read it the same way. `pnpm build` and the release builds ignore both variables.

---

## 4. Cutting a Release (`android-vX.Y.Z` / `linux-vX.Y.Z` / `extension-vX.Y.Z`)

Android, Linux and the browser extension are versioned and released independently from the same repository using prefixed tags (`android-vX.Y.Z`, `linux-vX.Y.Z` and `extension-vX.Y.Z`). Each release carries only its own product. The website deploys on merge. Legacy lockstep tags (`v1.1.0`, `v1.2.0`) remain in git history.

### Before a release whose packs changed

CI builds the apps with the default packs on the registry, so when the pack format or the packs changed, first publish the signed registry built from the pack sources being released (section 3: build, sign, verify, upload objects then `catalog.json` + `catalog.json.sig`).

### Android release (`android-vX.Y.Z`)

1. **Bump version**: Run `tools/bump-version.sh android <ver>` (updates `versionName` and increments `versionCode` in `apps/android/app/build.gradle`), add a `## [android-vX.Y.Z]` entry in `CHANGELOG.md`, and merge to `main`.
   *(Zapstore refuses to publish if `versionCode` is not strictly greater than the previously published code.)*
2. **Build unsigned APK in CI**:
   ```sh
   gh workflow run build-android.yml --repo Unsigned-Labs/keyboard --ref main -f mode=release
   ```
   Download the workflow artifact (`unsigned-keyboard-<ver>-release-unsigned.apk` + `.sha256`) and verify with `sha256sum -c`. Note the commit the run built (`gh run view <run-id> --json headSha`): the release tags that commit, and this is the only build of the release.
3. **Sign APK locally** (keystore stays on your machine):
   ```sh
   tools/sign-release-apk.sh \
     unsigned-keyboard-<ver>-release-unsigned.apk \
     keyboard-<ver>-release.apk
   ```
   *(First-time Zapstore onboarding only: run `zsp` interactively once locally with your release keystore to publish the NIP-C1 kind `30509` certificate proof.)*
4. **Publish GitHub Release**:
   ```sh
   gh release create android-v<ver> \
     keyboard-<ver>-release.apk keyboard-<ver>-release.apk.sha256 \
     --target <headSha> --repo Unsigned-Labs/keyboard --title "Android v<ver>" --generate-notes
   ```
5. **Confirm automation**:
   - `zapstore.yml` matches `android-v*` (per `zapstore.yaml`), verifies `keyboard-<ver>-release.apk` against the C1 proof, and publishes to Zapstore via Signet.
   - `release-assets.yml` skips `android-v*` releases, and the new tag starts no build.

### Linux release (`linux-vX.Y.Z`)

1. **Bump version**: Run `tools/bump-version.sh linux <ver>` (sets `apps/linux/Cargo.toml`, the version every Linux package reads, plus `gui/Cargo.toml`, `ibus-engine-unsigned.py` and `unsigned.xml`; it stops with an error if a file has no version to set), add a `## [linux-vX.Y.Z]` entry in `CHANGELOG.md`, and merge to `main`.
2. **Publish GitHub Release**:
   ```sh
   gh release create linux-v<ver> \
     --repo Unsigned-Labs/keyboard --title "Linux v<ver>" --generate-notes
   ```
3. **Confirm automation**:
   - `release-assets.yml` checks the tag against `apps/linux/Cargo.toml`, then builds and attaches `unsigned-keyboard-linux-x86_64.run`, `.deb`, `.rpm`, `.tar.gz` and `SHA256SUMS-linux.txt`.
   - `zapstore.yml` and `release-extension.yml` skip `linux-v*` releases.

### Browser extension release (`extension-vX.Y.Z`)

1. **Bump version**: Run `tools/bump-version.sh extension <ver>` (sets `apps/extension/package.json`, its lockfile and both manifests, `src/manifest.chrome.json` and `src/manifest.firefox.json`), add a `## [extension-vX.Y.Z]` entry in `CHANGELOG.md`, and merge to `main`.
2. **Publish GitHub Release**:
   ```sh
   gh release create extension-v<ver> \
     --repo Unsigned-Labs/keyboard --title "Browser extension v<ver>" --generate-notes
   ```
3. **Confirm automation**:
   - `release-extension.yml` checks the tag against the package and manifest versions, runs the extension tests, then builds and attaches `extension-chrome.zip`, `extension-firefox.zip` and `SHA256SUMS-extension.txt`.
   - The website's browser download page links the newest `extension-v*` release.
   - `zapstore.yml` and `release-assets.yml` skip `extension-v*` releases.

---

## 5. NIP-34 Repository Announcement & State

GitHub remains the Git host. `nip34.yml` automatically publishes kind `30618` (`HEAD`, `refs/heads/main`, peeled `refs/tags/v*`, `refs/tags/android-v*`, `refs/tags/linux-v*`, `refs/tags/extension-v*`) on every push to `main` to the org's NIP-65 write relays (`wss://relay.unsigned.in`, `wss://relay.damus.io`, `wss://nos.lol`).

To publish or update the kind `30617` repository announcement (one-time, or when metadata/relays change):

```sh
cd tools/publish-nip34
SIGN_WITH="bunker://<ORG_PUBKEY>?relay=..." \
  NIP34_BUNKER_CLIENT_KEY="<CLIENT_KEY>" \
  go run . announce --repo ../..
```
