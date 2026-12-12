"""Romanized (Latin-script) word lists for Assamese, Bengali and Hindi.

People write these languages in Latin letters in chats ("kemon acho", "kya kar rahe ho"). This
module builds such a word list from data we already have and data with a licence we can ship:

- a small native -> Latin spelling model learned from AI4Bharat Aksharantar word pairs (only the
  sources whose licence allows it, see tools/data/romanized/sources.json),
- the native-script dictionary pack (which words exist and how common they are),
- word pairs counted in the same Wikipedia dump (for next-word prediction).

The model is a joint alignment model: every native character (a nukta stays with its consonant)
is aligned to 0-4 Latin letters by EM, then the Latin spelling of a character is predicted from
its native neighbours (backing off to fewer neighbours). A consonant's chunk includes its inherent
vowel, so "where the hidden a/o is said" is learned from the pairs, not written as rules here.
Decoding gives the n most likely spellings with probabilities, which become spelling variants
weighted by the native word's frequency.

Only the Python standard library is used, so the generator runs anywhere the other tools run.
"""

import bz2
import collections
import json
import math
import re
import unicodedata
import zipfile

MAX_CHUNK = 4
NUKTA = "\u09bc\u093c"
LATIN_WORD = re.compile(r"[a-z]+")


VOWEL_LETTERS = "aeiou"


def is_consonant(unit):
    """A consonant letter (name LETTER <consonant>A, e.g. KA, RRA, KHANDA TA), not a vowel or sign."""
    name = unicodedata.name(unit[0], "")
    if " LETTER " not in name:
        return False
    word = name.split(" LETTER ", 1)[1].split()[0]
    return len(word) >= 2 and word.endswith("A") and word[0] not in "AEIOU"


def _fits(unit, chunk):
    """A consonant is spelled with at least one letter and its chunk starts with a consonant
    letter, so the vowel said after it (written or inherent) always ends its own chunk: kam is
    ka|m, never k|am as well (that mix decodes to doubled vowels, laam) and never |kam."""
    return not is_consonant(unit) or (chunk != "" and chunk[0] not in VOWEL_LETTERS)


def units(native):
    """Native word -> characters, with a nukta kept on the character before it."""
    out = []
    for c in native:
        if c in NUKTA and out:
            out[-1] += c
        elif c in "\u200c\u200d":
            continue
        else:
            out.append(c)
    return out


def read_aksharantar(path, language, split, sources, with_source=False):
    """(native, latin) pairs (+ source with `with_source`) of one split from an Aksharantar
    language ZIP (e.g. asm.zip).

    Keeps the listed sources only, NFC-normalises the native word and keeps Latin words of
    lower-case ASCII letters."""
    name = f"{language}_{split}.json"
    pairs = []
    with zipfile.ZipFile(path) as archive:
        with archive.open(name) as f:
            for line in f:
                record = json.loads(line)
                if record["source"] not in sources:
                    continue
                latin = record["english word"].strip().lower()
                native = unicodedata.normalize("NFC", record["native word"].strip())
                if native and LATIN_WORD.fullmatch(latin):
                    pairs.append((native, latin, record["source"]) if with_source else (native, latin))
    return pairs


def _logsumexp(a, b):
    if a == -math.inf:
        return b
    if b == -math.inf:
        return a
    m = max(a, b)
    return m + math.log(math.exp(a - m) + math.exp(b - m))


