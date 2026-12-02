#!/usr/bin/env python3
"""Generate Android's static subtype declaration from the packtool Android distribution.

Runtime downloads are selected inside the unified subtype, not registered via Android's
obsolete Additional Subtype API. See docs/hardware-keyboards.md.
"""
import argparse
import hashlib
import json
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

A = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", A[1:-1])


def language_tag(language, script):
    parts = language.split("-")
    if script and not any(len(p) == 4 and p.isalpha() for p in parts[1:]):
        offset = 1
        # BCP 47 extlang subtags, if supplied, precede the script.
        while offset < min(4, len(parts)) and len(parts[offset]) == 3 and parts[offset].isalpha():
            offset += 1
        parts.insert(offset, script)
    return "-".join(parts)


def generate(packs, output):
    packs, output = Path(packs), Path(output)
    methods = []
    for entry in json.loads((packs / "index.json").read_text())["packs"]:
        with zipfile.ZipFile(packs / entry["file"]) as archive:
            manifest = json.loads(archive.read("pack.json"))
        if manifest["kind"] == "input_method":
            methods.append(manifest)
    root = ET.Element("input-method", {A + "settingsActivity":"in.unsigned.keyboard.SettingsActivity",
        A + "supportsSwitchingToNextInputMethod":"true", A + "supportsInlineSuggestions":"true"})
    strings = ET.Element("resources")
    used = set()
    entries = [{"id":"in.unsigned.subtype.unified", "name":"Installed pack languages", "language":"und"}] + sorted(methods, key=lambda m:m["id"])
    for method in entries:
        identifier = method["id"]
        number = int.from_bytes(hashlib.sha256(identifier.encode()).digest()[:4], "big") & 0x7fffffff
        if number == 0 or number in used:
            raise ValueError("Duplicate/zero Android subtype ID: " + identifier)
        used.add(number)
        resource = "pack_subtype_" + str(number)
        # Android string syntax is separate from XML escaping.
        text = method["name"].replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("@", "\\@").replace("?", "\\?")
        ET.SubElement(strings, "string", {"name":resource, "formatted":"false"}).text = text
        attrs = {A + "label":"@string/" + resource, A + "subtypeId":str(number),
            A + "languageTag":language_tag(method["language"], method.get("script")),
            A + "imeSubtypeLocale":method["language"].split("-")[0],
            A + "imeSubtypeMode":"keyboard", A + "isAsciiCapable":"true"}
        if identifier == "in.unsigned.subtype.unified":
            attrs[A + "overridesImplicitlyEnabledSubtype"] = "true"
        else:
            attrs[A + "imeSubtypeExtraValue"] = "pack=" + identifier
        ET.SubElement(root, "subtype", attrs)
    for name, tree in [("xml/method.xml", root), ("values/pack_subtypes.xml", strings)]:
        target = output / name
        target.parent.mkdir(parents=True, exist_ok=True)
        ET.indent(tree)
        ET.ElementTree(tree).write(target, encoding="utf-8", xml_declaration=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packs", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    generate(args.packs, args.output)
