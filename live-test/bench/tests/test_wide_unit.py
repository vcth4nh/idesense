"""Unit tests of bench/wide.py: the names of the wide question set, its conventions file, the rule "no source text",
and the checks of a question and a key.

The tests read the tracked file wide-conventions.txt. A file of another form is a temporary file. `text()` and KEY
are a correct question and key of the wide set, with the real conventions.
"""
import hashlib
import os
import shutil
import tempfile
import unittest

from bench import qfiles, sets, wide
from common import benchproducts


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
        # The SHA-256 of the file of version 6. A change of the text needs a new version and a new value here.
        with open(wide.CONVENTIONS_FILE, "rb") as f:
            self.assertEqual("9718f0715a62f588093bc14e8777601ebe21a19c3e8208723a5157bb61159c27",
                             hashlib.sha256(f.read()).hexdigest())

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

    def test_the_languages_come_from_the_product_table(self):
        self.assertIs(benchproducts.LANGS, wide.LANGS)


PASS = ["The method `Collate` of `utf8mb4_0900_ai_ci` calls `Iterator` (uca.go:58 and 59).",
        "`(*mysql/json.Value).Date`", "`query(String, Object[], int[], ResultSetExtractor)`", "`getValue()`",
        "`--output-format json`", "`manage.py runserver`", "`django-admin startproject`", "`/api/v2/Photo`",
        "`GET /gallery/<album id>`", "`<mvc:annotation-driven/>`", "`write!`", "`[fullhash]`", "`data:`",
        "`crates/ruff_server/src/server/api/diagnostics.rs:255`", "`$http_status_code`", "`@EnableWebMvc`",
        "`App\\Models\\Photo`", "`jmt.debug.packet-loss.incoming`", "`.mjs`", "`42`", "`Foo::bar`",
        "the vindex type(s) and the key(s)", "POST /debug/features/jvb/{feature}/{enabled}",
        "calls query(String, RowMapper) of JdbcTemplate", "the field `ctx`; the next line"]


class SourceTextTest(unittest.TestCase):
    def test_names_paths_positions_signatures_and_commands_pass(self):
        for text in PASS:
            with self.subTest(text):
                self.assertEqual([], wide.source_text_problems(text))

    def test_code_fails(self):
        span = "the code span `{}` is no name, path, position, signature or command"
        cases = [("`fn render`", [span.format("fn render")]),
                 ('`optimization.moduleIds: "hashed"`', [span.format('optimization.moduleIds: "hashed"')]),
                 ("`foo(bar, 1)`", [span.format("foo(bar, 1)")]), ("`if err != nil`", [span.format("if err != nil")]),
                 ("`return x`", [span.format("return x")]), ("`x = 1`", [span.format("x = 1")]),
                 ("`a.b[c]`", [span.format("a.b[c]")]), ('`"text"`', [span.format('"text"')]),
                 ("``", [span.format("")]),
                 ("A text search for sendMessage( lists 34 calls.",
                  ["the call 'sendMessage( lists 34 calls.' is outside a code span"]),
                 ("it calls x.y(1, 2) first", ["the call 'x.y(1, 2)' is outside a code span"]),
                 ("the setting reducer-enabled = false", ["the operator '=' is outside a code span"]),
                 ("the type SyntaxError & {...}", ["a `{` that does not follow `/` is outside a code span"]),
                 ("the name `Collate", ["a backtick with no pair"])]
        for text, problems in cases:
            with self.subTest(text):
                self.assertEqual(problems, wide.source_text_problems(text))

    def test_an_input_value_of_the_task_passes(self):
        text = "A program gives the text `1 + 2 * 3 > 6` to its method `parseExpression`."
        self.assertEqual(["the code span `1 + 2 * 3 > 6` is no name, path, position, signature or command"],
                         wide.source_text_problems(text))
        self.assertEqual([], wide.source_text_problems(text, ("1 + 2 * 3 > 6",)))


CONV = wide.conventions()
TASK = "Which other functions or methods of this repository can run during a call of the method `Run` of `A`?"


def text(task=TASK, sentence=0, product="vitess"):
    return "\n\n".join([sets.HEAD.format(root="{root}", product=product), task, CONV[1], CONV[2][sentence], sets.TAIL])


KEY = {"question": "vitess-trace-a.run", "old_ids": [], "product": "vitess", "pin": "v24.0.3", "tree": "vitess",
       "family": "trace", "lang": "go", "symbol": "the method `Run` of the type `A`", "name": "a.run",
       "answer": {"required": ["a.go:3", "b.go:1"], "forbidden": ["a.go:5"], "not_counted": ["a.go:8"]},
       "pick": {"sample": "hand", "rule": "One call goes through a function value that a field keeps."},
       "key_file": None, "source": "A walk of the call graph by hand; second method: a run-time trace, which saw 2 of "
                                   "2 required lines.",
       "conventions": 6, "chains": {"a.go:3": "`Run` calls `step` (a.go:3).", "a.go:5": "Forbidden: another type.",
                                    "a.go:8": "Not counted: the subject itself.", "b.go:1": "`step` calls `log`."},
       "hidden": "The field `next` keeps the function.", "naive": "A text search for `Run` gives 40 lines.",
       "inputs": []}


