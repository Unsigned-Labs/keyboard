#!/usr/bin/env python3
"""Build the two real optional ZIP pairs for JNI/Node/WASM/device tests, outside the repo, from the
optional packs in $UNSIGNED_PACK_SOURCES (extras/)."""
from pathlib import Path
import hashlib
import io
import json
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
from packfiles import extra_packs  # noqa: E402

output = Path(sys.argv[1]).resolve()
output.mkdir(parents=True, exist_ok=True)
assert ROOT not in output.parents, 'Keep generated verification archives outside the repository'
records = []
for style in ('jatiyo', 'unijoy'):
    entries = {}
    for kind in ('layout', 'input'):
        pack_id = f'in.unsigned.{kind}.bn.{style}'
        target = output / (pack_id + '.zip')
        subprocess.run(['cargo', 'run', '--quiet', '--manifest-path', 'crates/packtool/Cargo.toml', '--',
                        'zip', str(extra_packs() / pack_id), str(target)], cwd=ROOT, check=True)
        data = target.read_bytes()
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            manifest = json.loads(archive.read('pack.json'))
            assert manifest['id'] == pack_id
            for entry in manifest.get('files', []):
                blob = archive.read(entry['path'])
                assert len(blob) == entry['size']
                assert hashlib.sha256(blob).hexdigest() == entry['sha256']
        entries[pack_id + '.zip'] = data
    pair = output / ('qa-bangla-' + style + '.zip')
    with zipfile.ZipFile(pair, 'w', zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            info = zipfile.ZipInfo(name, date_time=(2026, 12, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
    records.append({'style': style, 'file': pair.name, 'sha256': hashlib.sha256(pair.read_bytes()).hexdigest(),
                    'entries': sorted(entries)})
(output / 'hashes.json').write_text(json.dumps(records, indent=2) + '\n')
print(json.dumps(records, indent=2))
