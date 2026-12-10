"""Unit tests of bench/qfiles.py: the export of the tracked questions and keys, the check and the rescore.

A temporary data root holds the key file caddy/symbols.jsonl with fake key records, the master tree caddy and its
manifest, and two set files. The question and key folders are temporary too, except in TrackedFilesTest, which
checks the tracked folders. No test reads BENCH.
"""
import contextlib
import io
import json
import os
import shutil
import tempfile
import unittest
from unittest import mock

from bench import qfiles, score, wide
from bench import sets as challenges
from bench.tests.test_wide_unit import KEY as WIDE_KEY, text as wide_text
from common import trees

GO_A = "package caddytls\n" + "".join(f"// line {n}\n" for n in range(2, 13))   # 12 lines
GO_B = "package other\n\nfunc x() {}\n"
with open(qfiles.PRODUCTS_FILE, encoding="utf-8") as _f:
    PIN = {p["folder"]: p["pin"] for p in json.load(_f)["products"]}["caddy"]


def site(line, cls="required", why="use", file="a.go", rel="self"):
    return {"file": file, "line": line, "col": 1, "class": cls, "why": why, "rel": rel}


def record(rid, kind, name, container, sites=(), implementers=(), decl_file="a.go"):
    return {"id": rid, "lang": "go", "kind": kind, "name": name, "container": container,
            "decl": {"file": decl_file, "line": 1, "col": 6}, "family": [rid], "sites": list(sites),
            "implementers": list(implementers), "source": "go/types", "external": []}


# A required line with a decoy (a.go:5), a forbidden line, a dnc line.
R_CA = record("go:example.com/m/caddytls.CA", "interface", "CA", "",
              [site(3), site(5), site(5, "forbidden", "decoy"), site(7, "forbidden", "decoy"),
               site(8, "dnc", "comment")])
R_VALIDATOR = record("go:example.com/m.Validator", "interface", "Validator", "",
                     implementers=[{"id": "go:example.com/m.T", "file": "a.go", "line": 10, "col": 6}])
R_RUN = record("go:example.com/m.App.Run", "method", "Run", "App", [site(4), site(6, "forbidden", "string")])
R_RUN_OTHER = record("go:example.com/other.App.Run", "method", "Run", "App", [site(3, file="b.go")], decl_file="b.go")


def challenge(cid, family, rec, sample="hard", note="test", tree="caddy"):
    return {"id": cid, "product": "caddy", "tree": tree, "family": family, "keys": "caddy/symbols.jsonl",
            "key_id": rec["id"], "sample": sample, "note": note}


CH_CA = challenge("caddy-refs-CA", "refs", R_CA, note="interface `CA` of `caddytls`")
CH_CONTROL = challenge("caddy-impls-control", "impls", R_VALIDATOR, "control", "seeded choice among 10 interfaces")
CH_RUN = challenge("caddy-refs-App.Run", "refs", R_RUN, note="first choice")
CH_RUN_CONTROL = challenge("caddy-refs-control", "refs", R_RUN, "control", "newest choice")


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def jsonl(path, items):
    write(path, "".join(json.dumps(item) + "\n" for item in items))


def read_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


