# Bundled packs

Every pack the apps ship, one directory per pack id: `pack.json` plus its payload files in their
upstream formats. See [docs/packs.md](../docs/packs.md) for the format.

- `catalog.json`: which packs every install keeps (unremovable) and, per platform, the default
  input method and the kinds it doesn't bundle.
- `cargo run --manifest-path crates/packtool/Cargo.toml -- build packs <out> --platform <name>`
  zips them and writes `index.json`; every app build runs it.
- `packtool check packs` reads every pack (hashes, manifest, payload) and checks requirements;
  `packtool hash packs/<id>` updates `pack.json` after a payload file changed.
- Word lists: `tools/build-dictionary.py <tag> <wikipedia dump .xml.bz2>`,
  `tools/build-english-dictionary.py <extracted SCOWL>`; emoji: `tools/build-emoji-data.py`.
