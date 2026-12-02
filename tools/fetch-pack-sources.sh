#!/bin/sh
# Prepare UNSIGNED_PACK_SOURCES for builds that can't see a local pack-sources directory (CI).
#
# By default, fetches and SHA-256-verifies the default packs directly from the static pack
# registry (https://registry.keyboard.unsigned.in, or $UNSIGNED_REGISTRY_URL) using
# tools/fetch-packs-from-registry.py.
#
# If an explicit archive URL and SHA-256 are provided (from tools/archive-pack-sources.sh),
# downloads, verifies, and unpacks that archive instead.
#
# Usage:
#   tools/fetch-pack-sources.sh "" "" <dest-dir>                # fetch from static registry
#   tools/fetch-pack-sources.sh <url> <sha256> <dest-dir>       # fetch explicit .tar.gz archive
set -eu
url=${1:-} sha=${2:-} dest=${3:-}
[ -n "$dest" ] || { echo "usage: $0 [<url> <sha256>] <dest-dir>" >&2; exit 2; }
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

if [ -z "$url" ] && [ -z "$sha" ]; then
    exec python3 "$script_dir/fetch-packs-from-registry.py" "$dest"
fi

if [ -z "$url" ] || [ -z "$sha" ]; then
    echo "Provide both pack_sources_url and pack_sources_sha256, or leave both blank to fetch from the registry." >&2
    exit 1
fi

mkdir -p "$dest"
archive="$dest.tar.gz"
curl -fsSL --retry 3 -o "$archive" "$url"
echo "$sha  $archive" | sha256sum -c - >&2
tar -xzf "$archive" -C "$dest" --no-same-owner --no-same-permissions
rm "$archive"
[ -f "$dest/default/catalog.json" ] || { echo "$url has no default/catalog.json" >&2; exit 1; }
cd "$dest" && pwd
