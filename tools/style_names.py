"""Names of typing styles (input_method packs) and their language layouts.

One convention for every builder and hand-authored pack (docs/packs.md, "Typing style names"):

    <Language> · <Way>                  Hindi · Phonetic, Bengali · Probhat
    <Language> · <Way> (<Script>)       Kashmiri · Phonetic (Devanagari)
    <Language> · <Way> layout           the layout pack a style uses

<Language> is the English language name from tools/data/indian/languages.json (English for `en`).
A language written in more than one script names its script there, as in "Kashmiri (Devanagari)";
that script follows the way in brackets, except for "English letters". <Way> is one word or
known layout name from WAYS. Apps show the language's own name separately, so names are English.
"""

from __future__ import annotations

import json
import re
from pathlib import Path

LANGUAGES = Path(__file__).resolve().parent / "data" / "indian" / "languages.json"

SEPARATOR = " · "

# The ways to type, and what each one means for the person typing.
WAYS = {
    "Phonetic": "type how it sounds in English letters and get the language's own script",
    "Letters": "the language's own letters on the keys",
    "English letters": "text stays in English (Latin) letters, with the language's word suggestions",
    "InScript": "the Indian standard keyboard layout",
    "Compact": "the language's letters on bigger keys, fewer to a row",
    "Probhat": "the Probhat layout for Bengali",
    "Jatiyo": "the Jatiyo layout, Bangladesh's national standard",
    "Unijoy": "the Unijoy layout for Bengali",
    "Traditional": "the traditional Nepali typewriter layout",
}

LAYOUT_SUFFIX = " layout"

# English isn't an Indian language entry; it is the only other language with typing styles.
OTHER_LANGUAGES = {"en": "English"}


def split_language(name: str) -> tuple[str, str | None]:
    """"Kashmiri (Devanagari)" -> ("Kashmiri", "Devanagari"); "Hindi" -> ("Hindi", None)."""
    match = re.fullmatch(r"(.+?) \(([^()]+)\)", name)
    return (match[1], match[2]) if match else (name, None)


def style_name(language_name: str, way: str) -> str:
    """The style name for a languages.json `name` and a way from WAYS."""
    if way not in WAYS:
        raise ValueError(f"{way!r} is not a way to type in tools/style_names.py WAYS")
    language, script = split_language(language_name)
    name = f"{language}{SEPARATOR}{way}"
    if script and way != "English letters":
        name += f" ({script})"
    return name


def layout_name(language_name: str, way: str) -> str:
    return style_name(language_name, way) + LAYOUT_SUFFIX


def language_names(path: Path = LANGUAGES) -> dict[str, str]:
    """{BCP 47 language tag of a pack: languages.json name}."""
    names = dict(OTHER_LANGUAGES)
    for entry in json.loads(path.read_text(encoding="utf-8"))["languages"]:
        names.setdefault(entry["language"], entry["name"])
    return names


def expected_ways(manifest: dict) -> set[str]:
    """Ways that fit what a style does: Phonetic for a transliteration, English letters for
    Latin-script text, otherwise a way that puts the language's own letters on the keys."""
    method = manifest["input_method"]
    if method.get("transliteration"):
        return {"Phonetic"}
    if manifest.get("script") == "Latn" and manifest.get("language") != "en":
        return {"English letters"}
    return set(WAYS) - {"Phonetic", "English letters"}


def name_problem(manifest: dict, names: dict[str, str]) -> str | None:
    """Why an input_method pack's names break the convention, or None."""
    pack_id = manifest["id"]
    name, method_name = manifest["name"], manifest["input_method"]["name"]
    if method_name != name:
        return f"{pack_id}: input_method.name {method_name!r} differs from name {name!r}"
    language = names.get(manifest.get("language", ""))
    if language is None:
        return f"{pack_id}: language {manifest.get('language')!r} has no English name in languages.json"
    allowed = {style_name(language, way) for way in expected_ways(manifest)}
    if name not in allowed:
        return f"{pack_id}: name {name!r} is not one of {sorted(allowed)}"
    return None


def layout_problem(manifest: dict, names: dict[str, str]) -> str | None:
    """Why a language's letters layout breaks the convention, or None. Language-neutral
    layouts (QWERTY, symbols, number pads) keep their plain names."""
    if not manifest.get("language") or manifest.get("language") == "en":
        return None
    language = names.get(manifest["language"])
    if language is None:
        return f"{manifest['id']}: language {manifest['language']!r} has no English name in languages.json"
    ways = set(WAYS) - {"Phonetic", "English letters"}
    allowed = {layout_name(language, way) for way in ways}
    if manifest["name"] not in allowed:
        return f"{manifest['id']}: name {manifest['name']!r} is not '<style name>{LAYOUT_SUFFIX}' for one of {sorted(ways)}"
    return None
