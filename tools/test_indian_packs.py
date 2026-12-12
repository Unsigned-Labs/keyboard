"""Unit and staging-verification tests for tools/build-indian-packs.py."""
import collections
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import tempfile
import unicodedata
import unittest
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "tools"
DATA_DIR = TOOLS / "data" / "indian"

EIGHTH_SCHEDULE_REMAINING = {
    "brx", "doi", "gu", "kn", "ks", "kok", "mai", "ml", "mni",
    "mr", "ne", "or", "pa", "sa", "sat", "sd", "ta", "te", "ur",
}


def load_builder():
    spec = importlib.util.spec_from_file_location("build_indian_packs", TOOLS / "build-indian-packs.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


BIP = load_builder()


def resolve_pack_sources() -> Path | None:
    env = os.environ.get("UNSIGNED_PACK_SOURCES")
    candidates = [Path(env)] if env else []
    candidates.append(ROOT.parent / "keyboard-pack-sources")
    for cand in candidates:
        if (cand / "default").is_dir() and (cand / "extras").is_dir():
            return cand
    return None


def generated_language(pack_id: str) -> str | None:
    """The languages.json id in a pack id the builder writes (in.unsigned.<kind>.<id>[.<style>])."""
    parts = pack_id.removeprefix("in.unsigned.").split(".")
    if parts[:2] == ["emoji", "annotations"]:
        return parts[2] if len(parts) == 3 else None
    if parts[0] in {"layout", "transliteration", "dictionary", "input"} and len(parts) >= 2:
        return parts[1]
    return None


class IndianPackBuilderUnitTests(unittest.TestCase):
    def test_languages_config_covers_all_remaining_eighth_schedule_languages(self):
        raw = json.loads((DATA_DIR / "languages.json").read_text(encoding="utf-8"))
        langs = raw["languages"] if isinstance(raw, dict) else raw
        self.assertEqual(len(langs), 43)
        self.assertEqual({e["id"] for e in langs if e.get("bundled")}, {"as", "bn", "hi"})
        ids = [entry["id"] for entry in langs]
        self.assertEqual(len(ids), len(set(ids)))
        bcp_bases = {entry["language"].split("-")[0] for entry in langs}
        self.assertTrue(EIGHTH_SCHEDULE_REMAINING.issubset(bcp_bases))

    def test_read_aksharantar_excludes_dakshina_and_existing_and_weights_freq(self):
        records = [
            {"native word": "नमस्ते", "english word": "namaste", "source": "ak-freq"},
            {"native word": "भारत", "english word": "bharat", "source": "ak-wiki"},
            {"native word": "खराब", "english word": "kharaab", "source": "Dakshina"},
            {"native word": "पुराना", "english word": "purana", "source": "Existing"},
            {"native word": "खाली", "english word": "khaali", "source": ""},
            {"native word": "english", "english word": "english", "source": "ak-freq"},
            {"native word": "पानी", "english word": "water", "source": "ak-wiki"},
        ]
        with tempfile.TemporaryDirectory() as tmp:
            zpath = Path(tmp) / "hi.zip"
            with zipfile.ZipFile(zpath, "w") as zf:
                body = "\n".join(json.dumps(r, ensure_ascii=False) for r in records) + "\nnot-json\n"
                zf.writestr("hin_train.json", body)
                zf.writestr("hin_test.json", json.dumps({
                    "native word": "परीक्षा", "english word": "pariksha", "source": "ak-freq",
                }, ensure_ascii=False) + "\n")
            native, roman, sources = BIP.read_aksharantar(zpath, "Deva", {"water"})
        self.assertEqual(native["नमस्ते"], 3)
        self.assertEqual(native["भारत"], 1)
        self.assertEqual(native["पानी"], 1)
        self.assertNotIn("खराब", native)
        self.assertNotIn("पुराना", native)
        self.assertNotIn("खाली", native)
        self.assertNotIn("english", native)
        self.assertNotIn("परीक्षा", native)
        self.assertEqual(roman["namaste"], 3)
        self.assertEqual(roman["bharat"], 1)
        self.assertNotIn("water", roman)
        self.assertEqual(sources, {"ak-freq": 1, "ak-wiki": 2})

    def test_parse_cldr_interindic_xml_handles_unicode_and_ascii_arrows(self):
        xml = r"""<?xml version='1.0' encoding='UTF-8'?>
<supplementalData><transforms><transform><tRule>
# comment
$var = [a-z];
::NFD;
क → \uE015;
अ > \uE005;
\u093E → \uE03E;
\u094D → \uE04D;
</tRule></transform></transforms></supplementalData>"""
        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            (tdir / "Devanagari-InterIndic.xml").write_text(xml, encoding="utf-8")
            mapping = BIP.parse_cldr_interindic_xml(tdir / "Devanagari-InterIndic.xml")
            self.assertEqual(mapping[0xE015], "क")
            self.assertEqual(mapping[0xE005], "अ")
            self.assertEqual(mapping[0xE03E], "\u093e")
            scheme = BIP.build_indic_scheme("Devanagari", tdir)
        self.assertIn("क", scheme["consonants"])
        self.assertIn("अ", scheme["vowels"])
        self.assertIn("\u093e", scheme["vowel_marks"])
        self.assertEqual(scheme["exceptions"]["explicit_holonto"], "\u094d")

    def test_build_urdu_or_arabic_scheme_parses_unicode_arrows_and_strips_vars(self):
        ur_xml = r"""<?xml version='1.0' encoding='UTF-8'?>
<supplementalData><transforms><transform><tRule>
\uE015 → ک ;
\uE005 → ا ;
</tRule></transform></transforms></supplementalData>"""
        ar_xml = r"""<?xml version='1.0' encoding='UTF-8'?>
<supplementalData><transforms><transform><tRule>
ق ↔ q $after ;
</tRule></transform></transforms></supplementalData>"""
        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            (tdir / "InterIndic-ur.xml").write_text(ur_xml, encoding="utf-8")
            (tdir / "Arabic-Latin.xml").write_text(ar_xml, encoding="utf-8")
            scheme = BIP.build_urdu_or_arabic_scheme("ur", tdir)
        self.assertIn("ک", scheme["consonants"])
        self.assertIn("ق", scheme["consonants"])
        self.assertEqual(scheme["consonants"]["ق"], ["q"])
        self.assertIn("ا", scheme["vowels"])
        self.assertEqual(len(scheme["digits"]), 10)

    def test_parse_mim_keymap_and_layout_xml_escaping(self):
        mim = (
            "; sample m17n keymap\n"
            "(map\n"
            "  (trans\n"
            r'    ("a" ?\x0915)' + "\n"
            r'    ("e" "\u093e")' + "\n"
            r'    ("G-a" "\u0916")' + "\n"
            r'    ("z" "\x03")' + "\n"
            "  ))\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "sample.mim"
            p.write_text(mim, encoding="utf-8")
            direct, altgr, _ = BIP.parse_mim_keymap(p)
        self.assertEqual(direct["a"], "क")
        self.assertEqual(direct["e"], "\u093e")
        self.assertNotIn("z", direct)
        self.assertEqual(altgr["a"], "ख")
        self.assertTrue(BIP.is_combining_only("\u093e"))
        self.assertFalse(BIP.is_combining_only("क"))
        self.assertEqual(BIP.escape_kb3_attr("\u093e"), r"\u{93e}")
        xml_text = BIP.build_layout_xml("mr-IN", "Marathi", "मरा", direct, altgr, full_stop="।", script="Deva")
        root = ET.fromstring(xml_text)
        self.assertEqual(root.attrib.get("locale"), "mr-IN")
        self.assertIn("\u25cc", xml_text)

    def test_native_layouts_type_the_sources_letters_and_leave_unmapped_keys_out(self):
        mim = (
            "(map\n"
            "  (map\n"
            '    ("y" "y")\n'
            '    ("a" "\u0f84")\n'
            '    ("k" (cond ((= @-1 0x0F84) (delete @-1) "\u0f90") (1 "\u0f40")))\n'
            '    ("K" (cond ((= @-1 0x0F84) (delete @-1) "\u0f91") (1 "\u0f41")))\n'
            '    ("e" "\u0bcb ")\n'
            "  ))\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "sample.mim"
            p.write_text(mim, encoding="utf-8")
            direct, altgr, after = BIP.parse_mim_keymap(p)
        self.assertEqual((direct["k"], direct["K"], direct["e"]), ("\u0f40", "\u0f41", "\u0bcb"))
        self.assertEqual(after, {"\u0f84\u0f40": "\u0f90", "\u0f84\u0f41": "\u0f91"})
        xml_text = BIP.build_layout_xml("bo-Tibt", "Tibetan", "ཀ", direct, altgr, after, script="Tibt")
        root = ET.fromstring(xml_text)
        ns = {"k": BIP.CLDR_KB3_NS}
        outputs = {k.get("id"): k.get("output") for k in root.findall("k:keys/k:key", ns)}
        base = " ".join(r.get("keys") for r in root.findall("k:layers/k:layer[@id='base']/k:row", ns))
        shift = " ".join(r.get("keys") for r in root.findall("k:layers/k:layer[@id='shift']/k:row", ns))
        self.assertEqual([outputs[k] for k in base.split() if k.startswith("b-")], ["\\u{bcb}", "\\u{f84}", "\u0f40"])
        self.assertEqual([outputs[k] for k in shift.split() if k.startswith("s-")], ["\\u{bcb}", "\\u{f84}", "\u0f41"])
        self.assertEqual(root.find("k:settings", ns).get("normalization"), "disabled")
        transforms = [(t.get("from"), t.get("to")) for t in root.findall("k:transforms/k:transformGroup/k:transform", ns)]
        self.assertEqual(transforms, [("\\u{f84}\u0f40", "\\u{f90}"), ("\\u{f84}\u0f41", "\\u{f91}")])

    def test_each_exact_input_types_one_letter_and_other_spellings_stay_loose(self):
        xml = r"""<?xml version='1.0' encoding='UTF-8'?>
<supplementalData><transforms><transform><tRule>
न → \uE028;
ण → \uE023;
त → \uE024;
ट → \uE01F;
अ → \uE005;
ए → \uE00F;
ऍ → \uE00D;
\u0947 → \uE047;
\u0945 → \uE045;
</tRule></transform></transforms></supplementalData>"""
        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            (tdir / "Devanagari-InterIndic.xml").write_text(xml, encoding="utf-8")
            scheme = BIP.build_indic_scheme("Devanagari", tdir)
        self.assertEqual((scheme["consonants"]["न"], scheme["consonants"]["ण"]), (["n"], ["N"]))
        self.assertEqual((scheme["consonants"]["त"], scheme["consonants"]["ट"]), (["t"], ["T"]))
        self.assertEqual((scheme["vowel_marks"]["\u0947"], scheme["vowel_marks"]["\u0945"]), (["e"], ["ae"]))
        self.assertEqual((scheme["loose"]["ण"], scheme["loose"]["\u0945"]), (["n"], ["e"]))
        with self.assertRaisesRegex(ValueError, "inputs typing several outputs"):
            BIP.single_owner_inputs({"consonants": {"न": ["n"], "ण": ["n", "N"]}})

    def test_keyman_touch_keys_type_their_kmn_rules(self):
        kmn = "\n".join([
            "store(numkeys) [K_0] .. [K_1]",
            "store(digits) U+09E6 .. U+09E7",
            "+ [K_BKQUOTE] > dk(1)",
            "+ any(numkeys) > index(digits,1)",
            "+ [K_A] > 'ꠣ'",
            "+ [SHIFT K_A] > 'ꠀ' c independent a",
            "+ [SHIFT K_6] > U+A806",
            "+ [SHIFT K_H] > U+A82C",
        ])
        rules = BIP.parse_kmn_rules(kmn)
        self.assertEqual(rules[("", "K_1")], "১")
        self.assertEqual((rules[("SHIFT", "K_A")], rules[("SHIFT", "K_6")]), ("ꠀ", "\ua806"))
        self.assertNotIn(("", "K_BKQUOTE"), rules)
        touch = {"tablet": {"layer": [
            {"id": "default", "row": [
                {"key": [{"id": "K_A", "text": "ꠀ", "layer": "shift"}, {"id": "K_A", "text": "ꠣ"},
                         {"id": "K_6", "text": "꠆", "layer": "shift", "sk": [{"id": "K_H", "text": "꠬", "layer": "shift"},
                                                                          {"id": "K_H", "text": "ꠇ꠆ ", "layer": "shift"}]}]},
                {"key": [{"id": "K_LCONTROL", "text": "১২৩", "nextlayer": "numeric"}, {"id": "K_LOPT", "text": "*Menu*"},
                         {"id": "K_SPACE", "text": "", "width": "330"}, {"id": "U_0964", "text": "।"},
                         {"id": "K_BKSP", "text": "*BkSp*"}, {"id": "K_ENTER", "text": "*Enter*"}]}]},
            {"id": "numeric", "row": [{"key": [{"id": "K_1", "text": "১"}, {"id": "K_LCONTROL", "text": "১২৩", "nextlayer": "default"}]}]},
        ]}}
        xml_text, skipped = BIP.keyman_touch_layout_xml("syl-Sylo", "Sylheti", rules, touch)
        self.assertEqual(skipped, ["'ꠇ꠆ ' on '꠆' (K_H types '꠬')"])
        root = ET.fromstring(xml_text)
        ns = {"k": BIP.CLDR_KB3_NS}
        keys = {k.get("id"): k.attrib for k in root.findall("k:keys/k:key", ns)}
        self.assertEqual((keys["base-0-0"]["output"], keys["base-0-1"]["output"]), ("ꠀ", r"\u{a823}"))
        self.assertEqual(keys["base-0-2"], {"id": "base-0-2", "output": r"\u{a806}", "longPressKeyIds": "base-0-2-0"})
        self.assertEqual((keys["base-1-0"]["layerId"], keys["base-1-2"]["width"], keys["base-1-3"]["output"]), ("numeric", "3.3", "।"))
        self.assertEqual(keys["numeric-0-0"]["output"], "১")
        self.assertEqual({k for k, a in keys.items() if a.get("gap") == "true"}, {"delete", "enter", "globe"})
        rows = [r.get("keys") for r in root.findall("k:layers/k:layer[@id='base']/k:row", ns)]
        self.assertEqual(rows[1], "base-1-0 globe base-1-2 base-1-3 delete enter")
        with self.assertRaisesRegex(ValueError, "labelled"):
            BIP.keyman_touch_layout_xml("syl-Sylo", "Sylheti", rules | {("", "K_A"): "x"}, touch)

    def test_every_language_with_typing_styles_has_examples_for_them(self):
        langs = json.loads((DATA_DIR / "languages.json").read_text(encoding="utf-8"))["languages"]
        for entry in langs:
            example = entry.get("example", {})
            if entry.get("transliteration"):
                self.assertTrue({"typed", "native"} <= set(example), entry["id"])
            if entry.get("layouts"):
                self.assertIn("native", example, entry["id"])
                if any(l["style"] != "inscript" and "description" not in l for l in entry["layouts"]):
                    self.assertIn("letters", entry, entry["id"])

    def test_format_combined_and_trim_annotations(self):
        words = collections.Counter({"नमस्ते": 100, "भारत": 20, "दुनिया": 1})
        bigrams = {"नमस्ते": collections.Counter({"भारत": 10, "अज्ञात": 5})}
        text, _scale, n_words, n_bigrams = BIP.format_combined("hi", "Hindi", words, bigrams, max_words=10)
        self.assertEqual(n_words, 3)
        self.assertEqual(n_bigrams, 1)
        self.assertTrue(text.startswith("dictionary=main:hi,locale=hi,description=Hindi,version=1\n"))
        self.assertIn(" word=नमस्ते,f=255", text)
        self.assertIn("  bigram=भारत,f=", text)
        self.assertNotIn("अज्ञात", text)

        raw = {
            "annotations": {
                "identity": {"language": "mr"},
                "annotations": {
                    "😀": {"default": ["हसरा"]},
                    "❤️": {"default": ["हृदय"]},
                    "not-an-emoji": {"default": ["nope"]},
                },
            }
        }
        trimmed, kept = BIP.trim_annotations(raw, "annotations", {"😀", "❤"})
        self.assertEqual(kept, 2)
        self.assertEqual(set(trimmed["annotations"]["annotations"].keys()), {"😀", "❤️"})


class IndianPackIntegrationTests(unittest.TestCase):
    def test_generated_indian_packs_and_transliteration_schemes(self):
        sources = resolve_pack_sources()
        if sources is None:
            self.skipTest("keyboard-pack-sources directory not present")
        extras = sources / "extras"
        default = sources / "default"

        raw = json.loads((DATA_DIR / "languages.json").read_text(encoding="utf-8"))
        langs = raw["languages"] if isinstance(raw, dict) else raw

        # Every remaining Eighth Schedule language has at least one pack in extras.
        all_pack_langs = set()
        for manifest_path in extras.glob("*/pack.json"):
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            lang = manifest.get("language")
            if isinstance(lang, str) and lang:
                all_pack_langs.add(lang.split("-")[0])
            for item in manifest.get("languages", []):
                if isinstance(item, str) and item:
                    all_pack_langs.add(item.split("-")[0])
        self.assertTrue(
            EIGHTH_SCHEDULE_REMAINING.issubset(all_pack_langs),
            f"missing Eighth Schedule languages: {sorted(EIGHTH_SCHEDULE_REMAINING - all_pack_langs)}",
        )

        # Every configured transliteration pack has populated consonants and vowels.
        for entry in langs:
            if not entry.get("transliteration"):
                continue
            lid = entry["id"]
            scheme_path = extras / f"in.unsigned.transliteration.{lid}" / "scheme.json"
            self.assertTrue(scheme_path.is_file(), f"missing {scheme_path}")
            scheme = json.loads(scheme_path.read_text(encoding="utf-8"))
            self.assertIsInstance(scheme["consonants"], dict)
            self.assertIsInstance(scheme["vowels"], dict)
            self.assertGreater(len(scheme["consonants"]), 0, f"empty consonants in {scheme_path}")
            self.assertGreater(len(scheme["vowels"]), 0, f"empty vowels in {scheme_path}")

        # Every generated pack describes itself; every typing style shows an example.
        lids = {e["id"] for e in langs if not e.get("bundled")}
        generated = {
            pid: m for pid, m in (
                (json.loads(p.read_text(encoding="utf-8"))["id"], json.loads(p.read_text(encoding="utf-8")))
                for p in extras.glob("*/pack.json")
            )
            if generated_language(pid) in lids
        }
        for pid, manifest in generated.items():
            self.assertTrue(manifest.get("description"), f"{pid} has no description")
            if manifest["kind"] == "input_method":
                self.assertIn("example", manifest["input_method"], pid)

        # Every generated word list is used by a generated typing style.
        used = set()
        for manifest in generated.values():
            method = manifest.get("input_method") or {}
            used.update(filter(None, [method.get("dictionary"), *method.get("secondary_dictionaries", [])]))
        orphans = sorted(pid for pid, m in generated.items() if m["kind"] == "dictionary" and pid not in used)
        self.assertEqual(orphans, [], "word lists no typing style uses")

        # CLDR pack has attribution and valid sha256/size entries.
        cldr_dir = default / "in.unsigned.cldr"
        cldr_manifest = json.loads((cldr_dir / "pack.json").read_text(encoding="utf-8"))
        self.assertTrue(cldr_manifest.get("attribution"))
        self.assertGreaterEqual(len(cldr_manifest["files"]), 56)
        for fentry in cldr_manifest["files"]:
            fpath = cldr_dir / fentry["path"]
            data = fpath.read_bytes()
            self.assertEqual(len(data), fentry["size"])
            self.assertEqual(hashlib.sha256(data).hexdigest(), fentry["sha256"])

    def test_native_layouts_never_type_latin_letters(self):
        sources = resolve_pack_sources()
        if sources is None:
            self.skipTest("keyboard-pack-sources directory not present")
        ns = {"k": BIP.CLDR_KB3_NS}
        decode = lambda text: re.sub(r"\\u\{([0-9a-fA-F]+)\}", lambda m: chr(int(m.group(1), 16)), re.sub(r"\\m\{[^}]*\}", "", text))
        latin = {}
        for manifest_path in sorted([*sources.glob("default/*/pack.json"), *sources.glob("extras/*/pack.json")]):
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            if manifest["kind"] != "keyboard_layout" or manifest["layout"].get("input") != "direct" or manifest.get("script") == "Latn":
                continue
            root = ET.parse(manifest_path.parent / "layout.xml").getroot()
            keys = {k.get("id"): k for k in root.findall("k:keys/k:key", ns)}
            typed = set()
            for row in root.findall("k:layers/k:layer/k:row", ns):
                for key_id in row.get("keys").split():
                    typed.add(key_id)
                    typed.update(keys[key_id].get("longPressKeyIds", "").split())
            found = sorted(
                f"{key_id}={decode(keys[key_id].get('output'))}" for key_id in typed
                if any(unicodedata.name(c, "").startswith("LATIN") for c in decode(keys[key_id].get("output") or ""))
            )
            if found:
                latin[manifest["id"]] = found
        self.assertEqual(latin, {})

    def test_staged_unsigned_registry_matches_pack_sources(self):
        sources = resolve_pack_sources()
        staging = ROOT.parent / "keyboard-registry-staging"
        if sources is None or not (staging / "catalog.json").is_file():
            self.skipTest("local staging registry not present")
        catalog = json.loads((staging / "catalog.json").read_text(encoding="utf-8"))
        expected_ids = sorted(
            json.loads(p.read_text(encoding="utf-8"))["id"]
            for d in (sources / "default", sources / "extras")
            for p in d.glob("*/pack.json")
        )
        self.assertEqual([p["id"] for p in catalog["packs"]], expected_ids)
        self.assertEqual(len(catalog["packs"]), 259)
        for entry in catalog["packs"]:
            obj = staging / "objects" / f"{entry['sha256']}.zip"
            data = obj.read_bytes()
            self.assertEqual(len(data), entry["size"])
            self.assertEqual(hashlib.sha256(data).hexdigest(), entry["sha256"])


if __name__ == "__main__":
    unittest.main()
