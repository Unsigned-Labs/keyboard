#!/bin/sh
# Download a pack sources archive (made by tools/archive-pack-sources.sh), check its SHA-256 and
# unpack it, for builds that can't see the local directory (CI). Prints the directory to use as
# UNSIGNED_PACK_SOURCES.
# Usage: tools/fetch-pack-sources.sh <url> <sha256> <dest-dir>
set -eu
url=${1:-} sha=${2:-} dest=${3:-}
if [ -z "$url" ] || [ -z "$sha" ] || [ -z "$dest" ]; then
    echo "No pack sources: give the URL and SHA-256 of an archive made with tools/archive-pack-sources.sh" >&2
    echo "(CI: the pack_sources_url/pack_sources_sha256 inputs or the UNSIGNED_PACK_SOURCES_URL/_SHA256" >&2
    echo "repository variables); see docs/packs.md" >&2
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
