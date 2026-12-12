# Static pack registry (Cloudflare R2)

The pack registry is **purely static files** hosted at `https://registry.keyboard.unsigned.in`
(Cloudflare R2 or any static HTTPS host — no backend server required). It distributes installable
Indian language packs (layouts, phonetic schemes, dictionaries, and input methods), optional themes
and layouts, speech models (`speech_to_text`, [voice.md](voice.md)), and translation models
(`translation`, [translate.md](translate.md)). On Android, the APK includes English out of the box
and users select and install Indian language packs from this registry during onboarding or in
Settings. `catalog.json` is signed via Nostr kind `30078` (BIP-340 Schnorr) and verified on-device
(see [Signed Catalog](#signed-catalog-catalogjsonsig)); pack payloads are checked against size and
SHA-256.

## Architecture

```
standard pack directories / ZIPs ($UNSIGNED_PACK_SOURCES/default + extras)
       │ Rust packtool registry: full shared parser + dependency resolver
       ▼
catalog.json ──────────────── immutable objects/<sha256>.zip
       │ atomic rename                     │
       └────── Cloudflare R2 (static) ─────┘
                          │ GET-only, explicit user request
                 Android Settings transport
                          │ local SemVer update comparison
                          │ bounded / size+hash checked group
                 existing Rust import planner
                          │ durable undo journal
                   existing private pack store
```

### Static file contract (GET-only)

| Path | Content | Recommended `Cache-Control` |
|---|---|---|
| `GET /catalog.json` | `{"schema_version": 1, "packs": [...]}` (max 4 MiB, 1–512 entries) | `public, max-age=60, must-revalidate` (or `no-cache`) |
| `GET /objects/<sha256>.zip` | Immutable verified standard pack ZIP | `public, max-age=31536000, immutable` |

Android fetches `/catalog.json`, compares installed pack versions **locally on-device** using
SemVer 2.0.0 precedence (installed pack lists are never uploaded), resolves pinned dependency
closures locally, and downloads each needed pack from `/objects/<sha256>.zip` with strict size
and SHA-256 verification.

### Publishing to Cloudflare R2 (maintainer)

1. Build the validated static output locally:
   ```sh
   cargo build --release --manifest-path crates/packtool/Cargo.toml
   crates/packtool/target/release/packtool registry /tmp/keyboard-registry \
     "$UNSIGNED_PACK_SOURCES/default" \
     "$UNSIGNED_PACK_SOURCES/extras"
   ```
2. Upload immutable objects **first**, then `catalog.json` **last** (so readers never see an index
   pointing to an unuploaded object, and keep old `objects/*.zip` for in-flight installs):
   ```sh
   # Example with rclone (configure an R2 remote named `r2` pointing at your bucket):
   rclone copy /tmp/keyboard-registry/objects r2:unsigned-keyboard-registry/objects \
     --header-upload "Cache-Control: public, max-age=31536000, immutable"
   rclone copyto /tmp/keyboard-registry/catalog.json r2:unsigned-keyboard-registry/catalog.json \
     --header-upload "Cache-Control: public, max-age=60, must-revalidate"
   ```
3. Attach custom domain `registry.keyboard.unsigned.in` to the public R2 bucket in Cloudflare.
   GitHub Actions CI (`build-android.yml` and `nextjs.yml`) also fetches default packs directly
   from this static registry via `tools/fetch-packs-from-registry.py` (using `tools/default-packs.json`),
   so no separate CI tarball is needed.

For local loopback QA without FastAPI, serve the output directory with any static HTTP server:
```sh
python3 -m http.server 8765 --bind 127.0.0.1 --directory /tmp/keyboard-registry
```

The reproducible publishing-*preparation* command takes a pack directory, ZIP or parent
directory of packs as each source. It accepts 1–512 versions / 256 MiB of source ZIPs; duplicate `(id, version)` pairs
are errors. SemVer ordering is numeric. It validates every payload with the existing standard
pack loader, resolves compatible required/available optional dependencies with the shared
SemVer matcher, checks each selected closure through the core resolver, and refuses cycles,
conflicting version selections, missing requirements, unsafe names/symlinks, unknown kinds,
bad hashes and malformed contents. It does not re-hash invalid input to make it valid.

The index contains id, version, name, kind, languages, original dependency ranges, a pinned
`install` closure, ZIP size/SHA-256, SPDX licence and original attribution. Clients build their
pickers from these optional fields, each omitted when the manifest has none:

| field | from the manifest | example |
|---|---|---|
| `description` | `description` | `"Type how it sounds in English letters. You get Hindi script."` |
| `script` | `script` (ISO 15924) | `"Deva"` |
| `input_method` | input-method packs: `layout`, `transliteration`, `dictionary`, `secondary_dictionaries`, `example` | `{"layout": "in.unsigned.layout.qwerty", "transliteration": "in.unsigned.transliteration.hi", "dictionary": "in.unsigned.dictionary.hi", "example": {"input": "namaste", "output": "नमस्ते"}}` |
| `dictionary` | word lists that extend another: `{"extends": <id>}` | `{"extends": "in.unsigned.dictionary.hi.latin"}` |

A typing style's word lists, scheme and layout are therefore named in the catalog itself, and an
add-on word list says which list it adds to. `schema_version` is 1. Source licences
are not replaced by the app's MIT licence. The pack sources' `default/` supplies bundled inventory;
`extras/` supplies non-default optional themes/native layouts (including their redistribution notices).
Adding them to this catalog does **not** add them to any default platform assets.

Objects are written/fsynced first, under immutable content-hash names. Only after validation
and all writes succeed is `catalog.json` atomically renamed/fsynced in the same filesystem.
Readers see the old or new index, never a half index; old objects are deliberately retained so
an in-flight older version remains downloadable. There is no automatic garbage collection.
A `.build-lock` serializes builders. If a builder is killed, inspect running processes before
manually removing its stale lock; old index remains usable. Temporary files/orphan objects
may remain after hard interruption; do not delete referenced objects. Keep source and catalog
roots operator-controlled; the server is a reader, not an untrusted-file submission service.

## Run locally (repository root)

```sh
python3 -m venv .venv-registry
.venv-registry/bin/python -m pip install -r registry/requirements.txt
cargo build --locked --manifest-path crates/packtool/Cargo.toml
crates/packtool/target/debug/packtool registry /tmp/keyboard-registry "$UNSIGNED_PACK_SOURCES/default" "$UNSIGNED_PACK_SOURCES/extras"
.venv-registry/bin/python registry/server.py --catalog /tmp/keyboard-registry --port 8765
```

Use a durable local output directory for retained artifacts. No credentials or provider key
is needed. By default the server binds loopback. Catalog replacement is visible on the next
request, without server restart. A missing/corrupt index or object fails cleanly with 503.
The server never writes to catalog storage, including during POST update checks. Run it as a
read-only/unprivileged user in a final deployment; production TLS/hosting is not configured here.
Access logging is off; no request history/analytics store or outbound network calls are added.
Normal HTTP connection information is inherently visible to a host, not cryptographic privacy.

```sh
curl http://127.0.0.1:8765/v1/packs
curl 'http://127.0.0.1:8765/v1/packs?q=plum&kind=theme'
curl http://127.0.0.1:8765/v1/packs/in.unsigned.theme.plum
curl 'http://127.0.0.1:8765/v1/updates/in.unsigned.theme.plum?version=1.0.0'
curl -H 'Content-Type: application/json' -d '{"resources":[{"id":"in.unsigned.theme.plum","version":"1.0.0"},{"id":"org.example.unknown","version":"1.0.0"}]}' http://127.0.0.1:8765/v1/updates
```

To try a local registry in the Android app, use `tools/local-registry.sh`
([Test a local registry on a device or emulator](#test-a-local-registry-on-a-device-or-emulator)):
it builds and serves the static catalog the app reads.

## HTTP contract

Interactive OpenAPI is at `/docs`, machine-readable schema at `/openapi.json` (generated from
FastAPI/Pydantic models; no separate hand-maintained schema). API version prefix is `/v1`;
standard pack format remains version 2. Only JSON metadata and standard ZIPs are served.

| Method/path | Contract |
|---|---|
| GET `/v1/packs` | Latest stable version per ID, sorted by ID. Optional `q` (name/ID/language substring), `kind`, `language`, `offset`, `limit`. Response `{packs,total,offset,limit}`. `limit` 1–128 (default 100), max 512 entries. |
| GET `/v1/packs/{id}` | Full metadata; latest stable unless exact `?version=1.2.3` requested. Explicit versions may be prereleases. |
| GET `/v1/packs/{id}/{version}/download` | Exact ZIP bytes, application/zip, content length, quoted SHA-256 ETag and safe attachment filename. Hash/size verified before response. |
| GET `/v1/updates/{id}?version=1.2.3` | One update result; omit installed version for availability. |
| POST `/v1/updates` | Read-only batch: `{"resources":[{"id":"…","version":"1.2.3"}]}`; 1–128 items, 64 KiB body max. No other client data accepted. Preserves request order, including repeated IDs. |

Update result: `{id,installed_version,status,pack}`. Status is `available` (no installed version),
`update_available`, `current` (same SemVer precedence), `newer_installed`, or `not_found` (pack
null). Unknown IDs are per-item results, so mixed batches do not fail wholesale. "Current"
is a version check, not a claim of matching bytes or authenticated origin. Build metadata
follows SemVer precedence. Latest stable excludes prereleases; exact detail/download can
serve them. Clients use the pinned `install` references for compatible dependency versions,
then still validate the proposed set through Rust against actual installed state. Conflict
resolution is deliberately conservative: unsatisfiable/conflicting closures are refused,
not silently downgraded or enabled. Absent optional dependencies may remain absent.

200: successful call (including an unknown-ID update result); 404: unknown detail/version;
405: unsupported method; 413: oversized batch body; 422: malformed/out-of-bounds query/body;
503: unavailable/malformed catalog or missing/corrupt ZIP. Standard FastAPI validation errors
use `detail`; clients must handle non-200 responses without trying to import them. Downloads
are at most 32 MiB (`speech_to_text` packs 192 MiB; they are hash-verified and streamed, not read into memory), index at most 4 MiB. No POST mutates server state; PUT/DELETE have no route.

## Android opt-in and QA origin

Settings → Language resources → Pack registry. Access is **off** on a new install and is not
restored from a backup. Entering settings, starting the IME, or opting in does not fetch data.
Tap Browse or Check updates explicitly. Catalog search is local after Browse; typed words,
learned data, clipboard, device IDs and search text are never uploaded. Updates send only
resource IDs and versions. Details show licences/attribution/dependency ranges. A second
confirmation lists the exact downloaded closure, versions, sizes and licences and warns about
replacement. Enable/disable and protected-base policies remain in the existing pack UI/core.
Removal uses the same core dependency rules. Removed bundled packs are restored in Language
resources; downloading unchanged bytes is not a restore operation.

The core decides from the catalog, as it does for Linux, the web app and the extension: the
`Catalog` in `crates/resource-format` (through the JNI binding) picks the newest stable version,
the install closure, the updates and how a language's packs are offered. The app splits the
planned downloads into bundles of at most 32 MiB, streams model packs to their own storage and
restores a removed bundled pack offline when the plan names its installed version.

HTTP is **developer-only** and loopback-only. A Gradle property embeds the test origin only
in the debug build. Release ignores it and uses the HTTPS default. No Intent, runtime
preference or production cleartext bypass exists. The debug network-security exception
allows only `localhost`/`127.0.0.1`.

For the approved Android VM, use its ordinary Android socket startup and ADB port 5041,
then forward device loopback to the local server (no DNS, VPS, public bind or deployment):

```sh
adb -P 5041 -s 192.168.240.112:5555 reverse tcp:8765 tcp:8765
cd apps/android
./gradlew -PregistryTestUrl=http://127.0.0.1:8765 :app:assembleDebug
```

That debug build reads the local registry's `catalog.json` without a signature (see
[Test a local registry on a device or emulator](#test-a-local-registry-on-a-device-or-emulator)).
The UI shows the actual origin. Use a disposable QA user, verify installed APK SHA-256 and
selected IME, and restore prior APK/settings/user0 and remove the reverse mapping after QA.
Do not contact the eventual public host to pretend local QA is a deployed service.

The settings transport has connect/read timeouts, disallows redirects/credentials, checks
consent before each request and stream read, bounds metadata/ZIP/group sizes, and verifies
size and SHA-256 before calling the existing loader. Progress/cancel/retry are foreground
settings actions. Cancel, opt-out or leaving the page stops the active connection; nothing
is scheduled in the background. All files are downloaded before a single group plan is
validated. Failed downloads/validation never write live packs. Group disk writes use the
existing durable undo journal; startup recovers an interrupted install before services load.
If rollback fails the app fails closed and requires recovery rather than consuming partial
state. No physical power-loss guarantee has been device-tested. Large local install commits
are synchronous and can briefly block settings, like existing backup restores.

Web/Linux share pack validation, catalog preparation and contract/build compatibility only;
download-management UI remains deferred to chunk12. No HTTP client is injected into the
shared engine or IME service.

## Tests

```sh
cargo test --manifest-path crates/packtool/Cargo.toml
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest tools.test_registry_catalog -v
PYTHONDONTWRITEBYTECODE=1 .venv-registry/bin/python -m unittest discover -s registry -v
cd apps/android && ./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:lintDebug
```

The catalog integration suite runs the actual Rust binary, standard source packs, malformed
payloads, missing dependencies, duplicates, SemVer ordering, symlink refusal and SIGSTOP/kill
before atomic catalog replacement. Server tests exercise HTTP routing/OpenAPI and read-only
mixed updates. Android transport tests use real loopback sockets, not mocked client methods.
Device evidence and remaining limitations are recorded separately under
`builds/keyboard/chunk5-registry-qa/`; unit/build tests alone are not real-touch verification.

## Signed Catalog (`catalog.json.sig`)

Every published `catalog.json` is accompanied by `catalog.json.sig`: a Nostr kind `30078`
(NIP-78 application-specific data) event signed via BIP-340 Schnorr by the pinned Unsigned Labs
public key (`573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e`,
`npub12ucpp6c0g070cffu9z2c9rfsha5nnvzk8p8ze3ny3aqqj6k2aa8q0c52sm`).

- Tags: `["d", "unsigned-keyboard-registry-catalog"]`, `["x", "<sha256-of-catalog.json>"]`, `["v", "1"]`
- Content: `{"catalog_sha256":"<sha256>","schema_version":1,"packs":<count>}`
- Clients (Android `CatalogSignature` & Rust `unsigned_resource_format::registry_sig`) verify the
  pinned pubkey, NIP-01 event id, BIP-340 Schnorr signature, exact `catalog.json` SHA-256, and
  monotonic `created_at` anti-rollback timestamp before accepting any catalog pack metadata.

To sign `catalog.json` via your NIP-46 bunker and verify it before uploading to R2 (see
[maintainer.md](maintainer.md#3-static-pack-registry-cloudflare-r2--catalog-signing)):

```sh
(cd tools/sign-registry && \
  SIGN_WITH="bunker://<ORG_PUBKEY>?relay=wss%3A%2F%2F<RELAY>" \
  go run . /path/to/keyboard-registry/catalog.json)

cargo run --manifest-path crates/packtool/Cargo.toml -- \
  verify-catalog /path/to/keyboard-registry/catalog.json
```

Then upload both `catalog.json` and `catalog.json.sig` to your R2 bucket.

## Test a local registry on a device or emulator

A debug build made with `-PregistryTestUrl=<origin>` reads that local registry: it fetches
`/catalog.json` and the pack ZIPs, never `/catalog.json.sig`, and does no signature or
anti-rollback check. Each pack ZIP is still checked against the size and SHA-256 in the catalog
before it is installed. Onboarding shows `Local test registry <origin> · not verified (debug
build)` and the Pack registry page shows `Local test registry: catalog not verified (debug
build)`. Release builds always read `https://registry.keyboard.unsigned.in` and require the
Unsigned Labs signature: `REGISTRY_TEST_URL` is set only in the debug build type and read only
when `BuildConfig.DEBUG` is true (`registry/RegistrySource.kt`; `:app:testReleaseUnitTest` checks
the release `BuildConfig`).

`tools/local-registry.sh` builds the registry with a release `packtool` from
`$UNSIGNED_PACK_SOURCES/default` and `/extras` into `~/.cache/unsigned-keyboard/local-registry`
(`--out <dir>` to change), or copies `catalog.json` and `objects/` from `--from <registry-dir>`.
It prints the build and install commands and serves the directory on `127.0.0.1:8765`
(`--port <port>`; `--no-serve` stops after building). It needs python3, and cargo when building
from pack sources.

```sh
UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources tools/local-registry.sh
tools/local-registry.sh --from /path/to/keyboard-registry   # an already built registry
```

In a second terminal, with the emulator or USB device connected:

```sh
adb reverse tcp:8765 tcp:8765
cd apps/android
./gradlew -PregistryTestUrl=http://127.0.0.1:8765 :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Then use onboarding or Settings → Language resources → Pack registry. Afterwards: stop the
server, run `adb reverse --remove tcp:8765`, and rebuild the debug APK without the property.
