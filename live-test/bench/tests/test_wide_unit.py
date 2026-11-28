"""Unit tests of bench/wide.py: the names of the wide question set and its conventions file.

The tests read the tracked file wide-conventions.txt. A file of another form is a temporary file.
"""
import os
import shutil
import tempfile
import unittest

from bench import qfiles, sets, wide


class ConventionsTest(unittest.TestCase):
    def test_the_tracked_file_is_version_6_with_eight_sentences(self):
        version, paragraph, sentences = wide.conventions()
        self.assertEqual(6, version)
        self.assertEqual(8, len(sentences))
        self.assertEqual(8, len(set(sentences)))
        self.assertTrue(paragraph.startswith("Conventions:\n- Only code that is in this repository is part of the "
                                             "answer. "))
        self.assertTrue(paragraph.endswith("\n- Give each line one time."))
        self.assertEqual(7, len(paragraph.split("\n")))
        self.assertEqual("Answer with the declaration line of each such function or method: the line that holds its "
                         "name. For a function with no name, give the line where it starts.", sentences[0])
        self.assertTrue(sentences[7].startswith("Answer with the line of each place where such a value starts: "))

    def test_a_file_of_another_form_is_a_value_error(self):
        d = tempfile.mkdtemp(prefix="wide-test-")
        self.addCleanup(shutil.rmtree, d)
        path = os.path.join(d, "conventions.txt")
        with open(wide.CONVENTIONS_FILE, encoding="utf-8") as f:
            good = f.read()
        for what, text in (("no version line", good.split("\n\n", 1)[1]),
                           ("a version that is no number", good.replace("version 6", "version six", 1)),
                           ("an empty sentence line", good.rstrip("\n") + "\n\n"),
                           ("a paragraph of another start", good.replace("Conventions:", "Rules:", 1))):
            with self.subTest(what):
                with open(path, "w", encoding="utf-8") as f:
                    f.write(text)
                with self.assertRaises(ValueError) as caught:
                    wide.conventions(path)
                self.assertIn(path, str(caught.exception))

    def test_is_wide(self):
        self.assertTrue(wide.is_wide({"family": "trace"}))
        for key in ({"family": "refs"}, {}, [], None, {"family": None}):
            self.assertFalse(wide.is_wide(key), key)

    def test_the_names_of_the_wide_set(self):
        self.assertEqual(("trace", "overrides", "writers", "origins", "wrapper", "dispatch", "taint", "config"),
                         wide.FAMILIES)
        self.assertEqual(("go", "python", "java", "kotlin", "typescript", "javascript", "php", "rust"), wide.LANGS)
        self.assertTrue(set(wide.FAMILIES).isdisjoint(sets.FAMILIES))
        self.assertNotIn(wide.SAMPLE, sets.SAMPLES)
        self.assertTrue(set(wide.EXTRA_FIELDS).isdisjoint(qfiles.KEY_FIELDS))


if __name__ == "__main__":
    unittest.main()
