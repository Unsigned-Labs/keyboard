"""Reading the licensed text corpora the word-list generators count in, with a fixed held-out part.

- Sangraha (AI4Bharat, CC BY 4.0), the `verified` web documents (news and other websites checked
  by people; its PDF/OCR documents are left out: OCR errors become words). Parquet files: needs
  pyarrow (`pip install pyarrow`), imported only when a Sangraha file is read.
- Tatoeba sentence exports (CC BY 2.0 FR): short everyday sentences, the most conversational
  licensed text there is for these languages.

Held out (never counted by a generator, only by tools/eval-language-data.py): Sangraha documents
whose SHA-256 of the doc_id starts with a byte divisible by 20 (5 %), Tatoeba sentences whose id
is divisible by 5 (20 %).
"""

import bz2
import hashlib
import re

SANGRAHA_TYPES = ("web",)
# Tatoeba's example sentences use Tom and Mary as stand-in names in a large share of sentences, and
# translations keep them (with case endings); counted, they would be among the most common words
# and follow almost every verb. (Hindi मेरी is also "my", so only मैरी is left out there.)
TATOEBA_PLACEHOLDERS = {
    "en": {"tom", "mary"},
    "as": {"টম", "টমে", "টমৰ", "টমক", "টমেও", "টমেই", "টমো", "টমলৈ", "টমৰেই", "টমকেই",
           "মেৰী", "মেৰীয়ে", "মেৰীক", "মেৰীৰ", "মেৰীতকৈ", "মেৰীলৈ"},
    "bn": {"টম", "টমের", "টমকে", "টমও", "টমই", "টমকেই", "মেরি", "মেরির", "মেরিকে"},
    "hi": {"टॉम", "टॉमने", "मैरी"},
}


def held_out_document(doc_id: str) -> bool:
    return hashlib.sha256(doc_id.encode("utf-8")).digest()[0] % 20 == 0


def held_out_sentence(sentence_id: int) -> bool:
    return sentence_id % 5 == 0


def distinct_lines(texts):
    """The stripped non-empty lines of `texts`, each distinct line once: a line repeated across
    documents is site boilerplate (a portal's self-description under every article), not use."""
    seen = set()
    for text in texts:
        for line in text.split("\n"):
            line = line.strip()
            if not line:
                continue
            digest = hashlib.blake2b(line.encode("utf-8"), digest_size=12).digest()
            if digest not in seen:
                seen.add(digest)
                yield line


def sangraha_documents(paths, held_out=False):
    """Texts of the web documents in Sangraha parquet files: the training part, or with
    `held_out` the held-out part."""
    for path in paths:
        try:
            import pyarrow.parquet as pq
        except ImportError:
            raise SystemExit("reading Sangraha parquet files needs pyarrow: pip install pyarrow")
        for batch in pq.ParquetFile(path).iter_batches(columns=["doc_id", "type", "text"], batch_size=2048):
            data = batch.to_pydict()
            for doc_id, kind, text in zip(data["doc_id"], data["type"], data["text"]):
                if kind in SANGRAHA_TYPES and held_out_document(doc_id) == held_out:
                    yield text


def tatoeba_sentences(path, held_out=False):
    """Sentences of a Tatoeba per-language export (`<id>\\t<lang>\\t<text>...`, .tsv.bz2)."""
    with bz2.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            fields = line.rstrip("\n").split("\t")
            if len(fields) >= 3 and fields[0].isdigit() and held_out_sentence(int(fields[0])) == held_out:
                yield fields[2]


ENGLISH_WORD = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*")


def english_tokens(text):
    """Lower-cased English words of a sentence, typographic apostrophes as `'`."""
    return [m.group().lower().replace("’", "'") for m in ENGLISH_WORD.finditer(text)]
