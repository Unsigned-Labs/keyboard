#!/usr/bin/env python3
"""Regenerate non-default touch adaptations from vendored, pinned m17n maps.

Source files and redistribution notices live in each layout pack, in the optional packs of
$UNSIGNED_PACK_SOURCES (extras/). Not a general m17n interpreter: fail on unsupported syntax
instead of inventing a mapping.
"""
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
from packfiles import default_packs, extra_packs  # noqa: E402
REVISION = 'ea13b5a7b3e5e66f98814435fedf74cc3723f247'
NS = 'https://schemas.unicode.org/cldr/49/keyboard3'
ROWS = ['1234567890-=', 'qwertyuiop[]\\', "asdfghjkl;'", 'zxcvbnm,./']
SHIFT = dict(zip('`1234567890-=qwertyuiop[]\\asdfghjkl;\'zxcvbnm,./',
                 '~!@#$%^&*()_+QWERTYUIOP{}|ASDFGHJKL:"ZXCVBNM<>?'))
TOKEN = r'"(?:[^"\\]|\\.)*"'
RULE = re.compile(r'^\s*\((?P<key>' + TOKEN + r'|\(G-(?:\\.|[^)])+\))\s+(?P<out>' + TOKEN + r'|\?(?:\\.|.))\)')


def string(value):
    # m17n quoted strings in these four source files only escape quotes and slash.
    assert value.startswith('"') and value.endswith('"')
    value = value[1:-1]
    return re.sub(r'\\([\\"])', r'\1', value)


def read_map(source):
    result = {}
    for line in source.splitlines():
        if not line.lstrip().startswith('('):
            continue
        match = RULE.match(line)
        if match is None:
            # map/state wrappers and keypad entries don't define touch positions.
            if re.match(r'\s*\(\s*"', line):
                raise ValueError(f'Unsupported mapping: {line}')
            continue
        key, value = match['key'], match['out']
        if key.startswith('"'):
            key = string(key)
        else:
            key = 'G-' + key[3:-1].replace('\\', '')
        if key in result:
            raise ValueError(f'Duplicate source key: {key}')
        result[key] = string(value) if value.startswith('"') else value[1:].removeprefix('\\')
    return result


