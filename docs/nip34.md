# Publishing the Repository to Nostr (NIP-34)

Keyboard by Unsigned keeps **GitHub** (`https://github.com/Unsigned-Labs/keyboard.git`) as the Git
host (no separate grasp server) and mirrors repository discovery & `main` branch state to Nostr via
[NIP-34](https://github.com/nostr-protocol/nips/blob/master/34.md):

- **Kind `30617` (Repository Announcement)** — published once (or whenever metadata/relays change).
  Includes `d=keyboard`, clone URL, web URLs, relays, earliest unique commit
  (`97dd742491c8ad2668d7a696584153438a08658f`), and maintainers.
- **Kind `30618` (Repository State)** — published automatically on every push/merge to `main` via
  `.github/workflows/nip34.yml`. Includes `HEAD`, `refs/heads/main`, and `refs/tags/v*` commit SHAs.

Signing is performed exclusively through the Unsigned Labs **Signet NIP-46 bunker**. GitHub Actions
never holds the org `nsec` — only a dedicated NIP-46 client key scoped to kinds `30617` and `30618`.

---

## One-time setup (maintainer)

### 1. Generate a dedicated NIP-34 client key (separate from Zapstore's key)

```sh
openssl rand -hex 32
```

Save this 64-char hex string — it becomes the `NIP34_BUNKER_CLIENT_KEY` GitHub secret.

### 2. Pair the client key in Signet (grant ONLY kinds `30617` and `30618`)

1. In **Signet**, create a new bunker connection URL for the Unsigned Labs key
   (`bunker://573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e?relay=...&secret=<ONE_TIME_SECRET>`).
2. Keep trust on **Always Ask** (never blanket trust) and allow **only**:
   - `30617` — NIP-34 Repository Announcement
   - `30618` — NIP-34 Repository State
3. Test locally with `--dry-run` before the one-time secret expires:

```sh
cd tools/publish-nip34
SIGN_WITH="bunker://573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e?relay=wss%3A%2F%2Frelay.nip46.com&secret=<ONE_TIME_SECRET>" \
  NIP34_BUNKER_CLIENT_KEY="<64-char-hex-client-key>" \
  go run . state --repo ../.. --dry-run
```

4. Strip `&secret=...` from the bunker URL so only `bunker://573010eb...?relay=...` remains, and
   re-run `--dry-run` to confirm secret-less reconnect works.

### 3. Publish the one-time kind `30617` Repository Announcement

```sh
cd tools/publish-nip34
SIGN_WITH="bunker://573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e?relay=wss%3A%2F%2Frelay.nip46.com" \
  NIP34_BUNKER_CLIENT_KEY="<64-char-hex-client-key>" \
  go run . announce --repo ../..
```

*(You can test on your fork first with `--id keyboard-test --clone https://github.com/ngueng/unsigned-keyboard.git --web https://github.com/ngueng/unsigned-keyboard` and verify visibility on `https://gitworkshop.dev`.)*

### 4. Configure GitHub Actions secrets on `Unsigned-Labs/keyboard`

In **Settings → Secrets and variables → Actions → Secrets**, add:

- `NIP34_BUNKER_URL` — `bunker://573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e?relay=...` (without `&secret=...`)
- `NIP34_BUNKER_CLIENT_KEY` — the dedicated 64-char hex client key paired above

Default NIP-34 relays:
- `wss://relay.ngit.dev`
- `wss://gitnostr.com`
- `wss://relay.damus.io`
- `wss://nos.lol`
- `wss://relay.nostr.band`

Once `.github/workflows/nip34.yml` is on `main`, test it safely with:

```sh
gh workflow run nip34.yml --repo Unsigned-Labs/keyboard --ref main -f action=state -f dry_run=true
```
