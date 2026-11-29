"""The verdicts of a referee on the differences between the answers of a batch and the tracked keys, and their check.

    python3 -m bench.verdicts check   (run from live-test)

A verdict file is VERDICTS/<question>.jsonl for a tracked key `qfiles.KEYS/<question>.json`. Each line is one JSON
object with exactly the fields FIELDS. A made-up example line:

    {"question": "demo-trace-a", "line": "pkg/a.go:12", "kind": "missed", "verdict": "agent error",
     "reason": "The line is a call in a test file.", "key_sha256": "<the SHA-256 of keys/demo-trace-a.json>"}

- `question`: the name of the question, equal to the file name with no `.jsonl`.
- `line`: the line `<path>:<line>` (`qfiles.ENTRY`) where the answer and the key differ.
- `kind`: the difference, one of KINDS. `missed`: the answer does not hold a required line of the key. `forbidden`:
  the answer holds a forbidden line of the key. `not_in_key`: the answer holds a line that no answer list of the key
  holds. CLASS_OF gives the class of the line in the key (`score.line_classes`) for each kind.
- `verdict`: one of VALUES. `agent error`: the key is right and the answer is wrong. `key error`: the answer is right
  and the key is wrong. `open`: the referee does not decide.
- `reason`: one or two sentences, with no source text of a product (`wide.source_text_problems`).
- `key_sha256`: the SHA-256 of the key file that the verdict judged (`key_sha256`).

A file has at most one verdict for a line and a kind. The lines are sorted by path, line number and the order of
KINDS. A verdict whose `key_sha256` is not the SHA-256 of the present key file is of another key state ("old"): it
judged another text of the key. A newer verdict replaces the line, and git keeps the history.

VERDICTS is below `bench/keys/`, so the rules of that folder hold. No file of it goes into an image build context or
a run container. The flag `repo_access` of `bench.triage` looks for the text `bench/keys`, and the path of each file
of this folder holds that text. `qfiles` reads no subfolder of `bench/keys/`.

`load` gives `{(line, kind): verdict}` of the file of a question, and `{}` when the file does not exist. A file
that is no UTF-8 text is a ValueError, and so is a line that is no JSON object (also a blank line). A line whose
`line` is no text, or whose `kind` is not one of KINDS, is a ValueError too. `load` does no other check.

`problems` gives the problems of the folder, [] when there is none. Each text starts with `verdicts/<file>`, and
with `:<n>` for the line n. A file that is not `<question>.jsonl` with a `qfiles.NAME` is a problem. So is a file
of a question with no key, a file whose key cannot be read (`qfiles.load_key` or `score.line_classes` fails), and a
file that is no UTF-8 text. The lines of these files are not checked. A line that is no JSON object, or that
does not have exactly the fields FIELDS, is one problem, and no other check of that line runs. The checks of the
other lines come in this order:
1. The `question` is the file name.
2. The `line` matches `qfiles.ENTRY`.
3. The `kind` is one of KINDS, and the `verdict` is one of VALUES.
4. The `reason` is a text that is not blank and ends with `.`, `!` or `?`. SENTENCE_END finds 1 to MAX_SENTENCES
   sentence ends in it. Each problem of `wide.source_text_problems` of the reason is a problem.
5. The `key_sha256` matches SHA.
6. No line before it has the same `line` and `kind`.
7. When the verdict is of the present key state, CLASS_OF of the kind is the class of the line in the present key.
Checks 6 and 7 run only for a line with a good `line` and `kind`. After the lines of a file, the lines with a good
`line` and `kind` must be sorted. Two lines with an equal `line` and `kind` are in order.

`check` prints each problem, then the count of the verdicts, of the files and of the verdicts of another key state,
then the count of the problems. The counts hold the files whose lines are checked, and their lines that are JSON
objects. Exit codes: 0 with no problem, 1 with a problem, 2 for a wrong command line.
"""
import argparse
import json
import os
import re
import sys

from bench import qfiles, score, wide
from common import manifest

VERDICTS = os.path.join(qfiles.KEYS, "verdicts")
FIELDS = ("question", "line", "kind", "verdict", "reason", "key_sha256")
KINDS = ("missed", "forbidden", "not_in_key")
VALUES = ("agent error", "key error", "open")
CLASS_OF = {"missed": "required", "forbidden": "forbidden", "not_in_key": None}  # score.line_classes of the line
SHA = re.compile(r"[0-9a-f]{64}")
SENTENCE_END = re.compile(r"[.!?](?=\s|$)")
MAX_SENTENCES = 2


def key_sha256(question: str, keys_dir: str = qfiles.KEYS) -> str | None:
    """The SHA-256 of the key file of the question; None when there is no key file."""
    return manifest.file_sha256(qfiles.key_path(question, keys_dir))


def _objects(path: str) -> list[tuple[int, dict | None]]:
    """(line number, the JSON object or None) for each line of the file. It reads the whole file first, so a file
    that is no UTF-8 text gives UnicodeDecodeError before the first line."""
    with open(path, encoding="utf-8") as f:
        lines = f.readlines()
    out = []
    for n, text in enumerate(lines, 1):
        try:
            obj = json.loads(text)
        except ValueError:
            obj = None
        out.append((n, obj if isinstance(obj, dict) else None))
    return out


