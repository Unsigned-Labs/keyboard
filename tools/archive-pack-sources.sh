#!/bin/sh
# Pack the pack sources directory (default/ + extras/) into a reproducible .tar.gz for builds that
# can't see the local directory (CI). Same input, same bytes: sorted names, fixed times/owners.
# Usage: tools/archive-pack-sources.sh <pack-sources-dir> <out.tar.gz>
set -eu
[ $# -eq 2 ] || { echo "usage: $0 <pack-sources-dir> <out.tar.gz>" >&2; exit 2; }
src=$1 out=$2
[ -f "$src/default/catalog.json" ] || { echo "$src has no default/catalog.json" >&2; exit 1; }
tar --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner --mode=u+rw,go+r-w,a-s --format=gnu \
    -C "$src" -cf - default extras | gzip -n -9 > "$out"
sha256sum "$out"
