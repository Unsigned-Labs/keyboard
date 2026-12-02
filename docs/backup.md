# Local Android backup and restore

Settings → **Backup and restore** uses Android's system document picker with
`EXTRA_LOCAL_ONLY` and `CATEGORY_OPENABLE`. There is no account, network permission,
cloud client, registry access, migration, encryption, or automatic Android backup.
Keep exported documents private; another app with access can read their contents.
Hashes detect corruption, not a trusted publisher or malicious edits.

## Selection and preview

Each operation selects categories independently:

- **Preferences**: an explicit allow-list of typed keyboard settings. Internal emoji
  history/tone history and transient editor state are not included.
- **Personal words**: explicit words, scoped by language/script.
- **Learned words and pairs**: on-device vocabulary/counts, separately selectable.
- **Imported packs, themes and pack state**: exact standard pack ZIP bytes plus
  enabled/disabled and removed-bundled state. Bundled payloads come from the APK,
  never the backup. Protected default packs cannot be overridden, removed or disabled.
- **Clipboard pins**: a separate opt-in **off by default**, with a private-text warning.
  Only stored pins are included. Unpinned history is never exported; restoring pins
  replaces pins while retaining existing unpinned entries (duplicates use the pin).

Only preferences and packs are preselected. Personal/learned data and clipboard pins
require explicit selection every time. Existing password/incognito learning and
sensitive-clipboard collection exclusions are unchanged: backup reads stored data,
not the live editor, composing buffer, system clipboard, or password fields.
Incognito does not erase previously stored personal vocabulary.

Before export, preview shows selected categories, file/byte counts and imported IDs.
Before restore, the **entire** archive (including categories later deselected) is
validated, then a contents/selection dialog and replacement confirmation are shown.
Selected categories replace their corresponding current data; unselected categories
are unchanged. Missing selected entries are errors, not instructions to erase some
other category. An empty category marker can intentionally restore an empty category.
Explicit restore may replace an imported pack with an older saved version; this is
not the ordinary content-pack import/update path.

The export is retained in a fragment ViewModel across rotation while the picker is
open. If the process is killed, export must be started again; no success is reported
without writing and reading back identical bytes from the provider. A cancelled
picker applies nothing. No persistable URI permission is requested.

## Backup format v1 (not a content pack)

A content pack is the cross-platform standard described in [packs.md](packs.md):
`pack.json` plus payloads, or an outer ZIP containing pack ZIPs. A backup is a
**different container** and cannot be installed through Language resources:

```text
backup.json
preferences/_category           # empty marker for a selected category
preferences/settings.json       # JSON settings with strict original types
personal/_category
personal/en=Latn.words           # existing NFC personal-word representation
learned/_category
learned/en=Latn.learned           # existing bounded words/pairs/counts
packs/_category
packs/state.json                # unsigned-keyboard-pack-state v1
packs/org.example.theme.zip     # one standard content pack per ID
pins/_category
pins/clipboard.json              # pinned=true entries only
```

Only selected categories appear. `backup.json` contains exactly:

```json
{"format":"unsigned-keyboard-backup","version":1,"files":[
  {"path":"personal/_category","size":0,"sha256":"<lowercase sha256>"}
]}
```

The example hash is a placeholder, not a valid archive. Manifest declarations must
match every other ZIP entry exactly, with no duplicates, undeclared or missing
files. No directory entries, absolute paths, backslashes, dot components, extra
path levels, unknown categories/payload names, kinds, or format versions are accepted.
ZIP central-directory parsing, compressed-size bounds, actual expanded-size bounds,
and SHA-256 validation precede payload validation. Limits: **64 MiB archive**, **64
MiB per entry**, **128 MiB total expanded**, **512 entries including the manifest**,
and **128 imported packs** (shared-core limit). Nested standard packs retain their
own stricter container/payload limits and hash checks; the shared restore validator
also caps the **combined expanded contents of all nested packs at 128 MiB**.
Archives exceeding these
bounds are refused; nothing is partially imported.

Settings are validated against an allow-list, original JSON types, enum values and
numeric ranges (no string/number/boolean coercion). Personal/learned records must
match storage bounds, valid canonical scope filenames, NFC/script word rules,
positive bounded counts and existing pair endpoints. Pins must fit the core's
50-pin/5,000-Unicode-character limits and all declare `pinned: true`.

Android owns the envelope, preference schema, document access and private storage.
Content-pack validation and dependency/version/kind resolution stay in Rust:
`PackManager::validate_restore` clones only the bundled source set into an isolated
manager, validates every incoming pack even if disabled, validates complete required
dependencies and safe persisted state, and returns metadata. The live singleton
engine is not reset or used as a staging store. Both preview and application validate;
restoring a preview cannot bypass checks by changing selection.

## Transaction and recovery

Restoration is synchronous on Android's main thread so preference/editor callbacks
cannot interleave with application. It holds the pack repository monitor and the
shared user-data gate used by personal/learned/clipboard operations. Large archives
can temporarily make settings unresponsive; no background restore is claimed.

1. Validate the complete archive and proposed pack set before live writes.
2. Create a private `no_backup/restore-journal`: copy all affected storage roots and
   typed SharedPreferences snapshot, fsync files and directories, then durably write
   an `active` marker. Journal data is never exported or cloud-backed up.
3. Replace only selected file categories, fsync data/directories, and use the live
   SharedPreferences **Editor.commit()**, never overwrite its XML behind the cache.
4. Durably mark `committed`. Retire the complete journal by same-parent rename and
   fsync the parent **before** deleting retired files. This prevents interrupted
   cleanup from masquerading as a valid undo journal with missing old data.
5. Reload the live pack engine only after commit or successful rollback. Recreate
   settings after success so back-stack Preference widgets reload committed values,
   rather than showing stale pre-restore switches.

An exception before commit restores every saved root and preference value. Recovery
is repeatable and preserves the active journal on failure. The Application runs
recovery before any Activity, IME, or spell-check service starts. If rollback cannot
finish in a live process (for example storage remains unavailable), the process is
terminated rather than letting services consume partial data; startup retries recovery.
Only the same app process is supported (the manifest declares no remote service
processes). This is a rollback journal, not a claim that independent Android files
can be atomically renamed together.

Tests cover exact selected-data roundtrip, excluded categories, privacy selections,
malformed/path/hash/size/type refusal, shared-core dependency/kind/default protection,
mid-application failure and interrupted rollback/recovery. Device evidence belongs
under `builds/keyboard/chunk4-customization-qa/backup-restore/` outside the source
repository. Unit I/O-fault recovery tests do not claim a physical power-loss test.
