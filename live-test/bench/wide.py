"""The wide question set of the agent benchmark: its names and conventions, and the checks of its questions and keys.

The wide set asks questions of the kinds FAMILIES about the code of products in the languages LANGS. A maker
chose the subject of each question by hand: `pick.sample` of its key is SAMPLE. A key of the wide set is a key
whose `family` is one of FAMILIES (`is_wide`). The questions and keys are in the folders of `bench.qfiles`.

The conventions file CONVENTIONS_FILE has three blocks, with one blank line between two blocks, and a final
newline:

    version <n>                 (a whole number of 1 or more)

    Conventions:
    - <rule>
    ...

    <answer sentence 1>
    ...

Each question of the wide set holds the paragraph and exactly one of the answer sentences, word for word. A change
of the paragraph or of a sentence is thus a change of each question of the wide set: it needs a new version.
`conventions` gives the version, the paragraph and the sentences of the file, and it raises ValueError when the
file has another form.

A question of the wide set has five paragraphs, with one blank line between two paragraphs:

1. the first sentence: `sets.HEAD` of the product, with the placeholder `{root}`;
2. the task: 1 to MAX_TASK_WORDS words;
3. the conventions paragraph of the conventions file;
4. one answer sentence of the conventions file;
5. the answer format: `sets.TAIL` (`qfiles` checks it).

A text that holds a CR, or in which a paragraph starts or ends with white space, is not five paragraphs.
`question_problems` checks the first four paragraphs. It also checks that each item of `inputs` of the key is a
code span of the task, and that the task passes the rule "no source text".

A key of the wide set has the fields `qfiles.KEY_FIELDS`, then the fields EXTRA_FIELDS:

    "conventions": <the version of the conventions file that the key follows>,
    "chains": {"<path>:<line>": "<why the line has its class>", ...},
    "hidden": "<the mechanism that the task does not name>",
    "naive": "<what the maker expects a text search, a plain usage search and a call hierarchy to give: a prediction>",
    "inputs": ["<an input value that the task gives>", ...]

`key_problems` checks these facts of a key. Its `tree` is its product, and its `lang` is one of LANGS. `pick` is
`{"sample": SAMPLE, "rule": "<what makes the question hard>"}`. `key_file` is null, and `question` is
`<product>-<family>-<name>`. `conventions` is the version of the conventions file. `symbol` (the target in the
words of the task), `name`, `source` (the two methods of the maker), `hidden` and `naive` are texts that are not
blank. `inputs` is a list of texts. Each line of the three answer lists has a chain, and each chain is the chain of
such a line and a text that is not blank. Each chain and the texts `symbol`, `pick.rule`, `source`, `hidden` and
`naive` pass the rule "no source text", with the input values of the key.

The rule "no source text": a text of the wide set holds names, paths and positions of a product, and no source
text of it (see "No source text in a snapshot" in CONVENTIONS.md). `source_text_problems` checks a text, and it
gives [] when the text passes. A CODE SPAN is the text between two backticks.

1. The text has an even count of backticks.
2. Each code span is a NAME, a SIGNATURE, a PATH, a POSITION (the expressions `_NAME`, `_SIGNATURE`, `_PATH`,
   `_POSITION`), or a COMMAND. A COMMAND is two or more of these parts with one space between two parts, and its
   first part is no word of KEYWORDS. A space inside `<...>` does not separate two parts. A code span that is an
   item of `inputs` passes: it is an input value that the task gives.
3. Outside the code spans, the text has no call with arguments that is no SIGNATURE (`_CALL`; `key(s)` is no
   call), no item of OPERATORS, and no `{` that does not follow `/`.

The rule has limits. It does not see a call with only names as arguments, because such a call has the form of a
signature. It does not see a qualified name that is a field access, or a statement with no operator outside a code
span. Inside a code span, it checks KEYWORDS only at the first part of a COMMAND, so `x if y else z` and a line
`name: value` pass. Outside a code span, an operator that OPERATORS does not hold passes, for example `<=` or `-=`.
Some texts that are no source text fail: a command line that starts with a word of KEYWORDS (`go test`), a generic
type (`List<String>`) and a pointer type (`*Foo`).
"""
import os
import re

from bench import sets
from common import benchproducts