class DataRoot(unittest.TestCase):
    def setUp(self):
        d = tempfile.mkdtemp(prefix="qfiles-test-")
        self.addCleanup(shutil.rmtree, d)
        self.d = d
        jsonl(os.path.join(d, "keys", "caddy", "symbols.jsonl"), [R_CA, R_VALIDATOR, R_RUN, R_RUN_OTHER])
        write(os.path.join(d, "trees", "caddy", "a.go"), GO_A)
        write(os.path.join(d, "trees", "caddy", "b.go"), GO_B)
        write(os.path.join(d, "trees", "caddy.manifest"), "".join(f"{'0' * 64}  {p}\n" for p in ("a.go", "b.go")))
        for target, name, value in ((challenges, "KEYS", os.path.join(d, "keys")),
                                    (challenges, "TREES", os.path.join(d, "trees")),
                                    (trees, "TREES", os.path.join(d, "trees")),
                                    (qfiles, "QUESTIONS", os.path.join(d, "tracked", "questions")),
                                    (qfiles, "KEYS", os.path.join(d, "tracked", "keys"))):
            patcher = mock.patch.object(target, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.questions, self.keys = qfiles.QUESTIONS, qfiles.KEYS
        self.set1, self.set2 = os.path.join(d, "one.jsonl"), os.path.join(d, "two.jsonl")
        jsonl(self.set1, [CH_CA, CH_CONTROL, CH_RUN])
        jsonl(self.set2, [CH_RUN_CONTROL, CH_CA])

    def export(self, *set_files):
        return qfiles.export(list(set_files or (self.set1, self.set2)), self.questions, self.keys)

    def key_path(self, name):
        return os.path.join(self.keys, name + ".json")

    def edit_key(self, name, **change):
        key = read_json(self.key_path(name))
        key.update(change)
        write(self.key_path(name), json.dumps(key, indent=2) + "\n")


class KeyTest(unittest.TestCase):
    def test_key_of_gives_the_tracked_format(self):
        key = qfiles.key_of(CH_CA, R_CA, "v2.11.7")
        self.assertEqual({
            "question": "caddy-refs-ca", "old_ids": ["caddy-refs-CA"], "product": "caddy", "pin": "v2.11.7",
            "tree": "caddy", "family": "refs", "lang": "go", "symbol": "go:example.com/m/caddytls.CA", "name": "CA",
            "answer": {"required": ["a.go:3", "a.go:5"], "forbidden": ["a.go:7"], "not_counted": ["a.go:8"]},
            "pick": {"sample": "hard", "rule": "interface `CA` of `caddytls`"}, "key_file": "caddy/symbols.jsonl",
            "source": "name resolution of the Go compiler library (go/types)"}, key)
        self.assertEqual(list(qfiles.KEY_FIELDS), list(key))

    def test_source_comes_from_the_name_of_the_key_file(self):
        for keys_file, word in (("beets/unique-used.jsonl", "token scan"), ("beets/unique.jsonl", "token scan"),
                                ("beets/hierarchy.jsonl", "reflection"), ("caddy-plant-2/plant.jsonl", "planted"),
                                ("beets/callers.jsonl", "syntax tree"), ("caddy/dyncallers.jsonl", "run-time trace"),
                                ("caddy/symbols.jsonl", "go/types")):
            self.assertIn(word, qfiles.source_of(keys_file), keys_file)
        with self.assertRaisesRegex(ValueError, "other.jsonl"):
            qfiles.source_of("caddy/other.jsonl")

    def test_name_of(self):
        self.assertEqual("caddy-refs-ca", qfiles.name_of(CH_CA, R_CA))
        self.assertEqual("caddy-refs-app.run", qfiles.name_of(CH_RUN, R_RUN))
        # A control id holds no symbol name: the tree, the family, the container and the name.
        self.assertEqual("caddy-impls-validator", qfiles.name_of(CH_CONTROL, R_VALIDATOR))
        self.assertEqual("caddy-refs-app.run", qfiles.name_of(CH_RUN_CONTROL, R_RUN))
        planted = dict(record("plant:go:caddy-plant-2:Replacer.GetString", "method", "Resolve", "Replacer"))
        self.assertEqual("caddy-plant2-refs-replacer.resolve",
                         qfiles.name_of(challenge("caddy-plant2-refs", "refs", planted, tree="caddy-plant-2"), planted))
        # The id must hold the name as a whole word: `add` in `caddy` does not count.
        add = record("go:example.com/m.Add", "interface", "Add", "")
        self.assertEqual("caddy-impls-add", qfiles.name_of(challenge("caddy-impls-control", "impls", add), add))


class ExportTest(DataRoot):
    def test_export_writes_one_question_for_equal_text_and_answer(self):
        names = self.export()
        self.assertEqual(["caddy-impls-validator", "caddy-refs-app.run", "caddy-refs-ca"], names)
        self.assertEqual(sorted(n + ".md" for n in names), sorted(os.listdir(self.questions)))
        self.assertEqual(sorted(n + ".json" for n in names), sorted(os.listdir(self.keys)))
        run = read_json(self.key_path("caddy-refs-app.run"))
        self.assertEqual(["caddy-refs-App.Run", "caddy-refs-control"], run["old_ids"])
        self.assertEqual({"sample": "control", "rule": "newest choice"}, run["pick"], "the last choice of the sets")
        self.assertEqual(["caddy-refs-CA"], read_json(self.key_path("caddy-refs-ca"))["old_ids"])
        self.assertEqual(["caddy-impls-control"], read_json(self.key_path("caddy-impls-validator"))["old_ids"])
        self.assertEqual(names, qfiles.names(self.keys))

    def test_key_file_is_json_with_two_spaces_and_a_final_newline(self):
        self.export()
        with open(self.key_path("caddy-refs-ca"), encoding="utf-8") as f:
            text = f.read()
        key = json.loads(text)
        self.assertEqual(json.dumps(key, indent=2, ensure_ascii=False) + "\n", text)
        self.assertEqual(qfiles.key_of(CH_CA, R_CA, PIN), key)
        self.assertEqual(key, qfiles.load_key("caddy-refs-ca", self.keys))

    def test_question_file_is_the_prompt_with_the_root_placeholder(self):
        self.export()
        with open(os.path.join(self.questions, "caddy-refs-ca.md"), encoding="utf-8") as f:
            text = f.read()
        self.assertEqual(challenges.prompt(CH_CA, R_CA, "{root}") + "\n", text)
        self.assertTrue(text.startswith("The repository at {root} is a checkout of the project caddy. "), text)
        self.assertIn("`caddytls`", text)
        for word in ("/srv", "/home", self.d, "ws/"):
            self.assertNotIn(word, text)
        self.assertEqual(text[:-1], qfiles.load_question("caddy-refs-ca", self.questions))

    def test_two_questions_with_one_name_get_a_suffix_by_symbol(self):
        """`caddy-refs-App.Run` of another package has another text: a second question with the same name."""
        set3 = os.path.join(self.d, "three.jsonl")
        jsonl(set3, [challenge("caddy-refs-App.Run", "refs", R_RUN_OTHER)])
        names = self.export(set3, self.set1)
        self.assertEqual(["caddy-impls-validator", "caddy-refs-app.run", "caddy-refs-app.run-2", "caddy-refs-ca"],
                         names)
        self.assertEqual(R_RUN["id"], read_json(self.key_path("caddy-refs-app.run"))["symbol"])
        second = read_json(self.key_path("caddy-refs-app.run-2"))
        self.assertEqual((R_RUN_OTHER["id"], "caddy-refs-app.run-2"), (second["symbol"], second["question"]))

    def test_names_by_old_id_and_tree_files(self):
        self.export()
        self.assertEqual({"caddy-refs-CA": "caddy-refs-ca", "caddy-impls-control": "caddy-impls-validator",
                          "caddy-refs-App.Run": "caddy-refs-app.run", "caddy-refs-control": "caddy-refs-app.run"},
                         qfiles.by_old_id(self.keys))
        self.assertEqual({"a.go", "b.go"}, qfiles.tree_files("caddy"))


class CheckTest(DataRoot):
    def setUp(self):
        super().setUp()
        self.export()

    def test_check_of_a_correct_folder_is_empty(self):
        self.assertEqual([], qfiles.check(False, self.questions, self.keys))
        self.assertEqual([], qfiles.check(True, self.questions, self.keys))

    def test_check_reports_each_problem(self):
        os.unlink(self.key_path("caddy-impls-validator"))
        shutil.copy(self.key_path("caddy-refs-ca"), self.key_path("caddy-refs-x"))
        shutil.copy(self.key_path("caddy-refs-ca"), self.key_path("Caddy-refs-CA"))
        self.edit_key("caddy-refs-app.run", pin="v0.0.1")
        self.edit_key("caddy-refs-x", question="caddy-refs-y")
        problems = qfiles.check(False, self.questions, self.keys)
        expected = ["caddy-impls-validator.md: no key", "caddy-refs-x.json: no question",
                    "Caddy-refs-CA.json: the name", "Caddy-refs-CA.json and caddy-refs-ca.json: one name in lowercase",
                    f"caddy-refs-app.run.json: the pin v0.0.1 is not the pin {PIN} of products.json",
                    "caddy-refs-x.json: the question is caddy-refs-y"]
        for text in expected:
            self.assertEqual(1, sum(text in p for p in problems), (text, problems))
        # Caddy-refs-CA.json also has no question, and its `question` is caddy-refs-ca.
        self.assertEqual(len(expected) + 2, len(problems), problems)

    def test_check_reports_a_key_with_another_field(self):
        self.edit_key("caddy-refs-ca", note="a text")
        self.assertEqual(["keys/caddy-refs-ca.json: the fields are not " + ", ".join(qfiles.KEY_FIELDS)],
                         qfiles.check(False, self.questions, self.keys))

    def test_check_data_reports_another_answer_and_a_line_that_the_tree_does_not_have(self):
        key = read_json(self.key_path("caddy-refs-ca"))
        answer = dict(key["answer"], required=key["answer"]["required"] + ["a.go:13", "zz.go:1"])
        self.edit_key("caddy-refs-ca", answer=answer)
        self.assertEqual([], qfiles.check(False, self.questions, self.keys))
        self.assertEqual(["keys/caddy-refs-ca.json: the answer differs from the view of caddy/symbols.jsonl",
                          "keys/caddy-refs-ca.json: a.go:13 is after the last line (12) of the tree caddy",
                          "keys/caddy-refs-ca.json: zz.go:1 is no file of the tree caddy"],
                         qfiles.check(True, self.questions, self.keys))

    def test_check_reports_an_answer_entry_of_another_form_and_a_list_out_of_order(self):
        self.edit_key("caddy-refs-ca", answer={"required": ["a.go:9", "a.go:10"], "forbidden": ["a.go:12", "a.go:11"],
                                               "not_counted": ["/abs/a.go:8", "a.go:0", "a.go", "a.go:8:2", 7]})
        label, pattern = "keys/caddy-refs-ca.json", qfiles.ENTRY.pattern
        self.assertEqual([f"{label}: the list `forbidden` of the answer is not sorted by path and line"]
                         + [f"{label}: the answer entry {e!r} of `not_counted` does not match {pattern}"
                            for e in ("/abs/a.go:8", "a.go:0", "a.go", "a.go:8:2", 7)],
                         qfiles.check(False, self.questions, self.keys))
        self.edit_key("caddy-refs-ca", answer=None)
        self.assertEqual([f"{label}: the answer is no object with the lists required, forbidden and not_counted"],
                         qfiles.check(True, self.questions, self.keys))

    def test_check_data_reports_an_entry_below_a_file_with_no_traceback(self):
        key = read_json(self.key_path("caddy-refs-ca"))
        self.edit_key("caddy-refs-ca", answer=dict(key["answer"], required=["a.go:3", "a.go:5", "a.go/x.go:1", "zz"]))
        label = "keys/caddy-refs-ca.json"
        self.assertEqual([f"{label}: the answer entry 'zz' of `required` does not match {qfiles.ENTRY.pattern}",
                          f"{label}: the answer differs from the view of caddy/symbols.jsonl",
                          f"{label}: a.go/x.go:1 is no file of the tree caddy"],
                         qfiles.check(True, self.questions, self.keys))

    def test_check_data_skips_a_key_with_a_pick_sample_problem(self):
        self.edit_key("caddy-refs-ca", pick=None)
        self.assertEqual(["keys/caddy-refs-ca.json: the pick sample None is not one of hard, random, control"],
                         qfiles.check(True, self.questions, self.keys))

    def test_check_reports_what_the_runner_needs_of_a_question_and_a_key(self):
        with open(os.path.join(self.questions, "caddy-refs-ca.md"), encoding="utf-8") as f:
            text = f.read()
        write(os.path.join(self.questions, "caddy-refs-ca.md"), text.replace("{root}", "/srv/ws/caddy"))
        write(os.path.join(self.questions, "caddy-refs-app.run.md"), text.replace(challenges.TAIL, "Answer in JSON."))
        key = read_json(self.key_path("caddy-refs-ca"))
        self.edit_key("caddy-refs-ca", answer=dict(key["answer"], not_counted=["a.go:5", "a.go:8"]))
        self.assertEqual(["questions/caddy-refs-app.run.md: the last paragraph is not the answer paragraph "
                          "(sets.TAIL)",
                          "questions/caddy-refs-ca.md: the question has no placeholder {root}",
                          "keys/caddy-refs-ca.json: the line a.go:5 is in more than one answer list: "
                          "required, not_counted"],
                         qfiles.check(False, self.questions, self.keys))

    def test_check_and_names_ignore_the_readme_of_the_questions(self):
        names = qfiles.names(self.keys)
        write(os.path.join(self.questions, "README.md"), "# Questions\n")
        self.assertEqual([], qfiles.check(False, self.questions, self.keys))
        self.assertEqual([], qfiles.check(True, self.questions, self.keys))
        self.assertEqual(names, qfiles.names(self.keys))

    def test_paths_of_a_question(self):
        self.assertEqual(os.path.join(self.questions, "caddy-refs-ca.md"),
                         qfiles.question_path("caddy-refs-ca", self.questions))
        self.assertEqual(os.path.join(self.keys, "caddy-refs-ca.json"), qfiles.key_path("caddy-refs-ca", self.keys))
        self.assertEqual(os.path.join(qfiles.HERE, "questions", "x.md"), qfiles.question_path("x"))
        self.assertEqual(os.path.join(qfiles.HERE, "keys", "x.json"), qfiles.key_path("x"))

    def test_cli_check_prints_the_count(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, qfiles.main(["check"]))
        self.assertEqual("0 problems\n", out.getvalue())
        os.unlink(self.key_path("caddy-refs-ca"))
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(1, qfiles.main(["check", "-data"]))
        self.assertEqual(["questions/caddy-refs-ca.md: no key", "1 problem"], out.getvalue().splitlines())


class WideTest(DataRoot):
    """The questions and keys of the export, and one question and one key of the wide set (`text()` and KEY of
    test_wide_unit). The data root has no tree of vitess."""
    NAME = "vitess-trace-a.run"

    def setUp(self):
        super().setUp()
        self.export()
        self.question = os.path.join(self.questions, self.NAME + ".md")
        write(self.question, wide_text() + "\n")
        write(self.key_path(self.NAME), json.dumps(dict(WIDE_KEY, pin=qfiles.pins()["vitess"]), indent=2) + "\n")
        self.label = f"keys/{self.NAME}.json"

    def test_a_question_and_a_key_of_the_wide_set_have_no_problem(self):
        self.assertEqual([], qfiles.check(False, self.questions, self.keys))
        self.assertEqual([], qfiles.check(True, self.questions, self.keys))

    def test_check_reports_a_wide_key_with_the_fields_of_the_first_set(self):
        key = read_json(self.key_path(self.NAME))
        first = {field: value for field, value in key.items() if field not in wide.EXTRA_FIELDS}
        write(self.key_path(self.NAME), json.dumps(first, indent=2) + "\n")
        self.assertEqual([f"{self.label}: the fields are not " + ", ".join(qfiles.WIDE_KEY_FIELDS)],
                         qfiles.check(False, self.questions, self.keys))

    def test_check_reports_an_unknown_family_and_a_sample_of_another_set(self):
        self.edit_key("caddy-refs-ca", family="calls")
        self.assertEqual(["keys/caddy-refs-ca.json: the family 'calls' is no family of the first set or of the wide "
                          "set"], qfiles.check(False, self.questions, self.keys))
        self.export()
        self.edit_key("caddy-refs-ca", pick={"sample": "hand", "rule": "r"})
        self.assertEqual(["keys/caddy-refs-ca.json: the pick sample 'hand' is not one of hard, random, control"],
                         qfiles.check(False, self.questions, self.keys))

    def test_check_runs_the_checks_of_the_wide_set(self):
        self.edit_key(self.NAME, lang="cobol")
        write(self.question, wide_text(product="caddy") + "\n")
        self.assertEqual([f"{self.label}: the lang 'cobol' is not one of go, python, java, kotlin, typescript, "
                          "javascript, php, rust",
                          f"questions/{self.NAME}.md: the first paragraph is not sets.HEAD for the product vitess"],
                         qfiles.check(False, self.questions, self.keys))

    def test_a_change_of_the_conventions_file_shows_in_each_question_and_key(self):
        with open(wide.CONVENTIONS_FILE, encoding="utf-8") as f:
            good = f.read()
        path = os.path.join(self.d, "wide-conventions.txt")
        write(path, good.replace("version 6", "version 7", 1).replace("Give each line one time.",
                                                                      "Give each site one time."))
        version, paragraph, _ = wide.conventions(path)
        self.assertEqual((7, True), (version, paragraph.endswith("\n- Give each site one time.")))
        with mock.patch.object(wide, "CONVENTIONS_FILE", path):
            problems = qfiles.check(False, self.questions, self.keys)
        self.assertEqual([f"{self.label}: the conventions 6 are not the version 7 of wide-conventions.txt",
                          f"questions/{self.NAME}.md: the third paragraph is not the conventions paragraph of "
                          "wide-conventions.txt"], problems)

    def test_a_wide_key_with_no_question_and_a_wide_question_with_a_broken_key(self):
        os.unlink(self.question)
        self.assertEqual([f"{self.label}: no question"], qfiles.check(False, self.questions, self.keys))
        write(self.question, wide_text() + "\n")
        write(self.key_path(self.NAME), "{not json")
        problems = qfiles.check(False, self.questions, self.keys)
        self.assertEqual(1, len(problems), problems)
        self.assertTrue(problems[0].startswith(f"{self.label}: no JSON key ("), problems)
        self.assertEqual([], qfiles.no_key_file(self.keys), "a key that cannot be read does not count")

    def test_check_data_prints_the_count_of_the_keys_with_no_key_file(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, qfiles.main(["check", "-data"]))
        self.assertEqual(["1 key with no key file: not checked against the data root", "0 problems"],
                         out.getvalue().splitlines())
        self.assertEqual([self.NAME], qfiles.no_key_file(self.keys))
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, qfiles.main(["check"]))
        self.assertEqual(["0 problems"], out.getvalue().splitlines(), "no count of these keys with no data root")

    def test_the_count_line_names_two_keys_of_the_wide_set(self):
        other = "vitess-trace-b.run"
        write(os.path.join(self.questions, other + ".md"), wide_text() + "\n")
        key = dict(WIDE_KEY, question=other, name="b.run", pin=qfiles.pins()["vitess"])
        write(self.key_path(other), json.dumps(key, indent=2) + "\n")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, qfiles.main(["check", "-data"]))
        self.assertEqual(["2 keys with no key file: not checked against the data root", "0 problems"],
                         out.getvalue().splitlines())

    def test_a_malformed_answer_entry_of_a_wide_key_is_one_problem(self):
        for entry in ({"site": "a.go:5", "why": "x"}, "a.go", "a.go:x", 5):
            with self.subTest(entry):
                self.edit_key(self.NAME, answer=dict(WIDE_KEY["answer"], forbidden=[entry]))
                self.assertEqual([f"{self.label}: the answer entry {entry!r} of `forbidden` does not match "
                                  f"{qfiles.ENTRY.pattern}"], qfiles.check(False, self.questions, self.keys))

    def test_a_wide_key_with_a_typo_in_the_family_gets_the_family_message(self):
        self.edit_key(self.NAME, family="override")
        self.assertEqual([f"{self.label}: the family 'override' is no family of the first set or of the wide set"],
                         qfiles.check(False, self.questions, self.keys))

    def test_a_key_of_the_first_set_needs_a_key_file_and_data_skips_only_the_wide_set(self):
        for value in (5, "", None):
            with self.subTest(value):
                self.edit_key("caddy-refs-ca", key_file=value)
                for data in (False, True):
                    self.assertEqual(["keys/caddy-refs-ca.json: the key_file is no text"],
                                     qfiles.check(data, self.questions, self.keys))
        self.assertEqual([self.NAME], qfiles.no_key_file(self.keys), "only the keys of the wide set count")
        self.export()
        self.edit_key(self.NAME, key_file="vitess/x.jsonl")
        self.assertEqual([f"{self.label}: the key_file of a key of the wide set is null, not 'vitess/x.jsonl'"],
                         qfiles.check(True, self.questions, self.keys))

    def test_a_conventions_file_of_another_form_is_one_problem(self):
        with open(wide.CONVENTIONS_FILE, encoding="utf-8") as f:
            good = f.read()
        path = os.path.join(self.d, "wide-conventions.txt")
        write(path, good.replace("version 6", "version six", 1))
        with self.assertRaises(ValueError) as caught:
            wide.conventions(path)
        self.edit_key("caddy-refs-app.run", pin="v0.0.1")
        self.edit_key(self.NAME, lang="cobol")
        with mock.patch.object(wide, "CONVENTIONS_FILE", path):
            problems = qfiles.check(False, self.questions, self.keys)
        self.assertEqual([str(caught.exception),
                          f"keys/caddy-refs-app.run.json: the pin v0.0.1 is not the pin {PIN} of products.json"],
                         problems)