def write_json(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')


def files(directory):
    return [{'path': p.name, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest(), 'size': p.stat().st_size}
            for p in sorted(directory.iterdir()) if p.is_file() and p.name != 'pack.json']


def generate(tag, style, display):
    suffix = f'{tag}.{style}'
    directory = extra_packs() / f'in.unsigned.layout.{suffix}'
    (directory / 'PROVENANCE.md').write_bytes((ROOT / 'docs/native-layouts.md').read_bytes())
    mapping = read_map((directory / 'source.mim').read_text())
    special = mapping.pop('dd', None)
    if special is not None:
        assert (tag, style, special) == ('hi', 'inscript', '्‌')
    assert all(len(k) == 1 or k.startswith('G-') for k in mapping)
    root = ET.Element('keyboard3', xmlns=NS, locale=tag, conformsTo='49')
    root.append(ET.Comment(' Touch adaptation by Unsigned Labs, 2026-11-30; LGPL-2.1-or-later. See source.mim, COPYING and PROVENANCE.md. '))
    ET.SubElement(root, 'info', name=display)
    displays = ET.SubElement(root, 'displays')
    keys = ET.SubElement(root, 'keys')
    layers = ET.SubElement(root, 'layers', formId='touch')

    def key(key_id, **attrs):
        ET.SubElement(keys, 'key', id=key_id, **attrs)
        return key_id

    def switch(key_id, target, label):
        key(key_id, layerId=target)
        ET.SubElement(displays, 'display', keyId=key_id, display=label)
        return key_id

    # Keep base/shift physical rows; expose explicit AltGr outputs on a separate
    # touch page. Unmapped AltGr positions retain base output, as m17n falls back.
    controls = [switch('shift-on', 'shift', '⇧'), switch('base-page', 'base', 'ABC'),
                switch('alt-page', 'altgr', 'AltGr'), key('symbols', gap='true'),
                key('globe', gap='true'), key('space', output=' ', width='3'),
                key('grave', output=mapping.get('`', '`')),
                key('tilde', output=mapping.get('~', '~')),
                key('delete', gap='true'), key('enter', gap='true')]
    if special:
        key('virama-zwnj', output=special)
    used = {'`', '~', 'dd'}
    for layer_id in ('base', 'shift', 'altgr'):
        layer = ET.SubElement(layers, 'layer', id=layer_id, **({'modifiers': 'shift'} if layer_id == 'shift' else {}))
        for row_index, row in enumerate(ROWS):
            ids = []
            for column, char in enumerate(row):
                lookup = SHIFT[char] if layer_id == 'shift' else ('G-' + char if layer_id == 'altgr' else char)
                used.add(lookup)
                output = mapping.get(lookup, mapping.get(char, char) if layer_id == 'altgr' else lookup)
                key_id = f'{layer_id}-{row_index}-{column}'
                attrs = {'output': output}
                if special and lookup == 'd':
                    attrs['longPressKeyIds'] = 'virama-zwnj'
                # AltGr+shift outputs stay on long press of the corresponding
                # AltGr key; the same exact source code points are preserved.
                shifted_alt = 'G-' + SHIFT[char]
                if layer_id == 'altgr' and shifted_alt in mapping:
                    used.add(shifted_alt)
                    alternate = key(f'alt-shift-{row_index}-{column}', output=mapping[shifted_alt])
                    attrs['longPressKeyIds'] = alternate
                key(key_id, **attrs)
                if len(output) == 1 and __import__('unicodedata').category(output).startswith('M'):
                    ET.SubElement(displays, 'display', keyId=key_id, display='◌' + output)
                ids.append(key_id)
            ET.SubElement(layer, 'row', keys=' '.join(ids))
        ET.SubElement(layer, 'row', keys=' '.join(controls))
    assert not (set(mapping) - used), f'Unrepresented mappings: {set(mapping) - used}'
    ET.indent(root, space='  ')
    ET.ElementTree(root).write(directory / 'layout.xml', encoding='utf-8', xml_declaration=True)
    with (directory / 'layout.xml').open('a') as stream:
        stream.write('\n')
    frame = {k: {'action': a, 'label': label} for k, a, label in [
        ('delete', 'delete', '⌫'), ('enter', 'enter', '↵'),
        ('globe', 'next_input_method', '🌐'), ('symbols', 'symbols', '?123')]}
    write_json(directory / 'pack.json', {
        'format_version': 2, 'id': f'in.unsigned.layout.{suffix}', 'kind': 'keyboard_layout',
        'version': '1.0.0', 'name': display, 'language': tag,
        'script': 'Deva' if tag == 'hi' else 'Beng', 'license': 'LGPL-2.1-or-later',
        'attribution': f'm17n-db {REVISION}; original copyright and LGPL notice in source.mim; touch adaptation by Unsigned Labs. See COPYING and PROVENANCE.md.',
        'engine': {'abi': 1}, 'files': files(directory),
        'layout': {'input': 'direct', 'role': 'letters', 'frame': frame}})
    method = extra_packs() / f'in.unsigned.input.{suffix}'
    method.mkdir(exist_ok=True)
    write_json(method / 'pack.json', {
        'format_version': 2, 'id': f'in.unsigned.input.{suffix}', 'kind': 'input_method',
        'version': '1.0.0', 'name': display, 'language': tag,
        'script': 'Deva' if tag == 'hi' else 'Beng', 'license': 'MIT', 'attribution': 'Unsigned Labs; layout data has its own LGPL-2.1-or-later licence.',
        'engine': {'abi': 1}, 'requires': [{'id': f'in.unsigned.layout.{suffix}', 'version': '^1.0.0'}],
        'input_method': {'name': display, 'short_label': tag.upper(), 'layout': f'in.unsigned.layout.{suffix}', 'full_stop': '।'}})


def generate_compact():
    """Original 8-column varnamala arrangement, not a claimed standard."""
    source = default_packs() / 'in.unsigned.layout.hi.native/layout.xml'
    root = ET.parse(source).getroot()
    ns = {'k': NS}
    ET.register_namespace('', NS)
    root.find('k:info', ns).set('name', 'Hindi compact (Unsigned 8-column)')
    displays = root.find('k:displays', ns)
    keys = root.find('k:keys', ns)
    # Reuse the existing original MIT outputs/composition. Only arrangement and
    # page controls change; no external keyboard's mappings are copied.
    for name, target, label in [('compact-vowels', 'vowels', 'अआ'), ('compact-base', 'base', 'कख')]:
        ET.SubElement(keys, '{' + NS + '}key', id=name, layerId=target)
        ET.SubElement(displays, '{' + NS + '}display', keyId=name, display=label)
    layers = root.find('k:layers', ns)
    layers.clear()
    layers.set('formId', 'touch')
    controls = 'globe u94d space u964 delete enter'
    arrangements = {
        'base': [list('कखगघङचछज'), list('झञटठडढणत'), list('थदधनपफबभ'), list('मयरलवशषस'), ['compact-vowels'] + controls.split()],
        'vowels': ['अ आ-2 इ-2 ई-2 उ-2 ऊ-2 ऋ-2 ए-2'.split(),
                   'ऐ-2 ओ-2 औ-2 ऍ-2 ऑ-2 ह ऽ u20b9'.split(),
                   'u901 u902 u903 u93c u93e u93f u940 u941'.split(),
                   'u942 u943 u947 u948 u94b u94c u945 u949'.split(),
                   ['compact-base'] + controls.split()]}
    for name, rows in arrangements.items():
        layer = ET.SubElement(layers, '{' + NS + '}layer', id=name)
        for row in rows:
            ET.SubElement(layer, '{' + NS + '}row', keys=' '.join(row))
    directory = extra_packs() / 'in.unsigned.layout.hi.compact'
    directory.mkdir(exist_ok=True)
    ET.indent(root, space='  ')
    ET.ElementTree(root).write(directory / 'layout.xml', encoding='utf-8', xml_declaration=True)
    with (directory / 'layout.xml').open('a') as stream:
        stream.write('\n')
    provenance = directory / 'PROVENANCE.md'
    provenance.write_text('''# Hindi compact (Unsigned 8-column)\n\nOriginal Unsigned Labs MIT touch arrangement, not InScript, a desktop layout,\nor a claimed national standard. Outputs, long presses and consonant-vowel\ncomposition reuse this repository's original MIT Hindi varnamala pack.\n\nBase rows (left to right):\n\n- क ख ग घ ङ च छ ज\n- झ ञ ट ठ ड ढ ण त\n- थ द ध न प फ ब भ\n- म य र ल व श ष स\n\nVowels/signs page:\n\n- अ आ इ ई उ ऊ ऋ ए\n- ऐ ओ औ ऍ ऑ ह ऽ ₹\n- ँ ं ः ़ ा ि ी ु\n- ू ृ े ै ो ौ ॅ ॉ\n\nEach page ends with its opposite-page key, globe, explicit virama, Space,\ndanda (long-press punctuation), Delete, Enter. Independent vowel keys emit\nthe corresponding vowel sign immediately after a consonant, as in the\noriginal pack; long-press exposes explicit signs. The system symbols page\nprovides digits and punctuation. No Shift layer and no hidden desktop\ndead-key rules. Eight character columns instead of ten trades page switching\nfor larger targets. No unlicensed third-party arrangement was used.\n\nRegenerate with tools/build-optional-layouts.py.\n''')
    manifest = json.loads((default_packs() / 'in.unsigned.layout.hi.native/pack.json').read_text())
    manifest.update(id='in.unsigned.layout.hi.compact', name='Hindi compact (Unsigned 8-column)', files=files(directory))
    write_json(directory / 'pack.json', manifest)
    method = extra_packs() / 'in.unsigned.input.hi.compact'
    method.mkdir(exist_ok=True)
    write_json(method / 'pack.json', {
        'format_version': 2, 'id': 'in.unsigned.input.hi.compact', 'kind': 'input_method',
        'version': '1.0.0', 'name': manifest['name'], 'language': 'hi', 'script': 'Deva',
        'license': 'MIT', 'attribution': 'Unsigned Labs', 'engine': {'abi': 1},
        'requires': [{'id': manifest['id'], 'version': '^1.0.0'}],
        'input_method': {'name': manifest['name'], 'short_label': 'HI', 'layout': manifest['id'], 'full_stop': '।'}})


if __name__ == '__main__':
    generate_compact()
    for args in [('as', 'inscript', 'Assamese InScript (m17n touch)'),
                 ('bn', 'inscript', 'Bangla InScript (m17n touch)'),
                 ('hi', 'inscript', 'Hindi InScript (m17n touch)'),
                 ('bn', 'probhat', 'Bangla Probhat (m17n touch)')]:
        generate(*args)
