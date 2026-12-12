#!/usr/bin/env python3
"""Reproduce optional Jatiyo/Unijoy touch packs from their vendored m17n sources.

Finite m17n init/virama state maps become standard CLDR literal/marker transforms.
Reject any source syntax/state transition that this conversion does not represent.
"""
import importlib.util
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('optional', ROOT / 'tools/build-optional-layouts.py')
optional = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(optional)
ROWS, SHIFT, NS = optional.ROWS, optional.SHIFT, optional.NS
TOKEN = re.compile(r';[^\n]*|"(?:[^"\\]|\\.)*"|(?:\\.|[^\s();"\\])+|[()]')
MARKER = r'\m{dead}'


def sexps(source):
    tokens = [m.group() for m in TOKEN.finditer(source) if not m.group().startswith(';')]
    stack, result = [], []
    for token in tokens:
        if token == '(':
            child = []
            (stack[-1] if stack else result).append(child)
            stack.append(child)
        elif token == ')':
            if not stack:
                raise ValueError('Unbalanced source')
            stack.pop()
        else:
            if not stack:
                raise ValueError('Unexpected source token')
            stack[-1].append(token)
    if stack:
        raise ValueError('Unclosed source')
    return result


def mapping(source):
    forms = sexps(source)
    assert [f[0] for f in forms] == ['input-method', 'description', 'title', 'map', 'state']
    maps = next(f for f in forms if f[0] == 'map')
    state = next(f for f in forms if f[0] == 'state')
    assert state == ['state', ['init', ['livekey'], ['deadkey', ['shift', 'virama']]],
                     ['virama', ['independent', ['shift', 'init']], ['nil', ['shift', 'init']]]], state
    assert [f[0] for f in maps[1:]] == ['livekey', 'deadkey', 'independent']
    live, dead, independent = {}, {}, {}
    for name, destination in [('livekey', live), ('deadkey', dead), ('independent', independent)]:
        for entry in next(m for m in maps[1:] if m[0] == name)[1:]:
            key = entry[0]
            if isinstance(key, list):
                assert name == 'livekey' and len(key) == 1
                symbol = key[0]
                prefix = next((p for p in ('C-A-', 'G-', 'A-') if symbol.startswith(p)), None)
                assert prefix is not None, symbol
                key = 'G-' + re.sub(r'\\(.)', r'\1', symbol[len(prefix):])
            else:
                key = optional.string(key)
            assert len(key) == 1 or (key.startswith('G-') and len(key) == 3), key
            if name == 'independent':
                assert len(entry) == 3 and entry[1] == ['delete', '@-'], entry
            else:
                assert len(entry) == 2, entry
            value = optional.string(entry[-1])
            if key in destination:
                # Jatiyo explicitly aliases AltGr, Alt, Ctrl+Alt; they must agree.
                assert destination[key] == value, entry
            destination[key] = value
    assert dead == {'g': '্'}
    assert 'g' not in live
    return live, dead, independent


def escape(text):
    # All scalars escaped: punctuation cannot accidentally become regex syntax.
    return ''.join(r'\u{' + format(ord(c), 'x') + '}' for c in text)


