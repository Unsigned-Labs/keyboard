# Optional packs

The optional packs live in the `extras/` directory of the pack sources (`$UNSIGNED_PACK_SOURCES`, see [packs.md](packs.md#where-packs-live)), outside `default/` and its catalog. Android, Linux, CLI, web and extension default builds never scan or bundle them.

Spruce and Plum are original MIT theme variants authored by Unsigned Labs from the included light-theme token structure. Each directory is a standalone standard ZIP+DTCG source pack. Build them by hand, for example for registry publication:

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- check "$UNSIGNED_PACK_SOURCES/extras"
cargo run --manifest-path crates/packtool/Cargo.toml -- zip "$UNSIGNED_PACK_SOURCES/extras/in.unsigned.theme.spruce" spruce.zip
cargo run --manifest-path crates/packtool/Cargo.toml -- zip "$UNSIGNED_PACK_SOURCES/extras/in.unsigned.theme.plum" plum.zip
```

Seven optional native layout+method pairs are available: Assamese/Bangla/Hindi InScript, Bangla Probhat, original eight-column Hindi compact, modern Bangla Jatiyo and Unijoy. The first five are documented in [native-layouts.md](native-layouts.md); [bangla-deadkeys.md](bangla-deadkeys.md) documents the two stateful Bangla adaptations and supersedes the older notes’ runtime blocker. Both documents are also generator inputs: `tools/build-optional-layouts.py` and `tools/build-bangla-layouts.py` copy them into each layout pack as `PROVENANCE.md` and write the packs into `$UNSIGNED_PACK_SOURCES/extras`. Each derived layout includes pinned primary source, its full LGPL-2.1-or-later licence and editable CLDR XML; compact Hindi is original MIT data. Build each layout and its matching input-method with `packtool zip`, then combine the two ZIPs in an ordinary outer ZIP. None are default-loaded. Never replace a verified map/state machine with guessed keys or unlicensed data.