def load(question: str, folder: str = VERDICTS) -> dict[tuple[str, str], dict]:
    """{(line, kind): verdict} of the verdict file of the question (module text)."""
    path = os.path.join(folder, question + ".jsonl")
    if not os.path.isfile(path):
        return {}
    try:
        objects = _objects(path)
    except UnicodeDecodeError:
        raise ValueError(f"{path}: no UTF-8 text") from None
    out = {}
    for n, obj in objects:
        if obj is None:
            raise ValueError(f"{path}:{n}: no JSON object")
        if not isinstance(obj.get("line"), str):
            raise ValueError(f"{path}:{n}: the line is no text")
        if obj.get("kind") not in KINDS:
            raise ValueError(f"{path}:{n}: the kind {obj.get('kind')!r} is not one of {', '.join(KINDS)}")
        out[(obj["line"], obj["kind"])] = obj
    return out


def _is_reason(reason) -> bool:
    return (isinstance(reason, str) and reason.strip() != "" and reason[-1] in ".!?"
            and 1 <= len(SENTENCE_END.findall(reason)) <= MAX_SENTENCES)


def _line_problems(label: str, stem: str, obj: dict) -> list[str]:
    """The problems 1 to 5 of the module text of one verdict."""
    out = []
    if obj["question"] != stem:
        out.append(f"{label}: the question is {obj['question']}, not the file name")
    if not (isinstance(obj["line"], str) and qfiles.ENTRY.fullmatch(obj["line"])):
        out.append(f"{label}: the line {obj['line']!r} does not match {qfiles.ENTRY.pattern}")
    if obj["kind"] not in KINDS:
        out.append(f"{label}: the kind {obj['kind']!r} is not one of {', '.join(KINDS)}")
    if obj["verdict"] not in VALUES:
        out.append(f"{label}: the verdict {obj['verdict']!r} is not one of {', '.join(VALUES)}")
    if not _is_reason(obj["reason"]):
        out.append(f"{label}: the reason is not one or two sentences")
    if isinstance(obj["reason"], str):
        out += [f"{label}: the reason: {problem}" for problem in wide.source_text_problems(obj["reason"])]
    if not (isinstance(obj["key_sha256"], str) and SHA.fullmatch(obj["key_sha256"])):
        out.append(f"{label}: the key_sha256 is no SHA-256 (64 hexadecimal digits in lowercase)")
    return out


def _check(folder: str, keys_dir: str) -> tuple[list[str], int, int, int]:
    """(problems, verdicts, files, verdicts of another key state) of the folder (module text)."""
    problems, count, files, old = [], 0, 0, 0
    if not os.path.isdir(folder):
        return problems, count, files, old
    where = os.path.basename(folder)
    for name in sorted(os.listdir(folder)):
        stem = name[:-len(".jsonl")]
        if not name.endswith(".jsonl") or not qfiles.NAME.fullmatch(stem):
            problems.append(f"{where}/{name}: no verdict file (<question>.jsonl)")
            continue
        sha = key_sha256(stem, keys_dir)
        if sha is None:
            problems.append(f"{where}/{name}: no key of the question")
            continue
        try:
            classes = score.line_classes(qfiles.load_key(stem, keys_dir))
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            problems.append(f"{where}/{name}: the key of the question cannot be read")
            continue
        try:
            objects = _objects(os.path.join(folder, name))
        except UnicodeDecodeError:
            problems.append(f"{where}/{name}: no UTF-8 text")
            continue
        files += 1
        seen, order = set(), []
        for n, obj in objects:
            label = f"{where}/{name}:{n}"
            if obj is None:
                problems.append(f"{label}: no JSON object")
                continue
            count += 1
            old += obj.get("key_sha256") != sha
            if set(obj) != set(FIELDS):
                problems.append(f"{label}: the fields are not {', '.join(FIELDS)}")
                continue
            problems += _line_problems(label, stem, obj)
            line, kind = obj["line"], obj["kind"]
            if not (isinstance(line, str) and qfiles.ENTRY.fullmatch(line) and kind in KINDS):
                continue
            if (line, kind) in seen:
                problems.append(f"{label}: a second verdict for {line} ({kind})")
            seen.add((line, kind))
            path, _, number = line.rpartition(":")
            if obj["key_sha256"] == sha and classes.get((path, int(number))) != CLASS_OF[kind]:
                problems.append(f"{label}: the kind {kind} does not fit the class of {line} in the present key")
            order.append((path, int(number), KINDS.index(kind)))
        if order != sorted(order):
            problems.append(f"{where}/{name}: the verdicts are not sorted by path, line and kind")
    return problems, count, files, old


def problems(folder: str = VERDICTS, keys_dir: str = qfiles.KEYS) -> list[str]:
    """The problems of the verdict files (module text); [] when there is none."""
    return _check(folder, keys_dir)[0]


def _plural(n: int, word: str) -> str:
    return f"{n} {word}{'' if n == 1 else 's'}"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python3 -m bench.verdicts", description=__doc__.splitlines()[0],
                                     allow_abbrev=False)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("check", help="check the tracked verdict files", allow_abbrev=False)
    parser.parse_args(argv)
    found, count, files, old = _check(VERDICTS, qfiles.KEYS)
    for problem in found:
        print(problem)
    print(f"{_plural(count, 'verdict')} in {_plural(files, 'file')}, {old} of another key state")
    print(_plural(len(found), "problem"))
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