def generate(style, way, description, layout_description):
    suffix = 'bn.' + style
    style_name, display = optional.names('bn', way)
    directory = optional.extra_packs() / ('in.unsigned.layout.' + suffix)
    source = (directory / 'source.mim').read_text()
    assert sexps(source)[0] == ['input-method', 'bn', 'jatiya' if style == 'jatiyo' else 'unijoy']
    live, dead, independent = mapping(source)
    outputs = dict(live, g='্' + MARKER)
    root = ET.Element('keyboard3', xmlns=NS, locale='bn', conformsTo='49')
    root.append(ET.Comment(' LGPL-2.1-or-later m17n touch adaptation; see source.mim, COPYING and PROVENANCE.md. '))
    ET.SubElement(root, 'info', name=display)
    ET.SubElement(root, 'settings', normalization='disabled')
    displays, keys = ET.SubElement(root, 'displays'), ET.SubElement(root, 'keys')
    layers = ET.SubElement(root, 'layers', formId='touch')
    used, emitted = set(), set()

    def key(key_id, **attrs):
        ET.SubElement(keys, 'key', id=key_id, **attrs)
        if 'output' in attrs:
            emitted.add(attrs['output'])
            visible = attrs['output'].replace(MARKER, '')
            if MARKER in attrs['output'] or (visible and __import__('unicodedata').category(visible[0]).startswith('M')):
                ET.SubElement(displays, 'display', keyId=key_id, display='◌' + visible)
        return key_id

    def switch(key_id, page, label):
        key(key_id, layerId=page)
        ET.SubElement(displays, 'display', keyId=key_id, display=label)
        return key_id

    controls = [switch('shift', 'shift', '⇧'), switch('base', 'base', 'ABC'), switch('altgr', 'altgr', 'AltGr'),
                key('symbols', gap='true'), key('globe', gap='true'), key('space', output=' ', width='3')]
    end = [key('delete', gap='true'), key('enter', gap='true')]
    for layer_id in ('base', 'shift', 'altgr'):
        layer = ET.SubElement(layers, 'layer', id=layer_id, **({'modifiers': 'shift'} if layer_id == 'shift' else {}))
        for ri, row in enumerate(ROWS + ['`~']):
            ids = []
            for ci, char in enumerate(row):
                lookup = SHIFT.get(char, char) if layer_id == 'shift' else ('G-' + char if layer_id == 'altgr' else char)
                used.add(lookup)
                value = outputs.get(lookup, outputs.get(char, char) if layer_id == 'altgr' else lookup)
                attrs = {'output': value}
                shifted_alt = 'G-' + SHIFT.get(char, char)
                if layer_id == 'altgr' and shifted_alt in outputs and shifted_alt != lookup:
                    used.add(shifted_alt)
                    attrs['longPressKeyIds'] = key(f'alt-shift-{ri}-{ci}', output=outputs[shifted_alt])
                ids.append(key(f'{layer_id}-{ri}-{ci}', **attrs))
            page_controls = controls[1:] if layer_id == 'altgr' else controls
            ET.SubElement(layer, 'row', keys=' '.join(ids if ri < 4 else page_controls + ids + end))
    assert not (set(outputs) - used), f'Unrepresented source keys: {set(outputs) - used}'
    group = ET.SubElement(ET.SubElement(root, 'transforms', type='simple'), 'transformGroup')
    for char, value in independent.items():
        assert char in outputs, char
        ET.SubElement(group, 'transform', attrib={'from': escape('্') + MARKER + escape(outputs[char].replace(MARKER, '')) + (MARKER if MARKER in outputs[char] else ''), 'to': escape(value)})
    # m17n's nil transition commits the old virama then reprocesses the next key.
    # Enumerate finite outputs, not an invented regex or a platform-only state machine.
    # ASCII alternatives include the platform-added digit hints and symbols pages.
    for value in sorted(emitted | {chr(i) for i in range(32, 127)}):
        encoded = escape(value.replace(MARKER, '')) + (MARKER if MARKER in value else '')
        ET.SubElement(group, 'transform', attrib={'from': escape('্') + MARKER + encoded, 'to': escape('্') + encoded})
    ET.indent(root, space='  ')
    ET.ElementTree(root).write(directory / 'layout.xml', encoding='utf-8', xml_declaration=True)
    with (directory / 'layout.xml').open('a') as stream:
        stream.write('\n')
    (directory / 'PROVENANCE.md').write_bytes((ROOT / 'docs/bangla-deadkeys.md').read_bytes())
    frame = {k: {'action': a, 'label': label} for k, a, label in [('delete', 'delete', '⌫'), ('enter', 'enter', '↵'), ('globe', 'next_input_method', '🌐'), ('symbols', 'symbols', '?123')]}
    optional.write_json(directory / 'pack.json', {
        'format_version': 2, 'id': 'in.unsigned.layout.' + suffix, 'kind': 'keyboard_layout',
        'version': optional.pack_version('in.unsigned.layout.' + suffix),
        'name': display, 'description': layout_description, 'language': 'bn', 'script': 'Beng', 'license': 'LGPL-2.1-or-later',
        # Keep full notices in attribution too: projection-based authoring exports retain
        # manifest attribution even when original auxiliary source files are not exported.
        'attribution': f'm17n-db {optional.REVISION}; touch adaptation by Unsigned Labs. Original notices and full licence follow.\n\n'
                       + source.split('(input-method', 1)[0] + '\n' + (directory / 'COPYING').read_text(),
        'engine': {'abi': 1}, 'files': optional.files(directory), 'layout': {'input': 'direct', 'role': 'letters', 'frame': frame}})
    method = optional.extra_packs() / ('in.unsigned.input.' + suffix)
    method.mkdir(exist_ok=True)
    optional.write_json(method / 'pack.json', optional.method_manifest(
        'in.unsigned.input.' + suffix, 'in.unsigned.layout.' + suffix, 'bn', 'Beng', style_name, description,
        'Unsigned Labs; layout data is separately LGPL-2.1-or-later.', 'BN', 'নমস্কার'))


if __name__ == '__main__':
    generate('jatiyo', 'Jatiyo', "Bangladesh's national standard layout, as on desktop keyboards.",
             'Bengali Jatiyo keys adapted for touch.')
    generate('unijoy', 'Unijoy', 'The Unijoy layout used across Bangladesh, as on desktop keyboards.',
             'Bengali Unijoy keys adapted for touch.')
