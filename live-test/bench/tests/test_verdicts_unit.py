"""Unit tests of bench/verdicts.py: the loader, the check and the command of the verdict files.

A temporary keys folder holds one key and the empty folder `verdicts/`. QfilesTest uses the data root of
test_qfiles_unit, and TrackedVerdictsTest checks the tracked folder.
"""
import contextlib
import io
import json
import os
import shutil
import tempfile
import unittest
from unittest import mock

from bench import qfiles, verdicts
from bench.tests import test_qfiles_unit

KEY = {"question": "demo-trace-a",
       "answer": {"required": ["a.go:3"], "forbidden": ["a.go:5"], "not_counted": ["a.go:8"]}}


class VerdictsTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.mkdtemp(prefix="verdicts-test-")
        self.addCleanup(shutil.rmtree, d)
        self.keys = os.path.join(d, "keys")
        self.folder = os.path.join(self.keys, "verdicts")
        os.makedirs(self.folder)
        self.put_key("demo-trace-a", json.dumps(KEY, indent=2) + "\n")
        self.sha = verdicts.key_sha256("demo-trace-a", self.keys)

    def put_key(self, name, text):
        with open(os.path.join(self.keys, name + ".json"), "w", encoding="utf-8") as f:
            f.write(text)

    def v(self, line, kind, verdict="agent error", reason="The line is test code.", sha=None, question="demo-trace-a"):
        return {"question": question, "line": line, "kind": kind, "verdict": verdict, "reason": reason,
                "key_sha256": sha or self.sha}

    def put(self, *items, name="demo-trace-a.jsonl"):
        with open(os.path.join(self.folder, name), "w", encoding="utf-8") as f:
            f.write("".join((json.dumps(item) if isinstance(item, dict) else item) + "\n" for item in items))

    def cli(self, *argv):
        out = io.StringIO()
        with mock.patch.object(verdicts, "VERDICTS", self.folder), mock.patch.object(qfiles, "KEYS", self.keys), \
                contextlib.redirect_stdout(out):
            code = verdicts.main(list(argv))
        return code, out.getvalue().splitlines()

    def test_a_correct_file_has_no_problem_and_loads(self):
        good = [self.v("a.go:3", "missed"), self.v("a.go:5", "forbidden", "key error"),
                self.v("b.go:9", "not_in_key", "open", "The task does not say if `b.go:9` counts. Both readings hold.")]
        self.put(*good)
        self.assertEqual([], verdicts.problems(self.folder, self.keys))
        self.assertEqual({("a.go:3", "missed"): good[0], ("a.go:5", "forbidden"): good[1],
                          ("b.go:9", "not_in_key"): good[2]}, verdicts.load("demo-trace-a", self.folder))
        self.assertEqual({}, verdicts.load("demo-other", self.folder))

    def test_load_of_a_line_that_is_no_json_object(self):
        self.put(self.v("a.go:3", "missed"), "[1]")
        path = os.path.join(self.folder, "demo-trace-a.jsonl")
        with self.assertRaises(ValueError) as caught:
            verdicts.load("demo-trace-a", self.folder)
        self.assertEqual(f"{path}:2: no JSON object", str(caught.exception))

    def test_load_of_a_line_whose_line_is_no_text_or_whose_kind_is_wrong(self):
        path = os.path.join(self.folder, "demo-trace-a.jsonl")
        no_line = {k: x for k, x in self.v("a.go:3", "missed").items() if k != "line"}
        cases = [(self.v(["a.go:3"], "missed"), "the line is no text"),
                 (self.v({"a.go": 3}, "missed"), "the line is no text"),
                 (no_line, "the line is no text"),
                 (self.v("a.go:3", ["missed"]), "the kind ['missed'] is not one of missed, forbidden, not_in_key"),
                 (self.v("a.go:3", {"k": 1}), "the kind {'k': 1} is not one of missed, forbidden, not_in_key"),
                 (self.v("a.go:3", "false"), "the kind 'false' is not one of missed, forbidden, not_in_key")]
        for item, reason in cases:
            with self.subTest(reason=reason, item=item):
                self.put(self.v("a.go:5", "forbidden"), item)
                with self.assertRaises(ValueError) as caught:
                    verdicts.load("demo-trace-a", self.folder)
                self.assertEqual(f"{path}:2: {reason}", str(caught.exception))

    def test_each_bad_line_gives_one_problem(self):
        v, at = self.v, "verdicts/demo-trace-a.jsonl"
        cases = [(["{not json"], f"{at}:1: no JSON object"),
                 ([v("a.go:3", "missed"), "", v("a.go:5", "forbidden")], f"{at}:2: no JSON object"),
                 ([{k: x for k, x in v("a.go:3", "missed").items() if k != "reason"}],
                  f"{at}:1: the fields are not question, line, kind, verdict, reason, key_sha256"),
                 ([v("a.go:3", "missed", question="demo-other")],
                  f"{at}:1: the question is demo-other, not the file name"),
                 ([v("a.go", "missed")], f"{at}:1: the line 'a.go' does not match {qfiles.ENTRY.pattern}"),
                 ([v("a.go:3", "false")], f"{at}:1: the kind 'false' is not one of missed, forbidden, not_in_key"),
                 ([v("a.go:3", "missed", "agent")],
                  f"{at}:1: the verdict 'agent' is not one of agent error, key error, open"),
                 ([v("a.go:3", "missed", reason="One. Two. Three.")],
                  f"{at}:1: the reason is not one or two sentences"),
                 ([v("a.go:3", "missed", reason="No end")], f"{at}:1: the reason is not one or two sentences"),
                 # a code span that is no name, path, position, signature or command
                 ([v("a.go:3", "missed", reason="The line tests `1 + 2 * 3 > 6` first.")],
                  f"{at}:1: the reason: the code span `1 + 2 * 3 > 6` is no name, path, position, signature or "
                  "command"),
                 ([v("a.go:3", "missed", sha="x")],
                  f"{at}:1: the key_sha256 is no SHA-256 (64 hexadecimal digits in lowercase)"),
                 ([v("a.go:3", "missed"), v("a.go:3", "missed", "open")],
                  f"{at}:2: a second verdict for a.go:3 (missed)"),
                 ([v("a.go:5", "missed")],
                  f"{at}:1: the kind missed does not fit the class of a.go:5 in the present key"),
                 ([v("b.go:1", "not_in_key"), v("a.go:3", "missed")],
                  f"{at}: the verdicts are not sorted by path, line and kind")]
        for lines, problem in cases:
            with self.subTest(problem):
                self.put(*lines)
                self.assertEqual([problem], verdicts.problems(self.folder, self.keys))

    def test_a_verdict_of_another_key_state_has_no_class_check(self):
        self.put(self.v("a.go:5", "missed", sha="0" * 64))
        self.assertEqual([], verdicts.problems(self.folder, self.keys))

    def test_a_file_with_no_key_or_another_name(self):
        self.put(self.v("a.go:3", "missed", question="demo-gone"), name="demo-gone.jsonl")
        self.put("x", name="notes.txt")
        self.assertEqual(["verdicts/demo-gone.jsonl: no key of the question",
                          "verdicts/notes.txt: no verdict file (<question>.jsonl)"],
                         verdicts.problems(self.folder, self.keys))

    def test_a_key_that_is_no_json_stops_only_the_check_of_its_file(self):
        self.put(self.v("a.go:3", "missed"))
        self.put_key("demo-trace-a", "{not json")
        self.put_key("demo-trace-b", json.dumps(dict(KEY, question="demo-trace-b")) + "\n")
        sha_b = verdicts.key_sha256("demo-trace-b", self.keys)
        self.put(self.v("a.go:3", "false", sha=sha_b, question="demo-trace-b"), name="demo-trace-b.jsonl")
        found = ["verdicts/demo-trace-a.jsonl: the key of the question cannot be read",
                 "verdicts/demo-trace-b.jsonl:1: the kind 'false' is not one of missed, forbidden, not_in_key"]
        self.assertEqual(found, verdicts.problems(self.folder, self.keys))
        self.assertEqual((1, found + ["1 verdict in 1 file, 0 of another key state", "2 problems"]), self.cli("check"))

    def test_a_key_with_no_answer_or_a_malformed_answer_is_one_problem(self):
        self.put(self.v("a.go:3", "missed"))
        for key in ({"question": "demo-trace-a"}, dict(KEY, answer=None),
                    dict(KEY, answer=dict(KEY["answer"], required=[5])),
                    dict(KEY, answer=dict(KEY["answer"], required=["a.go"]))):
            with self.subTest(key):
                self.put_key("demo-trace-a", json.dumps(key) + "\n")
                self.assertEqual(["verdicts/demo-trace-a.jsonl: the key of the question cannot be read"],
                                 verdicts.problems(self.folder, self.keys))

    def test_a_verdict_file_that_is_no_utf_8_text(self):
        path = os.path.join(self.folder, "demo-trace-a.jsonl")
        with open(path, "wb") as f:
            f.write(json.dumps(self.v("a.go:3", "missed")).encode() + b"\n\xff\n")
        self.assertEqual(["verdicts/demo-trace-a.jsonl: no UTF-8 text"], verdicts.problems(self.folder, self.keys))
        with self.assertRaises(ValueError) as caught:
            verdicts.load("demo-trace-a", self.folder)
        self.assertEqual(f"{path}: no UTF-8 text", str(caught.exception))

    def test_cli_check_prints_the_counts(self):
        self.put(self.v("a.go:3", "missed"), self.v("a.go:5", "forbidden", sha="0" * 64))
        self.assertEqual((0, ["2 verdicts in 1 file, 1 of another key state", "0 problems"]), self.cli("check"))
        self.put(self.v("a.go:3", "false"))
        code, lines = self.cli("check")
        self.assertEqual((1, "1 problem"), (code, lines[-1]))
        shutil.rmtree(self.folder)
        self.assertEqual((0, ["0 verdicts in 0 files, 0 of another key state", "0 problems"]), self.cli("check"))


class QfilesTest(test_qfiles_unit.DataRoot):
    """The folder `verdicts/` below the keys folder is no key for the checks of `qfiles`."""

    def test_qfiles_reads_no_verdict_folder(self):
        self.export()
        names = qfiles.names(self.keys)
        line = {"question": "caddy-refs-ca", "line": "a.go:3", "kind": "missed", "verdict": "agent error",
                "reason": "The line is test code.", "key_sha256": verdicts.key_sha256("caddy-refs-ca", self.keys)}
        test_qfiles_unit.write(os.path.join(self.keys, "verdicts", "caddy-refs-ca.jsonl"), json.dumps(line) + "\n")
        self.assertEqual([], verdicts.problems(os.path.join(self.keys, "verdicts"), self.keys))
        self.assertEqual([], qfiles.check(False, self.questions, self.keys))
        self.assertEqual(names, qfiles.names(self.keys))


class TrackedVerdictsTest(unittest.TestCase):
    def test_the_tracked_verdicts_have_no_problem(self):
        self.assertEqual([], verdicts.problems())


if __name__ == "__main__":
    unittest.main()