class Model:
    """P(latin chunk | native character in context), learned from word pairs."""

    def __init__(self, tables, contexts=3):
        # tables[level][context key] = {chunk: count}; level 0 = the character alone.
        self.tables = tables
        self.contexts = contexts

    # ---- training -------------------------------------------------------------------------

    @classmethod
    def train(cls, pairs, iterations=4):
        """EM over all alignments, then context counts from the best alignment of each pair."""
        prob = collections.defaultdict(lambda: 1e-3)  # (unit, chunk) -> P(chunk | unit)
        data = [(units(n), latin) for n, latin in pairs]
        data = [(u, latin) for u, latin in data if u and len(latin) <= MAX_CHUNK * len(u)]
        for _ in range(iterations):
            expected = collections.defaultdict(float)
            for u, latin in data:
                _expect(u, latin, prob, expected)
            totals = collections.defaultdict(float)
            for (unit, _), value in expected.items():
                totals[unit] += value
            new = collections.defaultdict(lambda: 1e-9)
            for (unit, chunk), value in expected.items():
                new[(unit, chunk)] = value / totals[unit]
            prob = new
        tables = [collections.defaultdict(collections.Counter) for _ in range(4)]
        for u, latin in data:
            chunks = _viterbi(u, latin, prob)
            if chunks is None:
                continue
            for i, chunk in enumerate(chunks):
                for level, key in enumerate(_contexts(u, i)):
                    tables[level][key][chunk] += 1
        return cls([{k: dict(v) for k, v in table.items()} for table in tables])

    # ---- decoding -------------------------------------------------------------------------

    def chunk_probabilities(self, u, i):
        """Interpolated (Witten-Bell) P(chunk) for character i of units u."""
        dist = {}
        for level, key in enumerate(_contexts(u, i)):
            counts = self.tables[level].get(key)
            if not counts:
                continue
            total = sum(counts.values())
            types = len(counts)
            # The least specific level known keeps all its mass; more specific ones share it.
            weight = total / (total + types) if dist else 1.0
            merged = {chunk: weight * n / total for chunk, n in counts.items()}
            for chunk, p in dist.items():
                merged[chunk] = merged.get(chunk, 0.0) + (1 - weight) * p
            dist = merged
        return dist

    def romanize(self, native, n=5, beam=24, allowed=None):
        """The n most likely Latin spellings of a native word, with probabilities (summing to
        at most 1). Characters the model never saw give no result. `allowed` ({character: set of
        letters}) says which letters a consonant's spelling may start with (see `consonant_letters`)."""
        u = units(unicodedata.normalize("NFC", native))
        hyps = [("", 0.0)]
        for i in range(len(u)):
            dist = self.chunk_probabilities(u, i)
            letters = (allowed or {}).get(u[i])
            if letters:
                dist = {chunk: p for chunk, p in dist.items() if chunk[:1] in letters}
            if not dist:
                return []
            options = sorted(dist.items(), key=lambda kv: (-kv[1], kv[0]))[:6]
            expanded = collections.defaultdict(lambda: -math.inf)
            for text, score in hyps:
                for chunk, p in options:
                    if p <= 0:
                        continue
                    key = text + chunk
                    expanded[key] = _logsumexp(expanded[key], score + math.log(p))
            hyps = sorted(expanded.items(), key=lambda kv: (-kv[1], kv[0]))[:beam]
        hyps = [(text, math.exp(score)) for text, score in hyps if text]
        return hyps[:n]

    def score(self, native, latin):
        """P(latin | native) summed over every way of splitting `latin` into one chunk per
        character (0 when no split fits the model)."""
        u = units(unicodedata.normalize("NFC", native))
        if not u:
            return 0.0
        fwd = {0: 1.0}
        for i in range(len(u)):
            dist = self.chunk_probabilities(u, i)
            nxt = collections.defaultdict(float)
            for j, p0 in fwd.items():
                for k in range(0, min(MAX_CHUNK, len(latin) - j) + 1):
                    chunk = latin[j:j + k]
                    p = dist.get(chunk, 0.0)
                    if p > 0:
                        nxt[j + k] += p0 * p
            fwd = nxt
            if not fwd:
                return 0.0
        return fwd.get(len(latin), 0.0)

    # ---- persistence ----------------------------------------------------------------------

    def to_json(self):
        return {"format": 1, "tables": [{"\u0001".join(k): v for k, v in t.items()} for t in self.tables]}

    @classmethod
    def from_json(cls, data):
        return cls([{tuple(k.split("\u0001")): v for k, v in t.items()} for t in data["tables"]])