class QuestionTest(unittest.TestCase):
    def test_a_correct_question_and_key_have_no_problem(self):
        self.assertEqual([], wide.question_problems("q", text(), KEY, CONV))
        self.assertEqual([], wide.question_problems("q", text(sentence=7), KEY, CONV))
        self.assertEqual([], wide.key_problems("k", KEY, 6))

    def test_a_question_of_another_form_is_reported(self):
        cases = [(text(product="caddy"), ["q: the first paragraph is not sets.HEAD for the product vitess"]),
                 (text(task=" ".join(["word"] * 61)), ["q: the task has 61 words, not 1 to 60"]),
                 (text().replace("Give each line", "Give each site"),
                  ["q: the third paragraph is not the conventions paragraph of wide-conventions.txt"]),
                 (text().replace(CONV[2][0], CONV[2][0] + "\n" + CONV[2][1]),
                  ["q: the fourth paragraph is not one of the answer sentences of wide-conventions.txt"]),
                 (text(task=TASK + " Use `x = 1`."),
                  ["q: the task: the code span `x = 1` is no name, path, position, signature or command"])]
        for question, problems in cases:
            with self.subTest(question):
                self.assertEqual(problems, wide.question_problems("q", question, KEY, CONV))

    def test_a_text_that_is_not_five_paragraphs_is_reported(self):
        five = ["q: the question is not the five paragraphs of the wide set: first sentence, task, conventions, "
                "answer sentence, answer format"]
        p1 = sets.HEAD.format(root="{root}", product="vitess")
        for what, question in (
                ("the answer sentence on the line after the paragraph",
                 "\n\n".join([p1, TASK, CONV[1] + "\n" + CONV[2][0], sets.TAIL])),
                ("Windows line ends", text().replace("\n", "\r\n")),
                ("three blank lines after the task", text().replace(TASK + "\n\n", TASK + "\n\n\n\n", 1)),
                ("two blank lines after the task", text().replace(TASK + "\n\n", TASK + "\n\n\n", 1)),
                ("two blank lines after the first sentence", text().replace(p1 + "\n\n", p1 + "\n\n\n", 1)),
                ("two blank lines before the answer format", text().replace("\n\n" + sets.TAIL, "\n\n\n" + sets.TAIL)),
                ("a CR inside the task", text(task=TASK.replace(" or ", " or\r", 1))),
                ("a space after the task", text(task=TASK + " "))):
            with self.subTest(what):
                self.assertEqual(five, wide.question_problems("q", question, KEY, CONV))

    def test_an_input_must_be_a_code_span_of_the_task(self):
        key = dict(KEY, inputs=["1 + 2"])
        self.assertEqual(["q: the input '1 + 2' is no code span of the task"],
                         wide.question_problems("q", text(), key, CONV))
        self.assertEqual([], wide.question_problems("q", text(task="A program parses the text `1 + 2`."), key, CONV))


class KeyTest(unittest.TestCase):
    def test_each_problem_of_a_key_is_reported(self):
        key = dict(KEY, tree="vitess-plant-1", lang="cobol", pick={"sample": "hard", "rule": "r"},
                   key_file="vitess/x.jsonl", name="b.run", conventions=5, hidden=" ",
                   chains={"a.go:3": "c", "a.go:5": "c", "b.go:1": "", "z.go:1": "c"})
        self.assertEqual(["k: the tree vitess-plant-1 is not the product vitess",
                          "k: the lang 'cobol' is not one of go, python, java, kotlin, typescript, javascript, php, "
                          "rust",
                          "k: the pick is no object with the sample hand and a rule",
                          "k: the key_file of a key of the wide set is null, not 'vitess/x.jsonl'",
                          "k: the question is not <product>-<family>-<name> (vitess-trace-b.run)",
                          "k: the conventions 5 are not the version 6 of wide-conventions.txt",
                          "k: the field hidden is no text",
                          "k: no chain for a.go:8",
                          "k: a chain for z.go:1, which is in no answer list",
                          "k: the chain of b.go:1 is no text"],
                         wide.key_problems("k", key, 6))

    def test_source_text_in_a_key_is_reported(self):
        key = dict(KEY, chains=dict(KEY["chains"], **{"a.go:5": "Forbidden: `if x != nil`."}), naive="It calls `f(1)`.")
        self.assertEqual(["k: the chain of a.go:5: the code span `if x != nil` is no name, path, position, signature "
                          "or command",
                          "k: naive: the code span `f(1)` is no name, path, position, signature or command"],
                         wide.key_problems("k", key, 6))

    def test_chains_that_are_no_object(self):
        self.assertEqual(["k: the chains are no object"], wide.key_problems("k", dict(KEY, chains=[]), 6))


if __name__ == "__main__":
    unittest.main()