HERE = os.path.dirname(os.path.abspath(__file__))
FAMILIES = ("trace", "overrides", "writers", "origins", "wrapper", "dispatch", "taint", "config")
LANGS = benchproducts.LANGS
SAMPLE = "hand"  # pick.sample of a key of the wide set
EXTRA_FIELDS = ("conventions", "chains", "hidden", "naive", "inputs")  # the fields after qfiles.KEY_FIELDS
CONVENTIONS_FILE = os.path.join(HERE, "wide-conventions.txt")
MAX_TASK_WORDS = 60
# The rule "no source text" (module text).
_W = r"[A-Za-z_$][\w$-]*"                                   # a word of a name
_Q = rf"{_W}(?:(?:\.|::|\\|/|:|#){_W})*"                    # a qualified name: a.b::C\D/e:f#g
_NAME = re.compile(rf"(?:@|--?|::|\.|\$)?{_Q}(?:\(\)|!)?|\[{_W}\]|</?{_Q}\s*/?>|\(\*?{_Q}\)\.{_W}")
_PARAM = rf"{_Q}(?:\[\])*(?:\.\.\.)?"
_SIGNATURE = re.compile(rf"{_Q}\((?:{_PARAM}(?:, {_PARAM})*)?\)")
_SEGMENT = r"(?:[\w.@+*-]+|\{\w+\}|<[\w ]+>)"
_PATH = re.compile(rf"(?:[a-z]+:)?[\w.@+-]*(?:/{_SEGMENT})+/?|[\w@+-]+\.[A-Za-z0-9]+|[a-z]+:")
_POSITION = re.compile(rf"(?:{_PATH.pattern}|{_W}):[0-9]+(?:-[0-9]+)?|:[0-9]+|[0-9]+")
_SPAN = re.compile(r"`([^`]*)`")
_CALL = re.compile(rf"{_Q}\((?!s\))[^()]*\)?")              # "key(s)" is no call
KEYWORDS = frozenset(("fn", "def", "class", "return", "new", "if", "else", "for", "while", "func", "let", "var",
    "const", "import", "function", "match", "case", "throw", "await", "yield", "pub", "impl", "val", "fun",
    "struct", "trait", "enum", "public", "private", "protected", "static", "async", "go", "defer", "lambda",
    "raise", "try", "catch", "use", "extends", "implements", "echo", "not", "and", "or", "in", "is"))
OPERATORS = ("==", "!=", "=>", "->", "&&", "||", ":=", "+=", " = ")


def conventions(path: str = CONVENTIONS_FILE) -> tuple[int, str, tuple[str, ...]]:
    """(version, paragraph, answer sentences) of the conventions file (module text)."""
    with open(path, encoding="utf-8") as f:
        text = f.read()
    blocks = (text[:-1] if text.endswith("\n") else text).split("\n\n")
    if len(blocks) != 3:
        raise ValueError(f"{path}: the file is not three blocks: the version, the paragraph, the answer sentences")
    head, paragraph, sentences = blocks[0], blocks[1], tuple(blocks[2].split("\n"))
    version = re.fullmatch(r"version ([1-9][0-9]*)", head)
    if version is None:
        raise ValueError(f"{path}: the first block is not `version <n>` with a whole number n of 1 or more")
    if not paragraph.startswith("Conventions:\n"):
        raise ValueError(f"{path}: the paragraph does not start with the line `Conventions:`")
    if "" in sentences:
        raise ValueError(f"{path}: the block of the answer sentences has an empty line")
    return int(version.group(1)), paragraph, sentences


def is_wide(key) -> bool:
    """True for a key whose `family` is one of FAMILIES."""
    return isinstance(key, dict) and key.get("family") in FAMILIES


def _is_part(part: str) -> bool:
    return any(pattern.fullmatch(part) for pattern in (_NAME, _SIGNATURE, _PATH, _POSITION))


def _is_span(span: str, inputs) -> bool:
    """True for a code span that is an input value, a NAME, a SIGNATURE, a PATH, a POSITION or a COMMAND."""
    if span in inputs or _is_part(span):
        return True
    parts = re.split(r" (?![^<>]*>)", span)
    return len(parts) > 1 and parts[0] not in KEYWORDS and all(_is_part(part) for part in parts)


def source_text_problems(text: str, inputs: tuple[str, ...] | list[str] = ()) -> list[str]:
    """The problems of the text under the rule "no source text" (module text); [] when the text passes."""
    out = []
    if text.count("`") % 2:
        out.append("a backtick with no pair")
    out += [f"the code span `{span}` is no name, path, position, signature or command"
            for span in _SPAN.findall(text) if not _is_span(span, inputs)]
    prose = _SPAN.sub("`x`", text)
    out += [f"the call {m.group()[:40]!r} is outside a code span"
            for m in _CALL.finditer(prose) if not _SIGNATURE.fullmatch(m.group())]
    out += [f"the operator {op.strip()!r} is outside a code span" for op in OPERATORS if op in prose]
    if re.search(r"(?<!/)\{", prose):
        out.append("a `{` that does not follow `/` is outside a code span")
    return out


