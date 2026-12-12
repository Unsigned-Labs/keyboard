#!/usr/bin/env python3
"""Build validated Keyboard by Unsigned packs for Indian languages.

Reads pinned upstream datasets from a local cache directory (default:
/root/scratch/indian-packs) matching tools/data/indian/sources.json and
tools/data/indian/languages.json, and generates for every language not marked bundled:
  - Layout packs (in.unsigned.layout.<id>.<style>) from m17n-db (.mim)
  - Transliteration packs (in.unsigned.transliteration.<id>) from CLDR 49 transforms
  - Native-script dictionaries (in.unsigned.dictionary.<id>) from Aksharantar + Tatoeba, plus a
    pinned Wikipedia dump for languages with `wikipedia` in languages.json (CC BY-SA, registry only)
  - Typing style and layout names from tools/style_names.py (docs/packs.md, "Typing style names")
  - Romanized dictionaries (in.unsigned.dictionary.<id>.latin) from Aksharantar
  - Emoji annotation packs (in.unsigned.emoji.annotations.<id>) from CLDR 49 JSON
  - Input method packs (in.unsigned.input.<id>.<variant>)
  - Updates default/in.unsigned.cldr with numberingSystems and numbers/<lang>.json

Uses Python stdlib only.
"""

from __future__ import annotations

import argparse
import bz2
import collections
import hashlib
import json
import math
import os
import pathlib
import re
import shutil
import sys
import unicodedata
import xml.etree.ElementTree as ET
import zipfile
from typing import Any

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import style_names  # noqa: E402
from packfiles import pack_version  # noqa: E402

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DATA_DIR = REPO_ROOT / "tools" / "data" / "indian"
DEFAULT_SCRATCH = pathlib.Path("/root/scratch/indian-packs")
DEFAULT_PACK_SOURCES = pathlib.Path(
    os.environ.get("UNSIGNED_PACK_SOURCES", "/home/ngueng/Workspace/UnsignedLabs/keyboard-pack-sources")
)

CLDR_KB3_NS = "https://schemas.unicode.org/cldr/49/keyboard3"
MAX_NATIVE_WORDS = 60000
MAX_ROMAN_WORDS = 50000
MAX_BIGRAMS_PER_WORD = 8
MAX_TOTAL_BIGRAMS = 40000
MIN_DICTIONARY_WORDS = 25

# QWERTY touch layout rows for converting m17n 1:1 physical maps to touch rows.
BASE_ROWS = [
    list("qwertyuiop"),
    list("asdfghjkl"),
    list("zxcvbnm"),
]
SHIFT_ROWS = [
    list("QWERTYUIOP"),
    list("ASDFGHJKL"),
    list("ZXCVBNM"),
]
EXTRA_BASE_KEYS = list("`1234567890-=[];',./\\")
EXTRA_SHIFT_KEYS = list("~!@#$%^&*()_+{}|:\"<>?")

# Script name detection from Unicode character names.
SCRIPT_PREFIX_TO_ISO = {
    "DEVANAGARI": "Deva",
    "BENGALI": "Beng",
    "GUJARATI": "Gujr",
    "GURMUKHI": "Guru",
    "KANNADA": "Knda",
    "MALAYALAM": "Mlym",
    "ORIYA": "Orya",
    "TAMIL": "Taml",
    "TELUGU": "Telu",
    "ARABIC": "Arab",
    "MEETEI": "Mtei",
    "OL": "Olck",
    "TIBETAN": "Tibt",
    "CHAKMA": "Cakm",
    "SYLOTI": "Sylo",
    "LATIN": "Latn",
}

ISO_TO_PREFIX = {v: k for k, v in SCRIPT_PREFIX_TO_ISO.items()}

# InterIndic (U+E000..U+E07F) phonetic ASCII mappings derived from CLDR InterIndic-Latin.
# Exact inputs: what typing produces. Each input belongs to one output per category; the rarer
# letter of a pair takes the ITRANS capital (T, D, N, Sh, M), and letters the bundled Hindi scheme
# covers use its spelling (R, rh, *). Other spellings people use go to INTERINDIC_LOOSE, which only
# dictionary-ranked candidates read.
INTERINDIC_ROMANS: dict[int, list[str]] = {
    # Special signs
    0xE001: ["*"],           # chandrabindu
    0xE002: ["M"],           # anusvara
    0xE003: ["H"],           # visarga
    # Independent vowels
    0xE005: ["a"],
    0xE006: ["aa", "A"],
    0xE007: ["i"],
    0xE008: ["ee", "ii", "I"],
    0xE009: ["u"],
    0xE00A: ["oo", "uu", "U"],
    0xE00B: ["ri", "rri", "R"],
    0xE00C: ["lri"],
    0xE00D: ["ae"],
    0xE00E: ["e_"],          # short e (Dravidian scripts: SCRIPT_ROMANS)
    0xE00F: ["e"],
    0xE010: ["ai"],
    0xE011: ["ao"],
    0xE012: ["o_"],          # short o (Dravidian scripts: SCRIPT_ROMANS)
    0xE013: ["o"],
    0xE014: ["au", "ou"],
    # Consonants
    0xE015: ["k"],
    0xE016: ["kh"],
    0xE017: ["g"],
    0xE018: ["gh"],
    0xE019: ["ng"],
    0xE01A: ["ch", "c"],
    0xE01B: ["chh", "Ch"],
    0xE01C: ["j"],
    0xE01D: ["jh"],
    0xE01E: ["~n"],
    0xE01F: ["T"],
    0xE020: ["Th"],
    0xE021: ["D"],
    0xE022: ["Dh"],
    0xE023: ["N"],
    0xE024: ["t"],
    0xE025: ["th"],
    0xE026: ["d"],
    0xE027: ["dh"],
    0xE028: ["n"],
    0xE029: ["n_"],
    0xE02A: ["p"],
    0xE02B: ["ph"],
    0xE02C: ["b"],
    0xE02D: ["bh"],
    0xE02E: ["m"],
    0xE02F: ["y"],
    0xE030: ["r"],
    0xE031: ["r_"],
    0xE032: ["l"],
    0xE033: ["L"],
    0xE034: ["zh"],
    0xE035: ["v", "w"],
    0xE036: ["sh", "S"],
    0xE037: ["Sh"],
    0xE038: ["s"],
    0xE039: ["h"],
    # Nukta / Avagraha
    0xE03C: ["`"],
    0xE03D: ["'"],
    # Dependent vowel marks (must share first romanization with corresponding vowel!)
    0xE03E: ["aa", "A"],
    0xE03F: ["i"],
    0xE040: ["ee", "ii", "I"],
    0xE041: ["u"],
    0xE042: ["oo", "uu", "U"],
    0xE043: ["ri", "rri", "R"],
    0xE044: ["Rri"],
    0xE045: ["ae"],
    0xE046: ["e_"],
    0xE047: ["e"],
    0xE048: ["ai"],
    0xE049: ["ao"],
    0xE04A: ["o_"],
    0xE04B: ["o"],
    0xE04C: ["au", "ou"],
    # Nukta consonants
    0xE058: ["q"],
    0xE059: ["K"],
    0xE05A: ["G"],
    0xE05B: ["z"],
    0xE05C: ["R", "rr"],
    0xE05D: ["rh", "Rh"],
    0xE05E: ["f"],
    0xE05F: ["Y"],
    # Dandas & digits
    0xE064: ["."],
    0xE065: [".."],
    0xE066: ["0"],
    0xE067: ["1"],
    0xE068: ["2"],
    0xE069: ["3"],
    0xE06A: ["4"],
    0xE06B: ["5"],
    0xE06C: ["6"],
    0xE06D: ["7"],
    0xE06E: ["8"],
    0xE06F: ["9"],
}

INTERINDIC_LOOSE: dict[int, list[str]] = {
    0xE001: ["n", "M"],
    0xE002: ["m", "n"],
    0xE003: ["h"],
    0xE00D: ["e"],
    0xE011: ["o"],
    0xE019: ["N", "n"],
    0xE01E: ["ny", "nj", "n"],
    0xE01F: ["t"],
    0xE020: ["th"],
    0xE021: ["d"],
    0xE022: ["dh"],
    0xE023: ["n"],
    0xE029: ["n"],
    0xE031: ["r", "R"],
    0xE033: ["l"],
    0xE034: ["l", "L"],
    0xE037: ["sh"],
    0xE045: ["e"],
    0xE049: ["o"],
    0xE058: ["k"],
    0xE059: ["kh"],
    0xE05A: ["gh"],
    0xE05B: ["j"],
    0xE05C: ["r", "d"],
    0xE05D: ["dh"],
    0xE05E: ["ph"],
    0xE05F: ["y"],
}