def _contexts(u, i):
    """Context keys from least to most specific: char; char+next; prev+char+next; +next-next."""
    prev = u[i - 1] if i > 0 else "^"
    nxt = u[i + 1] if i + 1 < len(u) else "$"
    nxt2 = u[i + 2] if i + 2 < len(u) else "$"
    return [(u[i],), (u[i], nxt), (prev, u[i], nxt), (prev, u[i], nxt, nxt2)]


def _expect(u, latin, prob, expected):
    """Add the expected chunk counts of one pair (forward-backward over all alignments)."""
    n, m = len(u), len(latin)
    fwd = [[-math.inf] * (m + 1) for _ in range(n + 1)]
    fwd[0][0] = 0.0
    for i in range(n):
        row, nxt = fwd[i], fwd[i + 1]
        for j in range(m + 1):
            if row[j] == -math.inf:
                continue
            for k in range(0, min(MAX_CHUNK, m - j) + 1):
                if not _fits(u[i], latin[j:j + k]):
                    continue
                p = prob[(u[i], latin[j:j + k])]
                nxt[j + k] = _logsumexp(nxt[j + k], row[j] + math.log(p))
    total = fwd[n][m]
    if total == -math.inf:
        return
    bwd = [[-math.inf] * (m + 1) for _ in range(n + 1)]
    bwd[n][m] = 0.0
    for i in range(n - 1, -1, -1):
        for j in range(m + 1):
            best = -math.inf
            for k in range(0, min(MAX_CHUNK, m - j) + 1):
                after = bwd[i + 1][j + k]
                if after == -math.inf or not _fits(u[i], latin[j:j + k]):
                    continue
                best = _logsumexp(best, math.log(prob[(u[i], latin[j:j + k])]) + after)
            bwd[i][j] = best
    for i in range(n):
        for j in range(m + 1):
            if fwd[i][j] == -math.inf:
                continue
            for k in range(0, min(MAX_CHUNK, m - j) + 1):
                after = bwd[i + 1][j + k]
                if after == -math.inf or not _fits(u[i], latin[j:j + k]):
                    continue
                chunk = latin[j:j + k]
                post = fwd[i][j] + math.log(prob[(u[i], chunk)]) + after - total
                if post > -30:
                    expected[(u[i], chunk)] += math.exp(post)


def _viterbi(u, latin, prob):
    n, m = len(u), len(latin)
    best = [[(-math.inf, None)] * (m + 1) for _ in range(n + 1)]
    best[0][0] = (0.0, None)
    for i in range(n):
        for j in range(m + 1):
            score = best[i][j][0]
            if score == -math.inf:
                continue
            for k in range(0, min(MAX_CHUNK, m - j) + 1):
                if not _fits(u[i], latin[j:j + k]):
                    continue
                s = score + math.log(prob[(u[i], latin[j:j + k])])
                if s > best[i + 1][j + k][0]:
                    best[i + 1][j + k] = (s, k)
    if best[n][m][0] == -math.inf:
        return None
    chunks, j = [], m
    for i in range(n, 0, -1):
        k = best[i][j][1]
        chunks.append(latin[j - k:j])
        j -= k
    return chunks[::-1]


def consonant_letters(scheme, spelling_key):
    """{native consonant: Latin letters its spelling may start with}: the first letters our own
    phonetic scheme types it with (lower-cased), plus the letters the spelling key treats as the
    same (w/v, z/j...). Aksharantar's mined pairs contain many English loan words (क -> c in
    "case", "commit"); without this the model would spell native words the English way (कैसे ->
    case). Vowels and signs are not limited: people drop or vary them freely."""
    same = collections.defaultdict(set)
    for source, target in spelling_key.get("rules", []):
        a, b = source.strip("^$")[:1], target[:1]
        if a and b:
            same[a].add(b)
            same[b].add(a)
    letters = {}
    for native, inputs in scheme.get("consonants", {}).items():
        if len(native) == 1 or (len(native) == 2 and native[1] in NUKTA):
            first = {text[0].lower() for text in inputs if text and text[0].isalpha()}
            for letter in list(first):
                first |= same[letter]
            letters[native] = first
    for native in list(letters):
        if len(native) == 2:  # a nukta letter may also be typed as its base letter
            letters[native] |= letters.get(native[0], set())
    return letters


