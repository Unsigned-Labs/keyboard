# Optional packs

These packs are deliberately outside `packs/` and its catalog. Android, Linux, CLI, web and extension default builds must not scan or bundle this directory.

Spruce and Plum are original MIT theme variants authored by Unsigned Labs from the included light-theme token structure. Each directory is a standalone standard ZIP+DTCG source pack. Build manually for future registry publication (no registry client or publishing is implemented):

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- check extras/packs
cargo run --manifest-path crates/packtool/Cargo.toml -- zip extras/packs/in.unsigned.theme.spruce spruce.zip
cargo run --manifest-path crates/packtool/Cargo.toml -- zip extras/packs/in.unsigned.theme.plum plum.zip
```

Seven optional native layout+method pairs are available: Assamese/Bangla/Hindi InScript, Bangla Probhat, original eight-column Hindi compact, modern Bangla Jatiyo and Unijoy. The first five are documented in `native-layouts.md`; `bangla-deadkeys.md` documents the two stateful Bangla adaptations and supersedes the older notes’ runtime blocker. Each derived layout includes pinned primary source, its full LGPL-2.1-or-later licence and editable CLDR XML; compact Hindi is original MIT data. Build each layout and its matching input-method with `packtool zip`, then combine the two ZIPs in an ordinary outer ZIP. None are default-loaded. Never replace a verified map/state machine with guessed keys or unlicensed data.
