"""Android subtype resource generation must follow the actual bundled pack index."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
import xml.etree.ElementTree as ET

SPEC = importlib.util.spec_from_file_location("subtypes", Path(__file__).with_name("generate-android-subtypes.py"))
A = "{http://schemas.android.com/apk/res/android}"

class AndroidSubtypesTest(unittest.TestCase):
    def test_bundled_metadata_drives_tags_names_and_stable_ids(self):
        generator = importlib.util.module_from_spec(SPEC)
        SPEC.loader.exec_module(generator)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = {"id":"org.example.input.test", "kind":"input_method", "name":"Éxample & test",
                        "language":"fr-CA", "script":"Latn", "input_method":{"name":"French"}}
            with zipfile.ZipFile(root / "test.zip", "w") as archive:
                archive.writestr("pack.json", json.dumps(manifest))
            (root / "index.json").write_text(json.dumps({"packs":[{"file":"test.zip"}]}))
            generator.generate(root, root / "res")
            first = ET.parse(root / "res/xml/method.xml").getroot()
            self.assertEqual(2, len(first))  # unified + actual installed bundled method, not as/bn/hi constants
            subtype = first[1]
            self.assertEqual("fr-Latn-CA", subtype.get(A + "languageTag"))
            self.assertEqual("pack=org.example.input.test", subtype.get(A + "imeSubtypeExtraValue"))
            subtype_id = subtype.get(A + "subtypeId")
            self.assertNotEqual("0", subtype_id)
            manifest["name"] = "Renamed"
            with zipfile.ZipFile(root / "test.zip", "w") as archive:
                archive.writestr("pack.json", json.dumps(manifest))
            generator.generate(root, root / "res")
            self.assertEqual(subtype_id, ET.parse(root / "res/xml/method.xml").getroot()[1].get(A + "subtypeId"))
            (root / "index.json").write_text('{"packs":[]}')
            generator.generate(root, root / "res")
            self.assertEqual(1, len(ET.parse(root / "res/xml/method.xml").getroot()))

if __name__ == "__main__": unittest.main()
