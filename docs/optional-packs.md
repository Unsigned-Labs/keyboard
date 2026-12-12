# Optional packs

Installable Indian language packs and optional packs (themes, additional native touch layouts, Wikipedia dictionaries, speech models, and translation models) are distributed through the signed [pack registry](registry.md). Optional extra packs live in the `extras/` directory of the pack sources (`$UNSIGNED_PACK_SOURCES`, see [packs.md](packs.md#where-packs-live)), outside `default/` and its catalog. Android, Linux, CLI, web and extension default builds never scan or bundle `extras/`.

Spruce and Plum are original MIT theme variants authored by Unsigned Labs from the included light-theme token structure. Each directory is a standalone standard ZIP+DTCG source pack. Build them by hand, for example for registry publication:

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- check "$UNSIGNED_PACK_SOURCES/extras"
cargo run --manifest-path crates/packtool/Cargo.toml -- zip "$UNSIGNED_PACK_SOURCES/extras/in.unsigned.theme.spruce" spruce.zip
cargo run --manifest-path crates/packtool/Cargo.toml -- zip "$UNSIGNED_PACK_SOURCES/extras/in.unsigned.theme.plum" plum.zip
```

Optional native layout+method pairs currently generated in `extras/` include Assamese, Bengali, and Hindi InScript, Bengali Probhat, original eight-column Hindi compact, and modern Bengali Jatiyo and Unijoy. The first five are documented in [native-layouts.md](native-layouts.md); [bangla-deadkeys.md](bangla-deadkeys.md) documents the two stateful Bengali adaptations and supersedes the older notes’ runtime blocker. Both documents are also generator inputs: `tools/build-optional-layouts.py` and `tools/build-bangla-layouts.py` copy them into each layout pack as `PROVENANCE.md` and write the packs into `$UNSIGNED_PACK_SOURCES/extras`. Each derived layout includes pinned primary source, its full LGPL-2.1-or-later licence and editable CLDR XML; compact Hindi is original MIT data. Build each layout and its matching input-method with `packtool zip`, then combine the two ZIPs in an ordinary outer ZIP. None are default-loaded. Never replace a verified map/state machine with guessed keys or unlicensed data.
