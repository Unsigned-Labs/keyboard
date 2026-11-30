# Optional packs

These packs are deliberately outside `packs/` and its catalog. Android, Linux, CLI, web and extension default builds must not scan or bundle this directory.

Spruce and Plum are original MIT theme variants authored by Unsigned Labs from the included light-theme token structure. Each directory is a standalone standard ZIP+DTCG source pack. Build manually for future registry publication (no registry client or publishing is implemented):

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- check extras/packs
cargo run --manifest-path crates/packtool/Cargo.toml -- zip extras/packs/in.unsigned.theme.spruce spruce.zip
cargo run --manifest-path crates/packtool/Cargo.toml -- zip extras/packs/in.unsigned.theme.plum plum.zip
```

Optional native layouts are not included yet. Their exact mapping, modifiers/composition semantics and per-resource redistribution terms must be verified before conversion. In particular, do not use a layout name as evidence that it is an independently licensed, complete mapping, or fill unverified keys with invented data.