# ---- word list ------------------------------------------------------------------------------

ATTESTED_SHARE = 0.7
PLAUSIBLE = 1e-3
LABEL_PLAUSIBLE = 0.1
ENGLISH_KEEP = 0.1


def spellings(model, native, attested=(), n=5, keep=0.2, limit=3, allowed=None, avoid=frozenset(), mined=(),
              labels=(), preserve_best=False):
    """Latin spellings of a native word with their share of its uses (summing to 1).

    Attested spellings share ATTESTED_SHARE equally; model spellings within `keep` x the best
    guess fill up to `limit` spellings and share the rest in proportion to their probabilities
    (all of it when nothing is attested). `attested` are spellings people typed (Aksharantar's
    manually collected pairs) and are always kept. `mined` are spellings from automatically
    aligned pairs and name labels, which are often paired with the wrong word (को -> "haque",
    a Wikidata label): they count as attested only when the model gives them at least PLAUSIBLE
    x the probability of its best guess. `labels` (Wikidata name labels) mostly spell surnames and
    places that share the word's letters (को -> "haque", लेकर -> "laker"); the model, trained on
    them, still reads those at a few thousandths of its best guess, so a label counts only at
    LABEL_PLAUSIBLE x the best guess or more. Model spellings in `avoid` (English words: a guessed
    `theyre` or `bengla` reads as English, not as the native word) are left out; attested ones
    are kept. Guesses below ENGLISH_KEEP x the best guess don't stand in for left-out English
    ones; when nothing else is left, the best guess is kept even if it is English."""
    ranked = model.romanize(native, n=n, allowed=allowed)
    top = ranked[0][1] if ranked else 0.0
    attested = list(dict.fromkeys(
        list(attested)
        + [s for s in mined if top and model.score(native, s) >= PLAUSIBLE * top]
        + [s for s in labels if top and model.score(native, s) >= LABEL_PLAUSIBLE * top]))
    # An English homograph is not evidence against the best native reading. Still exclude
    # secondary English guesses and mined/name-label contamination as before.
    best_spelling = ranked[0][0] if ranked and preserve_best else None
    guesses = [(s, p) for s, p in ranked if s not in attested
               and (s not in avoid or s == best_spelling) and p >= ENGLISH_KEEP * top]
    if not guesses and not attested:
        # Every likely spelling is an English word (मैं: main, man, men): keep the best one rather
        # than one the model barely believes in ("mn").
        guesses = [(s, p) for s, p in ranked[:1] if s not in attested]
    best = guesses[0][1] if guesses else 0
    guesses = [(s, p) for s, p in guesses if p >= keep * best][:max(0, max(limit, len(attested)) - len(attested))]
    if not guesses and not attested:
        return {}
    guessed = sum(p for _, p in guesses)
    rest = 1.0 - ATTESTED_SHARE if attested else 1.0
    if not guesses:
        rest, guessed = 0.0, 1.0
    shares = {s: (1.0 - rest) / len(attested) for s in attested}
    shares.update({s: rest * p / guessed for s, p in guesses})
    return with_short_vowels(shares, avoid)


SHORT_VOWEL_SHARE = 0.4


def with_short_vowels(shares, avoid=frozenset()):
    """Add the spelling of the most common one with doubled vowels written once (aapuni ->
    apuni, khaana -> khana), as people type in chats and Aksharantar's annotators rarely do; it
    takes SHORT_VOWEL_SHARE of that spelling's share. Nothing changes if it is already listed."""
    best = max(shares.items(), key=lambda kv: (kv[1], kv[0]))[0]
    short = re.sub(r"([aeiou])\1+", r"\1", best)
    if short == best or short in shares or short in avoid:
        return shares
    shares = dict(shares)
    shares[short] = shares[best] * SHORT_VOWEL_SHARE
    shares[best] -= shares[short]
    return shares