class TrackedFilesTest(unittest.TestCase):
    def test_the_tracked_questions_and_keys_have_no_problem(self):
        self.assertEqual([], qfiles.check(False))

    def test_the_wide_set_has_the_cells_of_method_section_5_1(self):
        cells = sorted((k["lang"], k["family"]) for k in map(qfiles.load_key, qfiles.names()) if wide.is_wide(k))
        want = [(lang, family) for lang in wide.LANGS for family in wide.FAMILIES]
        # Java, Kotlin and PHP: five data-flow questions replace five questions that arm C answers.
        # Four of them change a cell.
        for old, new in ((("java", "trace"), ("java", "taint")), (("kotlin", "trace"), ("kotlin", "taint")),
                         (("kotlin", "overrides"), ("kotlin", "origins")), (("php", "trace"), ("php", "taint"))):
            want.remove(old)
            want.append(new)
        self.assertEqual(sorted(want), cells)


class RescoreTest(DataRoot):
    def setUp(self):
        super().setUp()
        self.export()
        self.runs = os.path.join(self.d, "runs")
        self.key = qfiles.load_key("caddy-refs-app.run", self.keys)

    def put(self, batch, run_id, rec):
        write(os.path.join(self.runs, batch, run_id, "run.json"), json.dumps(rec))

    def test_rescore_compares_the_stored_score_with_the_tracked_key(self):
        answer = ["a.go:4", "a.go:6", ".venv/x.go:1"]
        sites = {("a.go", 4), ("a.go", 6), (".venv/x.go", 1)}
        now = score.score(self.key, sites, {"a.go", "b.go"}, ["a.go:1-2"])
        self.assertEqual((1, 1, 1, 2), (now["tp"], now["fp"], now["outside"], now["listed"]))
        self.put("b1", "r1", {"question": "caddy-refs-app.run", "answer": answer, "invalid": ["a.go:1-2"],
                              "score": now})
        # An old record: the challenge id maps to the question by `old_ids`; its stored score came from another key.
        self.put("b1", "r2", {"challenge": "caddy-refs-control", "answer": answer, "invalid": [],
                              "score": dict(now, fp=0, exact=True)})
        self.put("b1", "r3", {"challenge": "caddy-refs-CA", "answer": None, "score": None})
        self.put("b1", "r4", {"challenge": "caddy-refs-gone", "answer": answer, "invalid": [], "score": now})
        self.put("b1", "r1.invalid-1", {"question": "caddy-refs-app.run", "answer": [], "score": None})
        self.put("b2", "r1", {"question": "caddy-refs-ca", "answer": ["a.go:3", "a.go:5"], "invalid": [],
                              "score": dict(now, tp=2, fp=0, miss=0, ignored=0, exact=True, outside=0, listed=2,
                                            precision=0.0)})
        write(os.path.join(self.runs, "b1.triage", "runs.jsonl"), "{}\n")
        write(os.path.join(self.runs, "plans", "b1.jsonl"), "{}\n")
        self.assertEqual({"b1": {"equal": 1, "different": 1, "unknown": 1, "no_answer": 1},
                          "b2": {"equal": 1, "different": 0, "unknown": 0, "no_answer": 0}},
                         qfiles.rescore(self.runs))
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, qfiles.main(["rescore", self.runs]))
        lines = out.getvalue().splitlines()
        self.assertEqual(["batch", "equal", "different", "unknown", "no_answer"], lines[0].split())
        self.assertEqual(["b1", "1", "1", "1", "1"], lines[1].split())
        self.assertIn("different b1/r2 (caddy-refs-app.run): stored tp=1 fp=0 miss=0 ignored=0 exact=True "
                      "outside=1 listed=2; now tp=1 fp=1 miss=0 ignored=0 exact=False outside=1 listed=2", lines)
        self.assertIn("unknown b1/r4 (caddy-refs-gone)", lines)

    def test_rescore_of_one_batch_reads_no_other_batch(self):
        now = score.score(self.key, {("a.go", 4)}, {"a.go", "b.go"}, [])
        self.put("b1", "r1", {"question": "caddy-refs-app.run", "answer": ["a.go:4"], "invalid": [], "score": now})
        write(os.path.join(self.runs, "b2", "r1", "run.json"), "{not json")
        with self.assertRaises(ValueError):
            qfiles.rescore(self.runs)
        self.assertEqual({"b1": {"equal": 1, "different": 0, "unknown": 0, "no_answer": 0}},
                         qfiles.rescore(self.runs, batch="b1"))
        self.assertEqual({}, qfiles.rescore(self.runs, batch="absent"))


if __name__ == "__main__":
    unittest.main()
