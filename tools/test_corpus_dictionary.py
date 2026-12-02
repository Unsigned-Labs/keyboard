"""Corpus word-list generators (tools/corpora.py, build-corpus-dictionary.py, build-english-dictionary.py)
on synthetic text: made-up sentences and words, no language data."""
import bz2
import importlib.util
import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import corpora  # noqa: E402


def load(name, file):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(file))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


corpus = load("build_corpus_dictionary", "build-corpus-dictionary.py")
english = load("build_english_dictionary", "build-english-dictionary.py")


class HeldOutTests(unittest.TestCase):
    def test_tatoeba_sentences_split_into_training_and_held_out_by_id(self):
        rows = "".join(f"{i}\teng\tsentence {i}\tuser\t2020-01-01\t2020-01-01\n" for i in range(1, 11))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "eng.tsv.bz2"
            path.write_bytes(bz2.compress(rows.encode()))
            self.assertEqual(list(corpora.tatoeba_sentences(path, held_out=True)), ["sentence 5", "sentence 10"])
            self.assertEqual(len(list(corpora.tatoeba_sentences(path))), 8)

    def test_a_document_is_held_out_by_its_id_alone(self):
        ids = [f"doc-{i}" for i in range(400)]
        held = [i for i in ids if corpora.held_out_document(i)]
        self.assertEqual(held, [i for i in ids if corpora.held_out_document(i)])
        self.assertTrue(5 <= len(held) <= 40, len(held))

    def test_english_tokens_lower_case_and_keep_apostrophes_inside_words(self):
        self.assertEqual(corpora.english_tokens("I don’t know, Bob's 'dog'."), ["i", "don't", "know", "bob's", "dog"])


class CorpusDictionaryTests(unittest.TestCase):
    def test_a_line_repeated_across_documents_counts_once(self):
        # Site boilerplate (a portal's self-description under every article) is one line many times.
        texts = ["নদী কথা\nসাইট বৰ্ণনা", "  সাইট বৰ্ণনা \nনদী", "\n\nসাইট বৰ্ণনা"]
        self.assertEqual(list(corpora.distinct_lines(texts)), ["নদী কথা", "সাইট বৰ্ণনা", "নদী"])

    def test_tatoeba_stand_in_names_are_neither_words_nor_in_pairs(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rows = "".join(f"{i}\tasm\t{s}\tu\t-\t-\n" for i, s in enumerate(
                ["মই টমক কথা কৈছো", "মই কথা কৈছো", "টমে কথা কয়", "মই টমক মাতিলো"], start=1))
            tatoeba = tmp / "asm.tsv.bz2"
            tatoeba.write_bytes(bz2.compress(rows.encode()))
            words, pair_counts = corpus.raw_counts("as", [], tatoeba, tmp / "cache", "k")
            self.assertEqual(words["tatoeba"], {"মই": 3, "কথা": 3, "কৈছো": 2, "কয়": 1, "মাতিলো": 1})
            pairs = pair_counts({"মই", "কথা", "কৈছো", "কয়", "মাতিলো", "টমক"}, "d")["tatoeba"]
            # টমক is a listed word (news text has it) but not counted in Tatoeba, and breaks মই টমক কথা.
            self.assertEqual(pairs, {("মই", "কথা"): 1, ("কথা", "কৈছো"): 2, ("কথা", "কয়"): 1})

    def test_a_small_source_counts_as_its_share_of_the_total(self):
        mixed = corpus.weighted({"a": 90, "b": 10}, {"b": 1}, 0.5)
        # The extra source is scaled to as many uses as the main one (100): b = 10 + 100.
        self.assertEqual(dict(mixed), {"a": 90.0, "b": 110.0})

    def test_without_an_extra_source_counts_stay(self):
        self.assertEqual(dict(corpus.weighted({"a": 3}, {}, 0.25)), {"a": 3.0})

    def test_pairs_keep_the_most_frequent_followers_per_word_and_in_all(self):
        pairs = {("a", "b"): 5, ("a", "c"): 9, ("a", "d"): 1, ("b", "c"): 7}
        self.assertEqual(corpus.top_pairs(pairs, per_word=2, total=10), {"a": {"c": 9, "b": 5}, "b": {"c": 7}})
        self.assertEqual(corpus.top_pairs(pairs, per_word=2, total=2), {"a": {"c": 9}, "b": {"c": 7}})


class EnglishTests(unittest.TestCase):
    def test_pairs_are_adjacent_listed_words_with_only_spaces_between(self):
        sentences = ["Tom likes red apples.", "red apples, red pears", "I like red  apples"]
        counts = english.sentence_pairs(sentences, {"likes", "like", "red", "apples", "pears", "i", "tom"}, {"tom"})
        self.assertEqual(dict(counts), {("likes", "red"): 1, ("red", "apples"): 3, ("red", "pears"): 1, ("i", "like"): 1, ("like", "red"): 1})

    def test_pair_counts_fit_the_word_range_in_order(self):
        fitted = english.fitted_pairs({("a", "b"): 1000, ("a", "c"): 10, ("b", "c"): 100, ("c", "a"): 1}, 50)
        # log 1000 -> log 50: 10 = 1000^(1/3) -> 50^(1/3) = 3.7, 100 -> 50^(2/3) = 13.6; 1 is below
        # the minimum of 2 uses.
        self.assertEqual(fitted, {"a": {"b": 50, "c": 4}, "b": {"c": 14}})

    def test_only_single_listed_words_are_flagged_offensive(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "list"
            path.write_text("badword\ntwo words\nUnlisted\nBadder\n", encoding="utf-8")
            self.assertEqual(english.offensive_words(path, {"badword", "badder", "two", "words"}), {"badword", "badder"})


if __name__ == "__main__":
    unittest.main()
