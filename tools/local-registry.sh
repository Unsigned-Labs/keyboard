#!/bin/sh
# Build and serve a local pack registry for debug builds.
#
# Usage:
#   tools/local-registry.sh [--from <registry-dir>] [--out <dir>] [--port <port>] [--no-serve]
#
# Without --from it builds the registry from $UNSIGNED_PACK_SOURCES/default and /extras with a
# release packtool. With --from it copies catalog.json and objects/ from an existing registry
# (for example a staging catalog). It then prints the debug build commands and serves the
# directory on 127.0.0.1:<port> until interrupted. A debug build made with -PregistryTestUrl
# reads this catalog.json without a signature and checks each pack's size and SHA-256 against it.
# Needs python3, and cargo when building from pack sources.
set -eu
repo=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
from= out=${XDG_CACHE_HOME:-$HOME/.cache}/unsigned-keyboard/local-registry port=8765 serve=1
while [ $# -gt 0 ]; do
    case "$1" in
        --from|--out|--port)
            [ $# -ge 2 ] || { echo "missing value for $1" >&2; exit 2; }
            case "$1" in --from) from=$2 ;; --out) out=$2 ;; --port) port=$2 ;; esac
            shift 2
            ;;
        --no-serve) serve=0; shift ;;
        *) echo "usage: $0 [--from <registry-dir>] [--out <dir>] [--port <port>] [--no-serve]" >&2; exit 2 ;;
    esac
done

mkdir -p "$out"
out=$(CDPATH= cd -- "$out" && pwd)
rm -f "$out/catalog.json.sig"

if [ -n "$from" ]; then
    [ -f "$from/catalog.json" ] && [ -d "$from/objects" ] || { echo "$from has no catalog.json and objects/" >&2; exit 1; }
    mkdir -p "$out/objects"
    cp "$from"/objects/*.zip "$out/objects/"
    cp "$from/catalog.json" "$out/catalog.json.tmp"
    mv "$out/catalog.json.tmp" "$out/catalog.json"
    echo "Copied the registry in $from"
else
    sources=${UNSIGNED_PACK_SOURCES:?set UNSIGNED_PACK_SOURCES to the pack sources directory, or pass --from <registry-dir>}
    cargo build --quiet --release --locked --manifest-path "$repo/crates/packtool/Cargo.toml"
    "$repo/crates/packtool/target/release/packtool" registry "$out" "$sources/default" "$sources/extras"
fi

cat <<EOF

Registry: $out
Build and install a debug APK that reads it (emulator or USB device):
  adb reverse tcp:$port tcp:$port
  cd $repo/apps/android
  ./gradlew -PregistryTestUrl=http://127.0.0.1:$port :app:assembleDebug
  adb install -r app/build/outputs/apk/debug/app-debug.apk
Afterwards: adb reverse --remove tcp:$port

Web app (development server only):
  cd $repo/apps/web && NEXT_PUBLIC_REGISTRY_TEST_URL=http://127.0.0.1:$port pnpm dev
Browser extension (development build only):
  cd $repo/apps/extension && NODE_ENV=development REGISTRY_TEST_URL=http://127.0.0.1:$port npm run build
EOF

[ "$serve" = 1 ] || exit 0
echo "Serving http://127.0.0.1:$port (Ctrl-C stops)"
exec python3 "$repo/tools/serve-registry.py" "$out" --port "$port"