def romanized_words(model, native_counts, attested, limit_for=lambda rank: 3, mined=None, labels=None, variants=None, **options):
    """{latin word: count} and {native word: its most common latin spelling}.

    `limit_for(rank)` caps the spellings kept for the rank-th most frequent native word."""
    words = collections.Counter()
    canonical = {}
    ranked = sorted(native_counts.items(), key=lambda kv: (-kv[1], kv[0]))
    for rank, (native, count) in enumerate(ranked):
        shares = spellings(model, native, attested.get(native, ()), limit=limit_for(rank),
                           mined=(mined or {}).get(native, ()), labels=(labels or {}).get(native, ()), **options)
        if not shares:
            continue
        canonical[native] = max(shares.items(), key=lambda kv: (kv[1], kv[0]))[0]
        if variants is not None:
            variants[native] = shares
        for spelling, share in shares.items():
            words[spelling] += max(1, round(count * share))
    return dict(words), canonical


def project_pairs(native_pairs, canonical, per_word=32, total=60000, variants=None):
    """Native word pairs -> pairs of their most common Latin spellings (top followers per word,
    most frequent first, at most `total` pairs)."""
    projected = collections.Counter()
    for (first, second), count in native_pairs.items():
        a, b = canonical.get(first), canonical.get(second)
        if a and b:
            projected[(a, b)] += count
    by_first = collections.defaultdict(list)
    for (a, b), count in projected.items():
        by_first[a].append((count, b))
    kept = []
    for a, followers in by_first.items():
        followers.sort(key=lambda cb: (-cb[0], cb[1]))
        kept += [(count, a, b) for count, b in followers[:per_word]]
    kept.sort(key=lambda t: (-t[0], t[1], t[2]))
    out = collections.defaultdict(dict)
    for count, a, b in kept[:total]:
        out[a][b] = count
    if variants is None:
        return {a: dict(f) for a, f in out.items()}
    # The limit applies to semantic pair contexts, not copies of their input spellings.
    # Expand after selection so frequent aliases cannot evict unrelated contexts. Split
    # counts by the preceding spelling's share to combine ambiguous homographs honestly.
    expanded = collections.defaultdict(collections.Counter)
    for (first, second), count in native_pairs.items():
        a, b = canonical.get(first), canonical.get(second)
        if a not in out or b not in out[a]:
            continue
        for spelling, share in variants.get(first, {a: 1.0}).items():
            expanded[spelling][b] += max(1, round(count * share))
    return {a: dict(sorted(f.items(), key=lambda kv: (-kv[1], kv[0]))[:per_word]) for a, f in expanded.items()}


def count_pairs(lines, token, normalize, vocabulary, prune_at=4_000_000):
    """Counts of adjacent word pairs (only whitespace between them) where both words are in
    `vocabulary`. Pairs seen once are dropped when the table grows past `prune_at` so a large
    dump fits in memory; frequent pairs are unaffected."""
    counts = collections.Counter()
    gap = re.compile(r"[ \t]+")
    for line in lines:
        previous, end = None, -1
        for match in token.finditer(line):
            word = normalize(match.group())
            joined = previous is not None and gap.fullmatch(line[end:match.start()] or "x") is not None
            if word in vocabulary:
                if joined:
                    counts[previous + "\t" + word] += 1
                previous = word
            else:
                previous = None
            end = match.end()
        if len(counts) > prune_at:
            counts = collections.Counter({k: v for k, v in counts.items() if v > 1})
    return {tuple(k.split("\t")): v for k, v in counts.items()}


def dump_lines(path):
    with bz2.open(path, "rt", encoding="utf-8", errors="ignore") as f:
        yield from f