def _is_text(value) -> bool:
    return isinstance(value, str) and value.strip() != ""


def _inputs(key: dict) -> list:
    return key["inputs"] if isinstance(key["inputs"], list) else []


def _path_and_line(entry: str) -> tuple[str, int]:
    path, _, line = entry.rpartition(":")
    return path, int(line)


def question_problems(label: str, text: str, key: dict, conv: tuple[int, str, tuple[str, ...]]) -> list[str]:
    """The problems of a question text of the wide set against its key and the conventions (module text)."""
    paragraphs = text.split("\n\n")
    if len(paragraphs) != 5 or "\r" in text or any(p != p.strip() for p in paragraphs):
        return [f"{label}: the question is not the five paragraphs of the wide set: first sentence, task, "
                "conventions, answer sentence, answer format"]
    head, task, paragraph, sentence, _ = paragraphs
    out = []
    if head != sets.HEAD.format(root="{root}", product=key["product"]):
        out.append(f"{label}: the first paragraph is not sets.HEAD for the product {key['product']}")
    words = len(task.split())
    if not 1 <= words <= MAX_TASK_WORDS:
        out.append(f"{label}: the task has {words} words, not 1 to {MAX_TASK_WORDS}")
    if paragraph != conv[1]:
        out.append(f"{label}: the third paragraph is not the conventions paragraph of wide-conventions.txt")
    if sentence not in conv[2]:
        out.append(f"{label}: the fourth paragraph is not one of the answer sentences of wide-conventions.txt")
    inputs, spans = _inputs(key), _SPAN.findall(task)
    out += [f"{label}: the input {item!r} is no code span of the task" for item in inputs if item not in spans]
    out += [f"{label}: the task: {problem}" for problem in source_text_problems(task, inputs)]
    return out


def key_problems(label: str, key: dict, version: int) -> list[str]:
    """The problems of a key of the wide set (module text); `version` is the version of the conventions file."""
    out = []
    if key["tree"] != key["product"]:
        out.append(f"{label}: the tree {key['tree']} is not the product {key['product']}")
    if key["lang"] not in LANGS:
        out.append(f"{label}: the lang {key['lang']!r} is not one of {', '.join(LANGS)}")
    pick = key["pick"]
    if not (isinstance(pick, dict) and set(pick) == {"sample", "rule"} and pick["sample"] == SAMPLE
            and _is_text(pick["rule"])):
        out.append(f"{label}: the pick is no object with the sample {SAMPLE} and a rule")
    if key["key_file"] is not None:
        out.append(f"{label}: the key_file of a key of the wide set is null, not {key['key_file']!r}")
    name = f"{key['product']}-{key['family']}-{key['name']}"
    if key["question"] != name:
        out.append(f"{label}: the question is not <product>-<family>-<name> ({name})")
    if key["conventions"] != version:
        out.append(f"{label}: the conventions {key['conventions']!r} are not the version {version} of "
                   "wide-conventions.txt")
    out += [f"{label}: the field {field} is no text" for field in ("symbol", "name", "source", "hidden", "naive")
            if not _is_text(key[field])]
    if not (isinstance(key["inputs"], list) and all(isinstance(item, str) for item in key["inputs"])):
        out.append(f"{label}: the field inputs is no list of texts")
    chains = key["chains"]
    if not isinstance(chains, dict):
        out.append(f"{label}: the chains are no object")
        chains = {}
    else:
        lines = {entry for entries in key["answer"].values() for entry in entries}
        out += [f"{label}: no chain for {line}" for line in sorted(lines - set(chains), key=_path_and_line)]
        out += [f"{label}: a chain for {line}, which is in no answer list" for line in sorted(set(chains) - lines)]
        out += [f"{label}: the chain of {line} is no text" for line, chain in chains.items() if not _is_text(chain)]
    inputs = _inputs(key)
    for line, chain in chains.items():
        if isinstance(chain, str):
            out += [f"{label}: the chain of {line}: {problem}" for problem in source_text_problems(chain, inputs)]
    rule = pick.get("rule") if isinstance(pick, dict) else None
    for field, value in (("symbol", key["symbol"]), ("pick.rule", rule), ("source", key["source"]),
                         ("hidden", key["hidden"]), ("naive", key["naive"])):
        if isinstance(value, str):
            out += [f"{label}: {field}: {problem}" for problem in source_text_problems(value, inputs)]
    return out