# Dravidian scripts: short and long e/o are distinct everyday vowels (short e/o type as e/o, long
# as E/O), and the alveolar r (ற, ఱ, റ) is a common letter typed R.
DRAVIDIAN_ROMANS: dict[int, list[str]] = {
    0xE00E: ["e"], 0xE00F: ["E"], 0xE012: ["o"], 0xE013: ["O"],
    0xE046: ["e"], 0xE047: ["E"], 0xE04A: ["o"], 0xE04B: ["O"],
    0xE031: ["R"],
}
DRAVIDIAN_LOOSE: dict[int, list[str]] = {0xE00F: ["ee"], 0xE013: ["oo"], 0xE047: ["ee"], 0xE04B: ["oo"], 0xE031: ["r"]}
SCRIPT_ROMANS: dict[str, tuple[dict[int, list[str]], dict[int, list[str]]]] = {
    script: (DRAVIDIAN_ROMANS, DRAVIDIAN_LOOSE) for script in ("Kannada", "Malayalam", "Tamil", "Telugu")
}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_json(path: pathlib.Path, obj: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(obj, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def file_manifest_entries(pack_dir: pathlib.Path, rel_paths: list[str]) -> list[dict[str, Any]]:
    entries = []
    for rel in rel_paths:
        p = pack_dir / rel
        entries.append({
            "path": rel,
            "sha256": sha256_file(p),
            "size": p.stat().st_size,
        })
    return entries


def dominant_script(text: str) -> str | None:
    counts: collections.Counter[str] = collections.Counter()
    for ch in text:
        if ch.isalpha():
            name = unicodedata.name(ch, "")
            if name:
                prefix = name.split()[0]
                iso = SCRIPT_PREFIX_TO_ISO.get(prefix)
                if iso:
                    counts[iso] += 1
    return counts.most_common(1)[0][0] if counts else None


def matches_script(word: str, script_iso: str) -> bool:
    prefix = ISO_TO_PREFIX.get(script_iso)
    if not prefix:
        return False
    has_letter = False
    for ch in word:
        cat = unicodedata.category(ch)
        if cat.startswith("C") or ch.isspace():
            return False
        if cat.startswith("L"):
            name = unicodedata.name(ch, "")
            if not name.startswith(prefix):
                return False
            has_letter = True
        elif cat.startswith("M"):
            # Combining marks (matras, nukta, virama, Arabic harakat, etc.)
            name = unicodedata.name(ch, "")
            if not (name.startswith(prefix) or name.startswith("ARABIC") and prefix == "ARABIC" or name.startswith("COMBINING") or ch in ("\u200c", "\u200d")):
                return False
        elif ch in ("\u200c", "\u200d"):
            continue
        else:
            return False
    return has_letter


# ---------------------------------------------------------------------------
# 1. m17n .mim parser -> CLDR Keyboard3 layout.xml
# ---------------------------------------------------------------------------

def unescape_mim_string(raw: str) -> str:
    out = []
    i = 0
    n = len(raw)
    while i < n:
        ch = raw[i]
        if ch == "\\" and i + 1 < n:
            nxt = raw[i + 1]
            if nxt == "u" and i + 5 < n:
                try:
                    out.append(chr(int(raw[i + 2 : i + 6], 16)))
                    i += 6
                    continue
                except ValueError:
                    pass
            elif nxt == "U" and i + 9 < n:
                try:
                    out.append(chr(int(raw[i + 2 : i + 10], 16)))
                    i += 10
                    continue
                except ValueError:
                    pass
            elif nxt == "x" and i + 3 < n:
                try:
                    out.append(chr(int(raw[i + 2 : i + 4], 16)))
                    i += 4
                    continue
                except ValueError:
                    pass
            elif nxt == "n":
                out.append("\n")
                i += 2
                continue
            elif nxt == "t":
                out.append("\t")
                i += 2
                continue
            else:
                out.append(nxt)
                i += 2
                continue
        out.append(ch)
        i += 1
    return "".join(out)


def tokenize_sexp(text: str) -> list[Any]:
    """Minimal s-expression tokenizer supporting m17n comments, strings, and ?char literals."""
    tokens: list[tuple[str, str]] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif ch == ";":
            while i < n and text[i] != "\n":
                i += 1
        elif ch in "()":
            tokens.append((ch, ch))
            i += 1
        elif ch == '"':
            j = i + 1
            buf = []
            while j < n:
                c = text[j]
                if c == "\\" and j + 1 < n:
                    buf.append(c)
                    buf.append(text[j + 1])
                    j += 2
                elif c == '"':
                    j += 1
                    break
                else:
                    buf.append(c)
                    j += 1
            tokens.append(("STR", unescape_mim_string("".join(buf))))
            i = j
        elif ch == "?" and i + 1 < n:
            if text[i + 1] == "\\" and i + 2 < n:
                if text[i + 2] == "x" and i + 6 <= n:
                    # e.g. ?\x0964
                    j = i + 3
                    while j < n and text[j] in "0123456789abcdefABCDEF":
                        j += 1
                    val = chr(int(text[i + 3 : j], 16))
                    tokens.append(("CHAR", val))
                    i = j
                else:
                    tokens.append(("CHAR", text[i + 2]))
                    i += 3
            else:
                tokens.append(("CHAR", text[i + 1]))
                i += 2
        else:
            # A `;` inside a symbol (te-inscript2's `(G-;)`) is part of it, not a comment.
            j = i
            buf = []
            while j < n and not text[j].isspace() and text[j] not in '()"':
                if text[j] == '\\' and j + 1 < n:
                    buf.append(text[j + 1])
                    j += 2
                else:
                    buf.append(text[j])
                    j += 1
            tokens.append(("SYM", "".join(buf)))
            i = j

    pos = 0

    def parse_expr() -> Any:
        nonlocal pos
        kind, val = tokens[pos]
        pos += 1
        if kind == "(":
            lst = []
            while pos < len(tokens) and tokens[pos][0] != ")":
                lst.append(parse_expr())
            if pos < len(tokens):
                pos += 1
            return lst
        return (kind, val)

    exprs = []
    while pos < len(tokens):
        if tokens[pos][0] == ")":
            pos += 1
            continue
        exprs.append(parse_expr())
    return exprs


def sanitize_output(text: str) -> str:
    """Drop ASCII control characters (e.g. \x03 in ur-phonetic.mim) and surrounding whitespace
    (ta-inscript2's `"ோ "`), so whitespace-only outputs are empty."""
    cleaned = "".join(ch for ch in text if ord(ch) >= 0x20 and ord(ch) != 0x7F)
    return cleaned.strip()


def parse_mim_keymap(mim_path: pathlib.Path) -> tuple[dict[str, str], dict[str, str], dict[str, str]]:
    """Parse single-key and AltGr (G-*) mappings from an m17n .mim file.

    A `(cond ...)` rule types its default branch `(1 "X")`; a branch `((= @-1 0xNNNN) (delete @-1)
    "Y")` replaces the previous character U+NNNN and X with Y, returned as the third map
    (U+NNNN + X -> Y). Other conditions have no touch equivalent and are left out."""
    exprs = tokenize_sexp(mim_path.read_text(encoding="utf-8", errors="replace"))
    direct: dict[str, str] = {}
    altgr: dict[str, str] = {}
    after: dict[str, str] = {}

    def strings(items: list[Any]) -> str:
        return sanitize_output("".join(item[1] for item in items if isinstance(item, tuple) and item[0] in ("STR", "CHAR")))

    def cond_branches(items: list[Any]) -> tuple[str, list[tuple[str, str]]]:
        default = ""
        replacing: list[tuple[str, str]] = []
        for item in items:
            if not (isinstance(item, list) and item and item[0] == ("SYM", "cond")):
                continue
            for branch in item[1:]:
                if not isinstance(branch, list) or not branch:
                    continue
                test, actions = branch[0], branch[1:]
                if test == ("SYM", "1"):
                    default = strings(actions)
                elif (
                    isinstance(test, list) and len(test) == 3 and test[:2] == [("SYM", "="), ("SYM", "@-1")]
                    and [("SYM", "delete"), ("SYM", "@-1")] in actions
                ):
                    replacing.append((chr(int(test[2][1], 16)), strings(actions)))
        return default, replacing

    def extract_output(items: list[Any]) -> str:
        default, _ = cond_branches(items)
        return strings(items) or default

    for expr in exprs:
        if not isinstance(expr, list) or len(expr) < 2:
            continue
        head = expr[0]
        if not (isinstance(head, tuple) and head == ("SYM", "map")):
            continue
        for sub in expr[1:]:
            if not isinstance(sub, list) or len(sub) < 2:
                continue
            for rule in sub[1:]:
                if not isinstance(rule, list) or len(rule) < 2:
                    continue
                lhs = rule[0]
                key: str | None = None
                if isinstance(lhs, tuple) and lhs[0] == "STR":
                    key = lhs[1]
                elif isinstance(lhs, list) and len(lhs) == 1 and isinstance(lhs[0], tuple) and lhs[0][0] == "SYM":
                    key = lhs[0][1]
                if not key:
                    continue
                out = extract_output(rule[1:])
                if not out:
                    continue
                if key.startswith("G-") and len(key) == 3:
                    altgr.setdefault(key[2], out)
                elif len(key) == 1 and 0x21 <= ord(key) <= 0x7E and key not in direct:
                    direct[key] = out
                    for previous, replacement in cond_branches(rule[1:])[1]:
                        if after.setdefault(previous + out, replacement) != replacement:
                            raise ValueError(f"{mim_path.name}: {previous + out!r} has two replacements")
    return direct, altgr, after


def escape_kb3_attr(val: str) -> str:
    r"""Escape characters that need \u{...} in CLDR Keyboard3 XML attributes."""
    out = []
    for ch in val:
        cp = ord(ch)
        cat = unicodedata.category(ch)
        if (
            ch == "\\"
            or (ch.isspace() and ch != " ")
            or cat.startswith("C")
            or cat.startswith("M")
        ):
            out.append(f"\\u{{{cp:x}}}")
        else:
            out.append(ch)
    return "".join(out)


def is_combining_only(val: str) -> bool:
    return bool(val) and all(unicodedata.category(ch).startswith("M") for ch in val)


def build_layout_xml(
    locale: str,
    display_name: str,
    indicator: str,
    direct: dict[str, str],
    altgr: dict[str, str],
    after: dict[str, str] | None = None,
    full_stop: str = ".",
    script: str = "",
) -> str:
    """Generate a CLDR 49 Keyboard3 touch layout.xml from parsed m17n key mappings.

    A key the source maps in one case types that output on both base and Shift, so both layers
    keep the same positions. A key it maps in neither case (or only to Latin letters, in a layout
    for another script) is left out of both. `after` (previous character + key output ->
    replacement) becomes ordered literal transforms."""
    def types_script(val: str) -> bool:
        return bool(val) and (script == "Latn" or not any(unicodedata.name(ch, "").startswith("LATIN") for ch in val))

    direct = {k: v for k, v in direct.items() if types_script(v)}
    altgr = {k: v for k, v in altgr.items() if types_script(v)}
    # Collect all key definitions; IDs are safe alphanumeric slugs.
    keys_def: list[tuple[str, str, list[str]]] = []
    displays_def: list[tuple[str, str]] = [
        ("shift", "⇧"),
        ("shift-off", "⇧"),
    ]
    used_ids: set[str] = {
        "shift", "shift-off", "delete", "symbols", "globe", "comma", "space", "period", "enter",
    }

    def make_key_id(prefix: str, ch: str) -> str:
        if ch.isalnum():
            kid = f"{prefix}-{ch}"
        else:
            kid = f"{prefix}-u{ord(ch):02x}"
        while kid in used_ids:
            kid += "x"
        used_ids.add(kid)
        return kid

    # Gather extra punctuation/number/AltGr mappings to attach as longPress on rows
    extras_base: list[str] = []
    for k in EXTRA_BASE_KEYS:
        if k in direct and direct[k] not in extras_base:
            extras_base.append(direct[k])
    extras_shift: list[str] = []
    for k in EXTRA_SHIFT_KEYS:
        if k in direct and direct[k] not in extras_shift:
            extras_shift.append(direct[k])
    for k in sorted(altgr):
        v = altgr[k]
        if k.isupper():
            if v not in extras_shift:
                extras_shift.append(v)
        else:
            if v not in extras_base:
                extras_base.append(v)

    # Build base and shift rows.
    def build_layer_rows(rows_spec: list[list[str]], prefix: str, extras: list[str]) -> list[list[str]]:
        layer_rows: list[list[str]] = []
        all_key_ids: list[str] = []
        key_longpress: dict[str, list[str]] = {}
        key_to_map: dict[str, str] = {}
        for row in rows_spec:
            row_ids: list[str] = []
            for k in row:
                val = direct.get(k) or direct.get(k.swapcase())
                if not val:
                    continue
                kid = make_key_id(prefix, k)
                lp: list[str] = []
                if k in altgr and altgr[k] != val:
                    lp.append(altgr[k])
                key_to_map[kid] = val
                key_longpress[kid] = lp
                row_ids.append(kid)
                all_key_ids.append(kid)
            layer_rows.append(row_ids)

        # Distribute remaining extras not already on main keys across longPress slots.
        main_vals = set(key_to_map.values())
        unplaced = [v for v in extras if v not in main_vals]
        if not all_key_ids:
            raise ValueError(f"{display_name}: the source maps no key of the {prefix} layer")
        # Also attach key IDs for longPress outputs
        lp_val_to_id: dict[str, str] = {}
        for idx, val in enumerate(unplaced):
            target_kid = all_key_ids[idx % len(all_key_ids)]
            if val not in key_longpress[target_kid]:
                key_longpress[target_kid].append(val)

        for kid in all_key_ids:
            lp_ids: list[str] = []
            for lp_val in key_longpress[kid]:
                if lp_val not in lp_val_to_id:
                    lpid = f"{prefix}-lp-{len(lp_val_to_id)}"
                    while lpid in used_ids:
                        lpid += "x"
                    used_ids.add(lpid)
                    lp_val_to_id[lp_val] = lpid
                    keys_def.append((lpid, lp_val, []))
                    if is_combining_only(lp_val):
                        displays_def.append((lpid, f"◌{lp_val}"))
                lp_ids.append(lp_val_to_id[lp_val])
            val = key_to_map[kid]
            keys_def.append((kid, val, lp_ids))
            if is_combining_only(val):
                displays_def.append((kid, f"◌{val}"))

        return layer_rows

    base_layer_rows = build_layer_rows(BASE_ROWS, "b", extras_base)
    shift_layer_rows = build_layer_rows(SHIFT_ROWS, "s", extras_shift)

    comma_char = "،" if script == "Arab" else ","
    stop_char = full_stop or "."

    # Construct XML
    root = ET.Element(
        "keyboard3",
        {
            "xmlns": CLDR_KB3_NS,
            "locale": locale,
            "conformsTo": "49",
        },
    )
    ET.SubElement(
        root,
        "info",
        {
            "name": escape_kb3_attr(display_name),
        },
    )
    if after:
        ET.SubElement(root, "settings", {"normalization": "disabled"})
    displays_el = ET.SubElement(root, "displays")
    for kid, disp in displays_def:
        ET.SubElement(displays_el, "display", {"keyId": kid, "display": escape_kb3_attr(disp)})

    keys_el = ET.SubElement(root, "keys")
    for kid, val, lp_ids in keys_def:
        attrs = {"id": kid, "output": escape_kb3_attr(val)}
        if lp_ids:
            attrs["longPressKeyIds"] = " ".join(lp_ids)
        ET.SubElement(keys_el, "key", attrs)
    # Shift, space, punctuation, and platform frame gap keys
    ET.SubElement(keys_el, "key", {"id": "shift", "layerId": "shift", "width": "1.5"})
    ET.SubElement(keys_el, "key", {"id": "shift-off", "layerId": "base", "width": "1.5"})
    ET.SubElement(keys_el, "key", {"id": "delete", "gap": "true", "width": "1.5"})
    ET.SubElement(keys_el, "key", {"id": "symbols", "gap": "true", "width": "1.5"})
    ET.SubElement(keys_el, "key", {"id": "globe", "gap": "true"})
    ET.SubElement(keys_el, "key", {"id": "comma", "output": escape_kb3_attr(comma_char)})
    ET.SubElement(keys_el, "key", {"id": "space", "output": " ", "width": "4"})
    ET.SubElement(keys_el, "key", {"id": "period", "output": escape_kb3_attr(stop_char)})
    ET.SubElement(keys_el, "key", {"id": "enter", "gap": "true", "width": "1.5"})

    layers_el = ET.SubElement(root, "layers", {"formId": "touch"})
    base_el = ET.SubElement(layers_el, "layer", {"id": "base"})
    ET.SubElement(base_el, "row", {"keys": " ".join(base_layer_rows[0])})
    ET.SubElement(base_el, "row", {"keys": " ".join(base_layer_rows[1])})
    ET.SubElement(base_el, "row", {"keys": " ".join(["shift"] + base_layer_rows[2] + ["delete"])})
    ET.SubElement(base_el, "row", {"keys": "symbols globe comma space period enter"})

    shift_el = ET.SubElement(layers_el, "layer", {"id": "shift", "modifiers": "shift"})
    ET.SubElement(shift_el, "row", {"keys": " ".join(shift_layer_rows[0])})
    ET.SubElement(shift_el, "row", {"keys": " ".join(shift_layer_rows[1])})
    ET.SubElement(shift_el, "row", {"keys": " ".join(["shift-off"] + shift_layer_rows[2] + ["delete"])})
    ET.SubElement(shift_el, "row", {"keys": "symbols globe comma space period enter"})

    if after:
        group = ET.SubElement(ET.SubElement(root, "transforms", {"type": "simple"}), "transformGroup")
        for source, replacement in after.items():
            ET.SubElement(group, "transform", {"from": escape_kb3_attr(source), "to": escape_kb3_attr(replacement)})

    ET.indent(root, space="  ")
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + ET.tostring(root, encoding="unicode") + "\n"


# ---------------------------------------------------------------------------
# 1b. Keyman keyboards (.kmn rules + .keyman-touch-layout) -> CLDR Keyboard3 touch layout
# ---------------------------------------------------------------------------

KMN_RULE = re.compile(r"^\+\s*\[(?:(SHIFT)\s+)?(K_\w+)\]\s*>\s*(.+)$")
KMN_ANY = re.compile(r"^\+\s*any\((\w+)\)\s*>\s*index\((\w+)\s*,\s*1\)\s*$")
KMN_STORE = re.compile(r"^store\((\w+)\)\s+(.+)$")


def kmn_output(expr: str) -> str:
    """Decode a .kmn output (quoted strings and U+XXXX tokens), stopping at a `c` comment."""
    out: list[str] = []
    for token in re.findall(r"'[^']*'|\"[^\"]*\"|U\+[0-9A-Fa-f]{4,6}|\S+", expr):
        if token[0] in "'\"":
            out.append(token[1:-1])
        elif token.startswith("U+"):
            out.append(chr(int(token[2:], 16)))
        elif token == "c":
            break
        else:
            raise ValueError(f"unsupported .kmn output token {token!r} in {expr!r}")
    return "".join(out)


def parse_kmn_rules(text: str) -> dict[tuple[str, str], str]:
    """Plain key rules of a Keyman .kmn: (modifier, virtual key) -> output. Deadkey rules are skipped."""
    stores: dict[str, list[str]] = {}
    rules: dict[tuple[str, str], str] = {}
    for line in text.splitlines():
        line = line.strip().lstrip("\ufeff")
        if m := KMN_STORE.match(line):
            ends = re.findall(r"\[(K_\w+)\]|U\+([0-9A-Fa-f]{4,6})", m.group(2))
            if ".." in m.group(2) and len(ends) == 2:
                (k1, u1), (k2, u2) = ends
                if u1 and u2:
                    stores[m.group(1)] = [chr(c) for c in range(int(u1, 16), int(u2, 16) + 1)]
                elif k1[:-1] == k2[:-1] == "K_":
                    stores[m.group(1)] = [f"K_{d}" for d in range(int(k1[-1]), int(k2[-1]) + 1)]
        elif m := KMN_ANY.match(line):
            for key, value in zip(stores[m.group(1)], stores[m.group(2)], strict=True):
                rules[("", key)] = value
        elif (m := KMN_RULE.match(line)) and not m.group(3).startswith("dk("):
            rules[(m.group(1) or "", m.group(2))] = kmn_output(m.group(3))
    return rules


def keyman_touch_layout_xml(
    locale: str, display_name: str, rules: dict[tuple[str, str], str], touch: dict[str, Any]
) -> tuple[str, list[str]]:
    """CLDR 49 Keyboard3 touch layout from a Keyman touch layout whose keys type .kmn rules.

    Returns the XML and the long-press entries left out because their label disagrees with the
    rule their key id types.
    """
    frame_ids = {"K_BKSP": "delete", "K_ENTER": "enter", "K_LOPT": "globe"}
    skipped: list[str] = []

    def output(key: dict[str, Any], layer: str) -> str:
        kid = key["id"]
        if kid.startswith("U_"):
            return "".join(chr(int(h, 16)) for h in kid[2:].split("_"))
        modifier = "SHIFT" if key.get("layer", layer) == "shift" else ""
        value = rules.get((modifier, kid))
        if value is None:
            raise ValueError(f"no .kmn rule types {modifier} {kid}")
        return value

    def label_matches(key: dict[str, Any], value: str) -> bool:
        def plain(t: str) -> str:
            return t.replace(" NJ", "\u200c").replace(" ", "").replace("\u25cc", "")
        return "text" not in key or plain(key["text"]) == plain(value)

    keys_xml: list[dict[str, str]] = []
    displays: list[tuple[str, str]] = []
    layers: list[tuple[str, list[list[str]]]] = []
    for layer in touch["tablet"]["layer"]:
        layer_id = "base" if layer["id"] == "default" else layer["id"]
        rows: list[list[str]] = []
        for r_index, row in enumerate(layer["row"]):
            ids: list[str] = []
            for c_index, key in enumerate(row["key"]):
                kid = key["id"]
                width = f"{int(key.get('width', 100)) / 100:g}"
                if kid in frame_ids:
                    ids.append(frame_ids[kid])
                    continue
                key_id = f"{layer_id}-{r_index}-{c_index}"
                attrs: dict[str, str] = {"id": key_id}
                if width != "1":
                    attrs["width"] = width
                if "nextlayer" in key:
                    target = "base" if key["nextlayer"] == "default" else key["nextlayer"]
                    attrs["layerId"] = target
                    displays.append((key_id, key["text"]))
                elif kid == "K_SPACE":
                    attrs["output"] = " "
                else:
                    value = output(key, layer["id"])
                    if not label_matches(key, value):
                        raise ValueError(f"{kid} is labelled {key.get('text')!r} but types {value!r}")
                    attrs["output"] = escape_kb3_attr(value)
                    if is_combining_only(value):
                        displays.append((key_id, f"◌{value}"))
                    long_ids: list[str] = []
                    for s_index, sk in enumerate(key.get("sk", [])):
                        alternative = output(sk, layer["id"])
                        if not label_matches(sk, alternative):
                            skipped.append(f"{sk.get('text')!r} on {key.get('text')!r} ({sk['id']} types {alternative!r})")
                            continue
                        long_id = f"{key_id}-{s_index}"
                        keys_xml.append({"id": long_id, "output": escape_kb3_attr(alternative)})
                        if is_combining_only(alternative):
                            displays.append((long_id, f"◌{alternative}"))
                        long_ids.append(long_id)
                    if long_ids:
                        attrs["longPressKeyIds"] = " ".join(long_ids)
                keys_xml.append(attrs)
                ids.append(key_id)
            rows.append(ids)
        layers.append((layer_id, rows))

    root = ET.Element("keyboard3", {"xmlns": CLDR_KB3_NS, "locale": locale, "conformsTo": "49"})
    ET.SubElement(root, "info", {"name": escape_kb3_attr(display_name)})
    displays_el = ET.SubElement(root, "displays")
    for key_id, text in displays:
        ET.SubElement(displays_el, "display", {"keyId": key_id, "display": escape_kb3_attr(text)})
    keys_el = ET.SubElement(root, "keys")
    for attrs in keys_xml:
        ET.SubElement(keys_el, "key", attrs)
    for frame_id in frame_ids.values():
        ET.SubElement(keys_el, "key", {"id": frame_id, "gap": "true"})
    layers_el = ET.SubElement(root, "layers", {"formId": "touch"})
    for layer_id, rows in layers:
        layer_el = ET.SubElement(layers_el, "layer", {"id": layer_id})
        for ids in rows:
            ET.SubElement(layer_el, "row", {"keys": " ".join(ids)})
    ET.indent(root, space="  ")
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + ET.tostring(root, encoding="unicode") + "\n", skipped


# ---------------------------------------------------------------------------
# 2. CLDR 49 transforms -> transliteration scheme.json
# ---------------------------------------------------------------------------

def parse_cldr_interindic_xml(xml_path: pathlib.Path) -> dict[int, str]:
    """Parse <Script>-InterIndic.xml returning InterIndic_cp -> native_char."""
    tree = ET.parse(xml_path)
    t_rule = tree.find(".//tRule")
    if t_rule is None or not t_rule.text:
        raise ValueError(f"No <tRule> in {xml_path}")
    ii_to_native: dict[int, str] = {}
    for line in t_rule.text.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or line.startswith("$") or line.startswith("::"):
            continue
        m = re.match(r"^([^<>|→↔\s]+)\s*(?:→|>)\s*(\\u[0-9A-Fa-f]{4})\s*;", line)
        if not m:
            continue
        lhs, rhs = m.group(1), m.group(2)
        # Decode \uXXXX escapes in lhs
        native = re.sub(r"\\u([0-9A-Fa-f]{4})", lambda g: chr(int(g.group(1), 16)), lhs)
        native = native.replace("\\", "")
        if len(native) != 1 or unicodedata.category(native) == "Cn":
            continue
        ii_cp = int(rhs[2:], 16)
        ii_to_native.setdefault(ii_cp, native)
    return ii_to_native


def single_owner_inputs(categories: dict[str, dict[str, list[str]]]) -> None:
    """Refuse a scheme where one input types two outputs of a category: the engine would pick one by code point."""
    for name, mapping in categories.items():
        owners: dict[str, list[str]] = collections.defaultdict(list)
        for output, inputs in mapping.items():
            for typed in inputs:
                owners[typed].append(output)
        clashes = {typed: outs for typed, outs in owners.items() if len(outs) > 1}
        if clashes:
            raise ValueError(f"{name}: inputs typing several outputs: {clashes}")


def build_indic_scheme(cldr_script: str, transforms_dir: pathlib.Path) -> dict[str, Any]:
    """Build a validated TransliterationSchema from CLDR 49 <Script>-InterIndic.xml."""
    xml_path = transforms_dir / f"{cldr_script}-InterIndic.xml"
    ii_to_native = parse_cldr_interindic_xml(xml_path)
    romans = dict(INTERINDIC_ROMANS)
    loose_romans = dict(INTERINDIC_LOOSE)
    script_romans, script_loose = SCRIPT_ROMANS.get(cldr_script, ({}, {}))
    romans.update(script_romans)
    loose_romans.update(script_loose)

    consonants: dict[str, list[str]] = {}
    vowels: dict[str, list[str]] = {}
    vowel_marks: dict[str, list[str]] = {"": ["a"]}
    special_char: dict[str, list[str]] = {}
    digits: dict[str, list[str]] = {}
    loose: dict[str, list[str]] = {}

    seen_outputs: set[str] = set()

    for ii_cp in sorted(ii_to_native):
        native = ii_to_native[ii_cp]
        if not native or native in seen_outputs:
            continue
        roms = [r for r in romans.get(ii_cp, []) if r]
        if not roms:
            continue
        if 0xE005 <= ii_cp <= 0xE014:
            target = vowels
        elif (0xE015 <= ii_cp <= 0xE039) or (0xE058 <= ii_cp <= 0xE05F):
            target = consonants
        elif 0xE03E <= ii_cp <= 0xE04C:
            target = vowel_marks
        elif ii_cp in (0xE001, 0xE002, 0xE003, 0xE03C, 0xE03D, 0xE064, 0xE065):
            target = special_char
        elif 0xE066 <= ii_cp <= 0xE06F:
            target = digits
        else:
            continue
        target[native] = list(roms)
        seen_outputs.add(native)
        others = [r for r in loose_romans.get(ii_cp, []) if r not in roms]
        if others:
            loose[native] = others

    virama = ii_to_native.get(0xE04D, "")
    if not virama:
        # Fallback: standard script virama if InterIndic used a conditional rule
        fallback_virama = {
            "Devanagari": "\u094d", "Bengali": "\u09cd", "Gujarati": "\u0acd",
            "Gurmukhi": "\u0a4d", "Kannada": "\u0ccd", "Malayalam": "\u0d4d",
            "Oriya": "\u0b4d", "Tamil": "\u0bcd", "Telugu": "\u0c4d",
        }
        virama = fallback_virama[cldr_script]

    # Ensure short & long e/o align cleanly with vowel_marks inputs.
    vm_inputs = {r for inputs in vowel_marks.values() for r in inputs}
    for v_out, v_in in list(vowels.items()):
        if v_in[0] not in vm_inputs:
            for alt in v_in[1:]:
                if alt in vm_inputs:
                    vowels[v_out] = [alt] + [x for x in v_in if x != alt]
                    break

    single_owner_inputs({"consonants": consonants, "vowels": vowels, "vowel_marks": vowel_marks,
                         "special_char": special_char, "digits": digits})
    scheme: dict[str, Any] = {
        "consonants": consonants,
        "vowels": vowels,
        "vowel_marks": vowel_marks,
        "special_char": special_char,
        "digits": digits,
        "exceptions": {
            "explicit_holonto": virama,
            "joined_consonants_before": {},
            "joined_consonants_after": {},
            "special_combinations": {},
        },
    }
    if loose:
        scheme["loose"] = loose
    return scheme


def build_urdu_or_arabic_scheme(kind: str, transforms_dir: pathlib.Path) -> dict[str, Any]:
    """Build an Arabic/Urdu phonetic transliteration scheme from CLDR 49 InterIndic-ur.xml & Arabic-Latin.xml."""
    # Parse InterIndic-ur.xml to ground consonant/vowel/digit mappings directly in CLDR 49.
    ur_xml = transforms_dir / "InterIndic-ur.xml"
    tree = ET.parse(ur_xml)
    t_rule = tree.find(".//tRule").text or ""
    ii_to_ur: dict[int, str] = {}
    for line in t_rule.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or line.startswith("$") or line.startswith("::"):
            continue
        m = re.match(r"^\\u([0-9A-Fa-f]{4})\s*(?:→|>)\s*([^;]*?)\s*;", line)
        if not m:
            continue
        ii_cp = int(m.group(1), 16)
        rhs = re.sub(r"\\u([0-9A-Fa-f]{4})", lambda g: chr(int(g.group(1), 16)), m.group(2))
        rhs = re.sub(r"\s+", "", rhs.replace("\\", "").strip("'"))
        rhs = unicodedata.normalize("NFC", rhs)
        if rhs and all(ord(c) >= 0x20 for c in rhs):
            ii_to_ur.setdefault(ii_cp, rhs)

    consonants: dict[str, list[str]] = {}
    vowels: dict[str, list[str]] = {}
    vowel_marks: dict[str, list[str]] = {"": ["a"]}
    special_char: dict[str, list[str]] = {}
    digits: dict[str, list[str]] = {}
    loose: dict[str, list[str]] = {}
    seen_out: set[str] = set()

    def is_consonant(cp: int) -> bool:
        return 0xE015 <= cp <= 0xE039 or 0xE058 <= cp <= 0xE05F

    # Consonants first: Urdu writes the vocalic R/L and some vowels with consonant letters (ر, ل, و, ی),
    # which belong to the consonant they spell.
    for ii_cp in sorted(ii_to_ur, key=lambda cp: (not is_consonant(cp), cp)):
        out = ii_to_ur[ii_cp]
        is_mark = 0xE03E <= ii_cp <= 0xE04C
        # A vowel sign may write the same letter as its independent vowel (ا for both a and aa).
        if not out or (out in vowel_marks if is_mark else out in seen_out) or ii_cp in (0xE00B, 0xE00C, 0xE043, 0xE044):
            continue
        roms = [r for r in INTERINDIC_ROMANS.get(ii_cp, []) if r]
        if not roms:
            continue
        if 0xE005 <= ii_cp <= 0xE014:
            target = vowels
        elif is_consonant(ii_cp):
            target = consonants
        elif 0xE03E <= ii_cp <= 0xE04C:
            target = vowel_marks
        elif 0xE066 <= ii_cp <= 0xE06F:
            target = digits
        elif ii_cp in (0xE001, 0xE002, 0xE003, 0xE064):
            target = special_char
        else:
            continue
        target[out] = list(roms)
        if not is_mark:
            seen_out.add(out)
        others = [r for r in INTERINDIC_LOOSE.get(ii_cp, []) if r not in roms]
        if others:
            loose[out] = others

    # Supplement with Arabic-Latin.xml reverse single-char mappings for core letters (ain, qaf, hamza, etc.)
    ar_xml = transforms_dir / "Arabic-Latin.xml"
    if ar_xml.exists():
        ar_text = ET.parse(ar_xml).find(".//tRule").text or ""
        for line in ar_text.splitlines():
            line = line.strip()
            m = re.match(r"^([^<>→↔\s]+)\s*(?:↔|<>)\s*([^;]+?)\s*;", line)
            if not m:
                continue
            ar_ch = re.sub(r"\\u([0-9A-Fa-f]{4})", lambda g: chr(int(g.group(1), 16)), m.group(1))
            lat_raw = re.sub(r"\$[a-zA-Z0-9_]+", "", m.group(2))
            lat = re.sub(r"\s+", "", lat_raw).lower()
            if len(ar_ch) == 1 and re.fullmatch(r"[a-z]+", lat) and ar_ch not in seen_out and unicodedata.name(ar_ch, "").startswith("ARABIC LETTER"):
                # A letter whose spelling another consonant already types takes the next free
                # spelling with "_" (t_ for ط); the plain spelling stays a loose one.
                taken = {r for inputs in consonants.values() for r in inputs}
                typed = lat
                while typed in taken:
                    typed += "_"
                consonants[ar_ch] = [typed]
                if typed != lat:
                    loose[ar_ch] = [lat]
                seen_out.add(ar_ch)

    if not digits:
        digits = {chr(0x06F0 + i): [str(i)] for i in range(10)}

    single_owner_inputs({"consonants": consonants, "vowels": vowels, "vowel_marks": vowel_marks,
                         "special_char": special_char, "digits": digits})
    scheme: dict[str, Any] = {
        "consonants": consonants,
        "vowels": vowels,
        "vowel_marks": vowel_marks,
        "special_char": special_char,
        "digits": digits,
        "exceptions": {
            "explicit_holonto": "\u0652",
            "joined_consonants_before": {},
            "joined_consonants_after": {},
            "special_combinations": {},
        },
    }
    loose = {out: inputs for out, inputs in loose.items() if any(out in m for m in (consonants, vowels, vowel_marks, special_char))}
    if loose:
        scheme["loose"] = loose
    return scheme


# ---------------------------------------------------------------------------
# 3. Dictionaries (Aksharantar + Tatoeba -> AOSP .combined)
# ---------------------------------------------------------------------------

def load_english_words(pack_sources: pathlib.Path) -> set[str]:
    en_path = pack_sources / "default" / "in.unsigned.dictionary.en" / "words.combined"
    words: set[str] = set()
    if not en_path.exists():
        return words
    with en_path.open("r", encoding="utf-8") as f:
        for line in f:
            if line.startswith(" word="):
                w = line[6:].split(",", 1)[0].strip().lower()
                if w:
                    words.add(w)
    return words


def read_aksharantar(
    zip_path: pathlib.Path,
    target_script: str,
    english_words: set[str],
) -> tuple[collections.Counter[str], collections.Counter[str], dict[str, int]]:
    """Read train+valid splits from an Aksharantar zip, excluding Dakshina & Existing."""
    native_counts: collections.Counter[str] = collections.Counter()
    roman_counts: collections.Counter[str] = collections.Counter()
    source_counts: collections.Counter[str] = collections.Counter()

    with zipfile.ZipFile(zip_path) as zf:
        names = [n for n in zf.namelist() if ("_train." in n or "_valid." in n) and n.endswith(".json")]
        for name in sorted(names):
            with zf.open(name) as fh:
                for raw_line in fh:
                    try:
                        rec = json.loads(raw_line)
                    except Exception:
                        continue
                    src = str(rec.get("source", "")).strip()
                    if src.lower() in ("dakshina", "existing", ""):
                        continue
                    nat = unicodedata.normalize("NFC", str(rec.get("native word", "")).strip())
                    rom = str(rec.get("english word", "")).strip().lower()
                    if not nat or any(c.isspace() for c in nat) or len(nat) > 64:
                        continue
                    if not matches_script(nat, target_script):
                        continue
                    source_counts[src] += 1
                    # Weight curated frequency lists slightly higher than bulk mined pairs
                    weight = 3 if src.lower() == "ak-freq" else 1
                    native_counts[nat] += weight
                    if rom and 2 <= len(rom) <= 32 and rom.isascii() and rom.isalpha() and rom not in english_words:
                        roman_counts[rom] += weight
    return native_counts, roman_counts, dict(source_counts)


def read_tatoeba(
    bz2_path: pathlib.Path,
    target_script: str,
) -> tuple[collections.Counter[str], dict[str, collections.Counter[str]], int]:
    """Extract script-matched words and bigrams from a Tatoeba per-language sentences export."""
    words: collections.Counter[str] = collections.Counter()
    bigrams: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    sent_count = 0
    if not bz2_path.exists():
        return words, bigrams, 0
    with bz2.open(bz2_path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            sent = unicodedata.normalize("NFC", parts[2])
            sent_count += 1
            toks: list[str] = []
            for raw_tok in re.split(r"[^\w\u0900-\u0D7F\u0600-\u06FF\u0F00-\u0FFF\u1C50-\u1C7F\uA800-\uA82F\uABC0-\uABFF\u200C\u200D]+", sent):
                tok = raw_tok.strip("_")
                if target_script == "Latn":
                    tok = tok.lower()
                if tok and len(tok) <= 64 and matches_script(tok, target_script):
                    words[tok] += 1
                    toks.append(tok)
            for a, b in zip(toks, toks[1:]):
                bigrams[a][b] += 1
    return words, bigrams, sent_count


# Word characters plus the Indic blocks' combining signs, which `\w` leaves out (as in read_tatoeba).
WIKI_TOKEN = re.compile(r"[\w\u0900-\u0D7F\u0600-\u06FF\u0F00-\u0FFF\u1C50-\u1C7F\uA800-\uA82F\uABC0-\uABFF\u200C\u200D]+")
WIKI_MIN_COUNT = 2


def read_wikipedia(
    bz2_path: pathlib.Path,
    target_script: str,
) -> tuple[collections.Counter[str], dict[str, collections.Counter[str]], int]:
    """Words and word pairs in the target script from the articles (namespace 0) of a Wikipedia
    pages-articles dump. A word right before ':' is a namespace or link prefix (Category:,
    Template:), not text, and is left out; pairs are adjacent words with only spaces between.
    Words seen fewer than WIKI_MIN_COUNT times (typos, one-off names) are dropped."""
    words: collections.Counter[str] = collections.Counter()
    pairs: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    articles = 0
    in_article = False
    with bz2.open(bz2_path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            ns = re.search(r"<ns>(\d+)</ns>", line)
            if ns:
                in_article = ns.group(1) == "0"
                articles += in_article
                continue
            if "</page>" in line:
                in_article = False
            if not in_article:
                continue
            line = unicodedata.normalize("NFC", line)
            previous, end = None, -1
            for match in WIKI_TOKEN.finditer(line):
                word = match.group().replace("\u200c", "").replace("\u200d", "")
                is_prefix = line[match.end():match.end() + 1] == ":"
                if is_prefix or not (2 <= len(word) <= 64 and matches_script(word, target_script)):
                    previous = None
                    continue
                words[word] += 1
                if previous is not None and line[end:match.start()].strip(" \t") == "" and end < match.start():
                    pairs[previous][word] += 1
                previous, end = word, match.end()
    kept = collections.Counter({w: c for w, c in words.items() if c >= WIKI_MIN_COUNT})
    bigrams = {a: collections.Counter({b: n for b, n in f.items() if b in kept and n >= 2}) for a, f in pairs.items() if a in kept}
    return kept, {a: f for a, f in bigrams.items() if f}, articles


def format_combined(
    tag: str,
    description: str,
    words: collections.Counter[str],
    bigrams: dict[str, collections.Counter[str]] | None = None,
    max_words: int = MAX_NATIVE_WORDS,
) -> tuple[str, float, int, int]:
    """Render an AOSP .combined dictionary file matching tools/packfiles.py conventions."""
    top_words = words.most_common(max_words)
    if not top_words:
        return "", 1.0, 0, 0
    top_set = {w for w, _ in top_words}
    max_count = max(top_words[0][1], 2)
    scale = math.log(max_count) / 255.0

    def quantize(count: int) -> int:
        if count <= 1:
            return 1
        q = int(round(math.log(count) / scale))
        return max(1, min(255, q))

    lines = [f"dictionary=main:{tag},locale={tag},description={description},version=1"]
    bigram_total = 0
    for w, cnt in top_words:
        lines.append(f" word={w},f={quantize(cnt)}")
        if bigrams and bigram_total < MAX_TOTAL_BIGRAMS and w in bigrams:
            for nxt, bcnt in bigrams[w].most_common(MAX_BIGRAMS_PER_WORD):
                if nxt in top_set and bcnt >= 1:
                    lines.append(f"  bigram={nxt},f={quantize(bcnt)}")
                    bigram_total += 1
                    if bigram_total >= MAX_TOTAL_BIGRAMS:
                        break
    return "\n".join(lines) + "\n", scale, len(top_words), bigram_total


# ---------------------------------------------------------------------------
# 4. Emoji annotations (CLDR 49 -> trimmed to emoji-test.txt)
# ---------------------------------------------------------------------------

def load_emoji_test_set(pack_sources: pathlib.Path) -> set[str]:
    et_path = pack_sources / "default" / "in.unsigned.emoji" / "emoji-test.txt"
    emojis: set[str] = set()
    if not et_path.exists():
        return emojis
    for line in et_path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#") or ";" not in line:
            continue
        cps_str = line.split(";", 1)[0].strip()
        cps = [int(x, 16) for x in cps_str.split()]
        seq = "".join(chr(cp) for cp in cps)
        emojis.add(seq)
        emojis.add(seq.replace("\ufe0f", ""))
    return emojis


def trim_annotations(raw: dict[str, Any], top_key: str, valid_emojis: set[str]) -> tuple[dict[str, Any], int]:
    inner = raw[top_key]
    anns = inner["annotations"]
    kept = {k: v for k, v in anns.items() if (k in valid_emojis or k.replace("\ufe0f", "") in valid_emojis)}
    out = {
        top_key: {
            "identity": inner["identity"],
            "annotations": kept,
        }
    }
    return out, len(kept)


# ---------------------------------------------------------------------------
# 5. CLDR numbering pack update (default/in.unsigned.cldr)
# ---------------------------------------------------------------------------

def update_cldr_pack(scratch: pathlib.Path, pack_sources: pathlib.Path) -> dict[str, Any]:
    cldr_dir = pack_sources / "default" / "in.unsigned.cldr"
    manifest_path = cldr_dir / "pack.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))

    all_ns = json.loads((scratch / "numberingSystems.json").read_text(encoding="utf-8"))
    ns_table = all_ns["supplemental"]["numberingSystems"]

    existing_ns_doc = json.loads((cldr_dir / "numberingSystems.json").read_text(encoding="utf-8"))
    kept_ns: dict[str, Any] = dict(existing_ns_doc["supplemental"]["numberingSystems"])

    numbers_dir = cldr_dir / "numbers"
    numbers_dir.mkdir(parents=True, exist_ok=True)
    added_locales: list[str] = []
    needed_ns: set[str] = set(kept_ns.keys())

    for p in sorted((scratch / "cldr-numbers").glob("*.json")):
        loc = p.stem
        raw = json.loads(p.read_text(encoding="utf-8"))
        main = raw.get("main", {})
        if loc not in main:
            continue
        entry = main[loc]
        nums = entry.get("numbers", {})
        default_ns = nums.get("defaultNumberingSystem", "latn")
        other_ns = nums.get("otherNumberingSystems", {})
        native_ns = other_ns.get("native", default_ns)
        # Only include locales whose numbering systems are numeric in CLDR
        if default_ns not in ns_table or ns_table[default_ns].get("_type") != "numeric":
            default_ns = "latn"
        if native_ns not in ns_table or ns_table[native_ns].get("_type") != "numeric":
            native_ns = default_ns
        needed_ns.add(default_ns)
        needed_ns.add(native_ns)

        out_path = numbers_dir / f"{loc}.json"
        if not out_path.exists():
            trimmed = {
                "main": {
                    loc: {
                        "identity": {"language": entry.get("identity", {}).get("language", loc.split("-")[0])},
                        "numbers": {
                            "defaultNumberingSystem": default_ns,
                            "otherNumberingSystems": {"native": native_ns},
                        },
                    }
                }
            }
            write_json(out_path, trimmed)
            added_locales.append(loc)

    # Also add all numeric Indian script numbering systems from CLDR 49
    for ns_id in [
        "arab", "arabext", "beng", "cakm", "deva", "gujr", "guru", "knda", "latn",
        "mlym", "mtei", "olck", "orya", "saur", "shrd", "sora", "takr", "tamldec",
        "telu", "tibt", "tirh", "wara", "gong", "gonm", "modi", "newa", "nagm", "sind",
    ]:
        if ns_id in ns_table and ns_table[ns_id].get("_type") == "numeric":
            needed_ns.add(ns_id)

    new_ns_map = {k: ns_table[k] for k in sorted(needed_ns) if k in ns_table}
    existing_ns_doc["supplemental"]["numberingSystems"] = new_ns_map
    write_json(cldr_dir / "numberingSystems.json", existing_ns_doc)

    # Refresh pack.json files list
    rel_files = []
    for fp in sorted(cldr_dir.rglob("*")):
        if fp.is_file() and fp.name != "pack.json":
            rel_files.append(fp.relative_to(cldr_dir).as_posix())
    manifest["version"] = pack_version(manifest["id"])
    manifest["attribution"] = (
        "CLDR 49 numberingSystems and numbers data for English and Indian languages. "
        "Unicode License v3 (LICENSE)."
    )
    manifest["files"] = file_manifest_entries(cldr_dir, rel_files)
    write_json(manifest_path, manifest)
    return {
        "numbering_systems": len(new_ns_map),
        "total_number_locales": len(list(numbers_dir.glob("*.json"))),
        "added_locales": added_locales,
    }


# ---------------------------------------------------------------------------
# Main build orchestrator
# ---------------------------------------------------------------------------

INSCRIPT_DESCRIPTION = "The standard Indian typing layout, as on desktop keyboards."


def short_name(cfg: dict[str, Any]) -> str:
    """The language's name in descriptions (Kashmiri for Kashmiri (Devanagari))."""
    return cfg.get("short_name", cfg["name"])


def written(cfg: dict[str, Any]) -> str:
    """What a phonetic style produces: "Marathi script", or "Kashmiri in Devanagari"."""
    return cfg.get("written", f"{short_name(cfg)} script")


def style_description(cfg: dict[str, Any], lcfg: dict[str, Any]) -> str:
    if "description" in lcfg:
        return lcfg["description"]
    if lcfg["style"] == "inscript":
        return INSCRIPT_DESCRIPTION
    return f"{cfg['letters']} letters right on the keys."


def layout_description(cfg: dict[str, Any], lcfg: dict[str, Any]) -> str:
    if "layout_description" in lcfg:
        return lcfg["layout_description"]
    if lcfg["style"] == "inscript":
        return f"{short_name(cfg)} InScript keys adapted for touch."
    return f"{cfg['letters']} letters laid out for touch typing."


def write_keyman_layout_pack(
    scratch: pathlib.Path, extras_dir: pathlib.Path, cfg: dict[str, Any], lcfg: dict[str, Any], sources_doc: dict[str, Any]
) -> str:
    """A layout pack from a pinned Keyman keyboard (MIT): its touch layout typing its .kmn rules."""
    source = sources_doc["keyman_keyboards"]
    keyboard = lcfg["keyman"]
    pinned = source["keyboards"][keyboard]
    cache = scratch / "keyman" / keyboard
    for name, meta in pinned["files"].items():
        data = (cache / name).read_bytes()
        if sha256_bytes(data) != meta["sha256"] or len(data) != meta["size"]:
            raise ValueError(f"{cache / name} does not match tools/data/indian/sources.json")
    rules = parse_kmn_rules((cache / f"{keyboard}.kmn").read_text(encoding="utf-8-sig"))
    touch = json.loads((cache / f"{keyboard}.keyman-touch-layout").read_text(encoding="utf-8-sig"))
    lang, script = cfg["language"], cfg["script"]
    display = style_names.layout_name(cfg["name"], lcfg["way"])
    xml_str, skipped = keyman_touch_layout_xml(f"{lang}-{script}", display, rules, touch)

    pack_id = f"in.unsigned.layout.{cfg['id']}.{lcfg['style']}"
    pdir = extras_dir / pack_id
    if pdir.exists():
        shutil.rmtree(pdir)
    pdir.mkdir(parents=True)
    (pdir / "layout.xml").write_text(xml_str, encoding="utf-8")
    shutil.copyfile(cache / f"{keyboard}.kmn", pdir / "source.kmn")
    shutil.copyfile(cache / f"{keyboard}.keyman-touch-layout", pdir / "source.keyman-touch-layout")
    shutil.copyfile(cache / "LICENSE.md", pdir / "LICENSE.md")
    url = f"{source['repository']}/tree/{source['revision']}/{pinned['path']}"
    prov = [
        f"# Provenance: {pack_id}",
        "",
        f"Converted from the Keyman keyboard `{keyboard}` {pinned['version']} by {pinned['author']} ({url}),",
        f"licence {pinned['license']} (`LICENSE.md`). Complete upstream sources: `source.kmn` (key rules) and",
        "`source.keyman-touch-layout` (phone/tablet layout). `layout.xml` keeps the touch layout's pages,",
        "rows, widths and long presses; every key types the output its `.kmn` rule gives.",
    ]
    if skipped:
        prov += ["", "Long presses left out because their label differs from what their key types:", ""]
        prov += [f"- {entry}" for entry in skipped]
    (pdir / "PROVENANCE.md").write_text("\n".join(prov) + "\n", encoding="utf-8")
    files = ["layout.xml", "source.kmn", "source.keyman-touch-layout", "LICENSE.md", "PROVENANCE.md"]
    manifest = {
        "format_version": 2,
        "id": pack_id,
        "kind": "keyboard_layout",
        "version": pack_version(pack_id),
        "name": display,
        "description": layout_description(cfg, lcfg),
        "language": lang,
        "script": script,
        "license": pinned["license"],
        "attribution": f"Keyman keyboard {keyboard} {pinned['version']} by {pinned['author']} (keymanapp/keyboards {source['revision'][:12]}), {pinned['license']}",
        "engine": {"abi": 1},
        "files": file_manifest_entries(pdir, files),
        "layout": {
            "input": "direct",
            "role": "letters",
            "frame": {
                "delete": {"action": "delete", "label": "⌫"},
                "enter": {"action": "enter", "label": "↵"},
                "globe": {"action": "next_input_method", "label": "🌐"},
            },
        },
    }
    write_json(pdir / "pack.json", manifest)
    return pack_id


def build_all(scratch: pathlib.Path, pack_sources: pathlib.Path) -> dict[str, Any]:
    langs_doc = json.loads((DATA_DIR / "languages.json").read_text(encoding="utf-8"))
    sources_doc = json.loads((DATA_DIR / "sources.json").read_text(encoding="utf-8"))
    extras_dir = pack_sources / "extras"
    extras_dir.mkdir(parents=True, exist_ok=True)

    english_words = load_english_words(pack_sources)
    valid_emojis = load_emoji_test_set(pack_sources)

    # Reference license files from existing packs / m17n-db
    unicode_license = (pack_sources / "default" / "in.unsigned.emoji.annotations.hi" / "LICENSE").read_text(encoding="utf-8")
    m17n_copying = (scratch / "m17n-db" / "COPYING").read_bytes()

    cldr_summary = update_cldr_pack(scratch, pack_sources)

    report: dict[str, Any] = {
        "cldr": cldr_summary,
        "languages": {},
        "packs_created": [],
    }

    for cfg in langs_doc["languages"]:
        if cfg.get("bundled"):
            continue
        lid = cfg["id"]
        lang = cfg["language"]
        script = cfg["script"]
        name = cfg["name"]
        native_name = cfg["native_name"]
        short_label = cfg["short_label"]
        full_stop = cfg.get("full_stop")
        latin_native = bool(cfg.get("latin_native", False))

        lang_rec: dict[str, Any] = {
            "language": lang,
            "script": script,
            "name": name,
            "packs": [],
            "counts": {},
        }

        built_layouts: list[tuple[dict[str, Any], str]] = []  # (layout config, pack_id)
        translit_pack_id: str | None = None
        native_dict_id: str | None = None
        latin_dict_id: str | None = None
        emoji_pack_id: str | None = None

        # ---- A. Native / InScript layout packs ----
        for lcfg in cfg.get("layouts", []):
            style = lcfg["style"]
            display = style_names.layout_name(name, lcfg["way"])
            if "keyman" in lcfg:
                pack_id = write_keyman_layout_pack(scratch, extras_dir, cfg, lcfg, sources_doc)
                built_layouts.append((lcfg, pack_id))
                lang_rec["packs"].append(pack_id)
                report["packs_created"].append(pack_id)
                continue
            mim_name = lcfg["mim"]
            mim_path = scratch / "m17n-db" / "MIM" / mim_name
            if not mim_path.exists():
                continue
            direct, altgr, after = parse_mim_keymap(mim_path)
            if len(direct) < 15:
                continue

            pack_id = f"in.unsigned.layout.{lid}.{style}"
            pdir = extras_dir / pack_id
            if pdir.exists():
                shutil.rmtree(pdir)
            pdir.mkdir(parents=True, exist_ok=True)

            kb_locale = f"{lang}-{script}" if "-" not in lang else lang
            xml_str = build_layout_xml(
                kb_locale, display, short_label, direct, altgr, after, full_stop=full_stop or ".", script=script
            )
            (pdir / "layout.xml").write_text(xml_str, encoding="utf-8")
            shutil.copy2(mim_path, pdir / "source.mim")
            (pdir / "COPYING").write_bytes(m17n_copying)
            prov = (
                f"# Provenance: {pack_id}\n\n"
                f"Derived from m17n-db `{mim_name}` (revision `{sources_doc['m17n_db']['revision']}`).\n"
                f"Upstream repository: {sources_doc['m17n_db']['repository']}\n"
                f"Licence: GNU Lesser General Public License v2.1 or later (`LGPL-2.1-or-later`).\n"
                f"Complete upstream source preserved in `source.mim`; licence text in `COPYING`.\n"
                f"Adapted into a CLDR 49 Keyboard3 touch layout (`layout.xml`) with {len(direct)} base/shift mappings and {len(altgr)} AltGr mappings.\n"
            )
            (pdir / "PROVENANCE.md").write_text(prov, encoding="utf-8")

            files = ["layout.xml", "source.mim", "COPYING", "PROVENANCE.md"]
            manifest = {
                "format_version": 2,
                "id": pack_id,
                "kind": "keyboard_layout",
                "version": pack_version(pack_id),
                "name": display,
                "description": layout_description(cfg, lcfg),
                "language": lang,
                "script": script,
                "license": "LGPL-2.1-or-later",
                "attribution": f"m17n-db ({mim_name}, rev {sources_doc['m17n_db']['revision'][:12]}), LGPL-2.1-or-later",
                "engine": {"abi": 1},
                "files": file_manifest_entries(pdir, files),
                "layout": {
                    "input": "direct",
                    "role": "letters",
                    "frame": {
                        "delete": {"action": "delete", "label": "⌫"},
                        "enter": {"action": "enter", "label": "↵"},
                        "globe": {"action": "next_input_method", "label": "🌐"},
                        "symbols": {"action": "symbols", "label": "?123"},
                    },
                },
            }
            write_json(pdir / "pack.json", manifest)
            built_layouts.append((lcfg, pack_id))
            lang_rec["packs"].append(pack_id)
            lang_rec["counts"][f"layout_{style}_keys"] = len(direct) + len(altgr)
            report["packs_created"].append(pack_id)

        # ---- B. Phonetic transliteration pack ----
        tcfg = cfg.get("transliteration")
        if tcfg:
            transforms_dir = scratch / "cldr-transforms"
            if tcfg["type"] == "indic":
                scheme = build_indic_scheme(tcfg["cldr_script"], transforms_dir)
                src_desc = f"CLDR 49 {tcfg['cldr_script']}-InterIndic.xml + InterIndic-Latin.xml"
            else:
                scheme = build_urdu_or_arabic_scheme(tcfg["type"], transforms_dir)
                src_desc = "CLDR 49 InterIndic-ur.xml + Arabic-Latin.xml"

            pack_id = f"in.unsigned.transliteration.{lid}"
            pdir = extras_dir / pack_id
            if pdir.exists():
                shutil.rmtree(pdir)
            pdir.mkdir(parents=True, exist_ok=True)
            write_json(pdir / "scheme.json", scheme)
            (pdir / "LICENSE").write_text(unicode_license, encoding="utf-8")
            prov = (
                f"# Provenance: {pack_id}\n\n"
                f"Derived from Unicode CLDR 49 transforms (`{src_desc}`, commit `{sources_doc['cldr_transforms']['commit']}`).\n"
                f"Licence: Unicode License v3 (`Unicode-3.0`).\n"
            )
            (pdir / "PROVENANCE.md").write_text(prov, encoding="utf-8")
            files = ["scheme.json", "LICENSE", "PROVENANCE.md"]
            manifest = {
                "format_version": 2,
                "id": pack_id,
                "kind": "transliteration",
                "version": pack_version(pack_id),
                "name": f"{name} phonetic transliteration",
                "description": f"Turns English letters into {written(cfg)} as you type.",
                "language": lang,
                "script": script,
                "license": "Unicode-3.0",
                "attribution": f"Unicode CLDR 49 ({src_desc}), Unicode-3.0",
                "engine": {"abi": 1},
                "files": file_manifest_entries(pdir, files),
            }
            write_json(pdir / "pack.json", manifest)
            translit_pack_id = pack_id
            lang_rec["packs"].append(pack_id)
            lang_rec["counts"]["translit_consonants"] = len(scheme["consonants"])
            lang_rec["counts"]["translit_vowels"] = len(scheme["vowels"])
            report["packs_created"].append(pack_id)

        # ---- C. Native & Romanized dictionary packs ----
        native_words: collections.Counter[str] = collections.Counter()
        roman_words: collections.Counter[str] = collections.Counter()
        native_bigrams: dict[str, collections.Counter[str]] = {}
        ak_sources: dict[str, int] = {}
        tat_sents = 0

        ak_code = cfg.get("aksharantar")
        if ak_code:
            zp = scratch / "aksharantar" / f"{ak_code}.zip"
            if zp.exists():
                ak_nat, ak_rom, ak_sources = read_aksharantar(zp, script, english_words)
                native_words.update(ak_nat)
                roman_words.update(ak_rom)

        tat_code = cfg.get("tatoeba")
        if tat_code:
            tp = scratch / "tatoeba" / f"{tat_code}_sentences.tsv.bz2"
            if tp.exists():
                t_words, t_bigrams, tat_sents = read_tatoeba(tp, script)
                # Weight real sentence corpus occurrences so common function words rank cleanly
                for w, c in t_words.items():
                    native_words[w] += c * 2
                native_bigrams = t_bigrams

        wiki_code = cfg.get("wikipedia")
        wiki_articles = 0
        if wiki_code:
            wiki = sources_doc["wikipedia"]
            pinned = wiki["files"][wiki_code]
            wp = scratch / "wikipedia" / pinned["path"]
            data = wp.read_bytes() if wp.exists() else b""
            if sha256_bytes(data) != pinned["sha256"] or len(data) != pinned["size"]:
                raise ValueError(f"{wp} does not match tools/data/indian/sources.json; download {pinned['url']}")
            w_words, w_bigrams, wiki_articles = read_wikipedia(wp, script)
            native_words.update(w_words)
            for first, followers in w_bigrams.items():
                native_bigrams.setdefault(first, collections.Counter()).update(followers)

        # Below MIN_DICTIONARY_WORDS no word list is built and the styles name none, so apps
        # say they have no word suggestions.
        if len(native_words) >= MIN_DICTIONARY_WORDS:
            pack_id = f"in.unsigned.dictionary.{lid}"
            pdir = extras_dir / pack_id
            if pdir.exists():
                shutil.rmtree(pdir)
            pdir.mkdir(parents=True, exist_ok=True)
            combined_txt, scale, n_words, n_bigrams = format_combined(
                lang, f"{name} dictionary", native_words, native_bigrams, MAX_NATIVE_WORDS
            )
            (pdir / "words.combined").write_text(combined_txt, encoding="utf-8")

            lic_parts: list[str] = []
            attr_parts: list[str] = []
            prov_lines = [f"# Provenance: {pack_id}", ""]
            if ak_sources:
                has_manual = any(s.lower().startswith("ak-") for s in ak_sources)
                lic_parts.append("CC-BY-4.0" if has_manual else "CC0-1.0")
                attr_parts.append(
                    f"AI4Bharat Aksharantar ({ak_code}.zip, rev {sources_doc['aksharantar']['revision'][:12]}, Dakshina & Existing excluded)"
                )
                prov_lines.append(
                    f"- **AI4Bharat Aksharantar** (`{ak_code}.zip`, rev `{sources_doc['aksharantar']['revision']}`): "
                    f"train+valid splits, Dakshina & Existing excluded. Sources kept: {json.dumps(ak_sources, sort_keys=True)}."
                )
            if tat_sents > 0 and native_bigrams is not None:
                lic_parts.append("LicenseRef-CC-BY-2.0-FR")
                attr_parts.append(f"Tatoeba ({tat_code}, snapshot {sources_doc['tatoeba']['snapshot_date']})")
                prov_lines.append(
                    f"- **Tatoeba** (`{tat_code}_sentences.tsv.bz2`, snapshot `{sources_doc['tatoeba']['snapshot_date']}`): "
                    f"{tat_sents} sentences, LicenseRef-CC-BY-2.0-FR."
                )
            if wiki_articles > 0:
                wiki = sources_doc["wikipedia"]
                pinned = wiki["files"][wiki_code]
                lic_parts.append("CC-BY-SA-4.0")
                attr_parts.append(f"{pinned['wiki']} ({pinned['url']}), Wikipedia contributors, CC BY-SA 4.0")
                prov_lines.append(
                    f"- **{pinned['wiki']}** (`{pinned['path']}`, sha256 `{pinned['sha256']}`): word and word-pair "
                    f"counts from {wiki_articles} articles (words seen at least {WIKI_MIN_COUNT} times), "
                    "Wikipedia contributors, CC-BY-SA-4.0. Share-alike: this list is a registry pack, never bundled."
                )
            prov_lines.append(f"\nBuilt dictionary: {n_words} words, {n_bigrams} bigrams.")
            (pdir / "PROVENANCE.md").write_text("\n".join(prov_lines) + "\n", encoding="utf-8")

            spdx = " AND ".join(dict.fromkeys(lic_parts))
            files = ["words.combined", "PROVENANCE.md"]
            manifest = {
                "format_version": 2,
                "id": pack_id,
                "kind": "dictionary",
                "version": pack_version(pack_id),
                "name": f"{name} dictionary",
                "description": f"{short_name(cfg)} words for suggestions and autocorrect.",
                "language": lang,
                "script": script,
                "license": spdx,
                "attribution": "; ".join(attr_parts),
                "engine": {"abi": 1},
                "dictionary": {"frequency_scale": scale},
                "files": file_manifest_entries(pdir, files),
            }
            write_json(pdir / "pack.json", manifest)
            native_dict_id = pack_id
            lang_rec["packs"].append(pack_id)
            lang_rec["counts"]["native_dict_words"] = n_words
            lang_rec["counts"]["native_dict_bigrams"] = n_bigrams
            report["packs_created"].append(pack_id)

        if (not latin_native) and len(roman_words) >= 25:
            pack_id = f"in.unsigned.dictionary.{lid}.latin"
            pdir = extras_dir / pack_id
            if pdir.exists():
                shutil.rmtree(pdir)
            pdir.mkdir(parents=True, exist_ok=True)
            combined_txt, scale, n_words, _ = format_combined(
                f"{lang}-Latn", f"{name} romanized dictionary", roman_words, None, MAX_ROMAN_WORDS
            )
            (pdir / "words.combined").write_text(combined_txt, encoding="utf-8")
            has_manual = any(s.lower().startswith("ak-") for s in ak_sources)
            spdx = "CC-BY-4.0" if has_manual else "CC0-1.0"
            prov = (
                f"# Provenance: {pack_id}\n\n"
                f"Derived from AI4Bharat Aksharantar (`{ak_code}.zip`, rev `{sources_doc['aksharantar']['revision']}`), "
                f"train+valid splits, Dakshina and Existing excluded, English words filtered against `in.unsigned.dictionary.en`.\n"
                f"Sources kept: {json.dumps(ak_sources, sort_keys=True)}.\n"
                f"Built romanized dictionary: {n_words} words.\n"
            )
            (pdir / "PROVENANCE.md").write_text(prov, encoding="utf-8")
            dict_meta: dict[str, Any] = {"frequency_scale": scale}
            if "spelling_key" in cfg:
                dict_meta["spelling_key"] = cfg["spelling_key"]
            files = ["words.combined", "PROVENANCE.md"]
            manifest = {
                "format_version": 2,
                "id": pack_id,
                "kind": "dictionary",
                "version": pack_version(pack_id),
                "name": f"{name} (Romanized) dictionary",
                "description": f"{short_name(cfg)} words in English letters for suggestions and autocorrect.",
                "language": lang,
                "script": "Latn",
                "license": spdx,
                "attribution": f"AI4Bharat Aksharantar ({ak_code}.zip, rev {sources_doc['aksharantar']['revision'][:12]}), {spdx}",
                "engine": {"abi": 1},
                "dictionary": dict_meta,
                "files": file_manifest_entries(pdir, files),
            }
            write_json(pdir / "pack.json", manifest)
            latin_dict_id = pack_id
            lang_rec["packs"].append(pack_id)
            lang_rec["counts"]["latin_dict_words"] = n_words
            report["packs_created"].append(pack_id)

        # ---- D. Emoji annotations pack ----
        emoji_loc = cfg.get("emoji_locale")
        if emoji_loc:
            base_p = scratch / "cldr-annotations" / f"{emoji_loc}_base.json"
            der_p = scratch / "cldr-annotations" / f"{emoji_loc}_derived.json"
            if base_p.exists() and der_p.exists():
                base_raw = json.loads(base_p.read_text(encoding="utf-8"))
                der_raw = json.loads(der_p.read_text(encoding="utf-8"))
                base_trim, n_base = trim_annotations(base_raw, "annotations", valid_emojis)
                der_trim, n_der = trim_annotations(der_raw, "annotationsDerived", valid_emojis)
                if n_base + n_der > 0:
                    pack_id = f"in.unsigned.emoji.annotations.{lid}"
                    pdir = extras_dir / pack_id
                    if pdir.exists():
                        shutil.rmtree(pdir)
                    pdir.mkdir(parents=True, exist_ok=True)
                    write_json(pdir / "annotations.json", base_trim)
                    write_json(pdir / "annotationsDerived.json", der_trim)
                    (pdir / "LICENSE").write_text(unicode_license, encoding="utf-8")
                    files = ["annotations.json", "annotationsDerived.json", "LICENSE"]
                    manifest = {
                        "format_version": 2,
                        "id": pack_id,
                        "kind": "emoji_annotations",
                        "version": pack_version(pack_id),
                        "name": f"{name} emoji annotations",
                        "description": f"Find emoji by typing their {short_name(cfg)} names.",
                        "language": lang,
                        "script": script,
                        "license": "Unicode-3.0",
                        "attribution": f"Unicode CLDR 49 (cldr-json {sources_doc['cldr_json']['commit'][:12]}), Unicode-3.0",
                        "engine": {"abi": 1},
                        "requires": [{"id": "in.unsigned.emoji", "version": "^1.0.0"}],
                        "files": file_manifest_entries(pdir, files),
                    }
                    write_json(pdir / "pack.json", manifest)
                    emoji_pack_id = pack_id
                    lang_rec["packs"].append(pack_id)
                    lang_rec["counts"]["emoji_base"] = n_base
                    lang_rec["counts"]["emoji_derived"] = n_der
                    report["packs_created"].append(pack_id)

        # ---- E. Input method packs ----
        def write_input_pack(
            variant: str,
            im_name: str,
            im_script: str,
            layout_id: str,
            translit_id: str | None,
            dict_id: str | None,
            stop_char: str | None,
            description: str,
            example: dict[str, str],
            secondary_dicts: list[str] | None = None,
        ) -> None:
            pack_id = f"in.unsigned.input.{lid}.{variant}"
            pdir = extras_dir / pack_id
            if pdir.exists():
                shutil.rmtree(pdir)
            pdir.mkdir(parents=True, exist_ok=True)
            requires: list[dict[str, Any]] = [{"id": layout_id, "version": "^1.0.0"}]
            im_cfg: dict[str, Any] = {
                "name": im_name,
                "short_label": short_label if im_script == script else lang.split("-")[0].upper(),
                "layout": layout_id,
            }
            if translit_id:
                im_cfg["transliteration"] = translit_id
                requires.append({"id": translit_id, "version": "^1.0.0"})
            if dict_id:
                im_cfg["dictionary"] = dict_id
                requires.append({"id": dict_id, "version": "^1.0.0", "optional": True})
            if secondary_dicts:
                sec = [d for d in secondary_dicts if d != dict_id]
                if sec:
                    im_cfg["secondary_dictionaries"] = sec
                    for sd in sec:
                        requires.append({"id": sd, "version": "^1.0.0", "optional": True})
            if stop_char:
                im_cfg["full_stop"] = stop_char
            im_cfg["example"] = example
            manifest = {
                "format_version": 2,
                "id": pack_id,
                "kind": "input_method",
                "version": pack_version(pack_id),
                "name": im_name,
                "description": description,
                "language": lang,
                "script": im_script,
                "license": "MIT",
                "attribution": "Unsigned Labs",
                "engine": {"abi": 1},
                "requires": requires,
                "input_method": im_cfg,
                "files": [],
            }
            write_json(pdir / "pack.json", manifest)
            lang_rec["packs"].append(pack_id)
            report["packs_created"].append(pack_id)

        # Phonetic input method (uses qwerty + transliteration + native dict)
        if translit_pack_id:
            write_input_pack(
                "phonetic",
                style_names.style_name(name, "Phonetic"),
                script,
                "in.unsigned.layout.qwerty",
                translit_pack_id,
                native_dict_id,
                full_stop,
                f"Type how it sounds in English letters. You get {written(cfg)}.",
                {"input": cfg["example"]["typed"], "output": cfg["example"]["native"]},
            )

        # Native / InScript layout input method(s)
        for lcfg, layout_pid in built_layouts:
            write_input_pack(
                lcfg["style"],
                style_names.style_name(name, lcfg["way"]),
                script,
                layout_pid,
                None,
                native_dict_id,
                full_stop,
                style_description(cfg, lcfg),
                {"output": cfg["example"]["native"]},
            )

        # Romanized input method (uses qwerty + .latin dict + English secondary dict)
        if latin_dict_id:
            write_input_pack(
                "latin",
                style_names.style_name(name, "English letters"),
                "Latn",
                "in.unsigned.layout.qwerty",
                None,
                latin_dict_id,
                ".",
                f"For chatting in romanized {short_name(cfg)}. Your text stays in English letters.",
                {"output": cfg["example"]["chat"]},
                secondary_dicts=["in.unsigned.dictionary.en"],
            )
        elif latin_native and native_dict_id:
            write_input_pack(
                "latin",
                style_names.style_name(name, "English letters"),
                "Latn",
                "in.unsigned.layout.qwerty",
                None,
                native_dict_id,
                ".",
                f"Type {short_name(cfg)} on English letter keys, with {short_name(cfg)} word suggestions.",
                {"output": cfg["example"]["chat"]},
                secondary_dicts=["in.unsigned.dictionary.en"],
            )

        report["languages"][lid] = lang_rec

    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Indian language packs for Keyboard by Unsigned.")
    parser.add_argument("--scratch", type=pathlib.Path, default=DEFAULT_SCRATCH)
    parser.add_argument("--pack-sources", type=pathlib.Path, default=DEFAULT_PACK_SOURCES)
    parser.add_argument("--report", type=pathlib.Path, default=None)
    args = parser.parse_args()

    report = build_all(args.scratch, args.pack_sources)
    if args.report:
        write_json(args.report, report)
    print(
        f"Updated in.unsigned.cldr: {report['cldr']['numbering_systems']} numbering systems, "
        f"{report['cldr']['total_number_locales']} locales (+{len(report['cldr']['added_locales'])} added)"
    )
    print(f"Generated {len(report['packs_created'])} packs across {len(report['languages'])} language entries:")
    for lid, rec in report["languages"].items():
        print(f"  {lid:10s} ({rec['language']}/{rec['script']}): {len(rec['packs'])} packs | {rec['counts']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
