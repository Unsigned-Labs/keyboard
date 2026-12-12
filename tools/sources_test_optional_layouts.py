"""Independent key/output oracles from pinned m17n source and the compact specification, over the
real optional packs in $UNSIGNED_PACK_SOURCES (run with
`python3 -m unittest discover -s tools -p 'sources_test*.py'`)."""
import json
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import default_packs, extra_packs  # noqa: E402

DEFAULT, EXTRAS = default_packs(), extra_packs()
NS = {'k': 'https://schemas.unicode.org/cldr/49/keyboard3'}


def output(layout, layer, position):
    root = ET.parse(EXTRAS / f'in.unsigned.layout.{layout}/layout.xml').getroot()
    keys = {k.attrib['id']: k.attrib.get('output') for k in root.findall('k:keys/k:key', NS)}
    rows = root.find(f'k:layers/k:layer[@id="{layer}"]', NS).findall('k:row', NS)
    return keys[rows[position[0]].attrib['keys'].split()[position[1]]]


class OptionalLayoutTests(unittest.TestCase):
    def test_modern_jatiyo_dead_key_and_altgr_are_distinct(self):
        self.assertEqual(output('bn.jatiyo', 'base', (2, 4)), '্\\m{dead}')
        self.assertEqual(output('bn.jatiyo', 'altgr', (2, 4)), '্')
        self.assertEqual(output('bn.jatiyo', 'altgr', (2, 6)), 'ক্ষ')
        self.assertEqual(output('bn.jatiyo', 'base', (3, 1)), 'ো')

    def test_unijoy_dead_key_and_non_dead_altgr_are_distinct(self):
        self.assertEqual(output('bn.unijoy', 'base', (2, 4)), '্\\m{dead}')
        self.assertEqual(output('bn.unijoy', 'altgr', (2, 4)), '্')
        self.assertEqual(output('bn.unijoy', 'altgr', (2, 0)), 'ঋ')
        self.assertEqual(output('bn.unijoy', 'altgr', (3, 0)), '‍্য')

    def test_assamese_inscript_distinct_ra_wa_and_shift_conjunct(self):
        self.assertEqual(output('as.inscript', 'base', (2, 6)), 'ৰ')  # j
        self.assertEqual(output('as.inscript', 'base', (3, 4)), 'ৱ')  # b
        self.assertEqual(output('as.inscript', 'shift', (0, 6)), 'ক্ষ')  # &

    def test_bangla_inscript_halant_and_shift_vowel(self):
        self.assertEqual(output('bn.inscript', 'base', (2, 2)), '্')  # d
        self.assertEqual(output('bn.inscript', 'shift', (1, 2)), 'আ')  # E

    def test_hindi_inscript_shift_conjunct_and_altgr_currency(self):
        self.assertEqual(output('hi.inscript', 'shift', (0, 4)), 'ज्ञ')  # %
        self.assertEqual(output('hi.inscript', 'altgr', (0, 3)), '₹')  # G-4
        self.assertEqual(output('hi.inscript', 'base', (2, 7)), 'क')  # k

    def test_probhat_halant_and_altgr_independent_vowel(self):
        self.assertEqual(output('bn.probhat', 'base', (3, 9)), '্')  # /
        self.assertEqual(output('bn.probhat', 'altgr', (2, 0)), 'ঌ')  # G-a
        self.assertEqual(output('bn.probhat', 'shift', (2, 1)), 'ষ')  # S

    def test_compact_hindi_has_documented_eight_column_consonant_rows(self):
        self.assertEqual(output('hi.compact', 'base', (0, 0)), 'क')
        self.assertEqual(output('hi.compact', 'base', (0, 7)), 'ज')
        self.assertEqual(output('hi.compact', 'base', (3, 7)), 'स')
        root = ET.parse(EXTRAS / 'in.unsigned.layout.hi.compact/layout.xml').getroot()
        rows = root.find('k:layers/k:layer[@id="base"]', NS).findall('k:row', NS)
        self.assertEqual([len(r.attrib['keys'].split()) for r in rows], [8, 8, 8, 8, 7])
        self.assertEqual(output('hi.compact', 'vowels', (0, 1)), 'आ')

    def test_native_extras_are_not_in_any_default_catalog(self):
        catalog = json.loads((DEFAULT / 'catalog.json').read_text())
        for layout in ('as.inscript', 'bn.inscript', 'hi.inscript', 'bn.probhat', 'bn.jatiyo', 'bn.unijoy'):
            pack_id = f'in.unsigned.layout.{layout}'
            self.assertFalse((DEFAULT / pack_id).exists())
            self.assertNotIn(pack_id, json.dumps(catalog))
            manifest = json.loads((EXTRAS / pack_id / 'pack.json').read_text())
            self.assertEqual(manifest['license'], 'LGPL-2.1-or-later')
            paths = {f['path'] for f in manifest['files']}
            self.assertTrue({'layout.xml', 'source.mim', 'COPYING', 'PROVENANCE.md'} <= paths)
            method = json.loads((EXTRAS / f'in.unsigned.input.{layout}' / 'pack.json').read_text())
            self.assertEqual(method['input_method']['layout'], pack_id)
            # The layout, and the word list of the language's bundled native style, as optional.
            words = f"in.unsigned.dictionary.{layout.split('.')[0]}"
            self.assertEqual(method['input_method']['dictionary'], words)
            self.assertEqual(method['requires'], [{'id': pack_id, 'version': '^1.0.0'},
                                                  {'id': words, 'version': '^1.0.0', 'optional': True}])
            self.assertTrue((DEFAULT / words).exists())


if __name__ == '__main__':
    unittest.main()
