# Test fixture packs

Small synthetic packs for unit tests (core, packtool, bindings). They are written by hand for
tests and are **not language data**: a few Latin keys, a five-consonant toy scheme, made-up word
lists and one-grey themes. Real packs live outside git; see [docs/packs.md](../../docs/packs.md).

After editing a payload, refresh its hashes with
`cargo run --manifest-path crates/packtool/Cargo.toml -- hash fixtures/packs/<id>`.
