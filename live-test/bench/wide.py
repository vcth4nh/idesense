"""The wide question set of the agent benchmark: its kinds, its languages, its conventions, the rule "no source text".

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
span.
"""
import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
FAMILIES = ("trace", "overrides", "writers", "origins", "wrapper", "dispatch", "taint", "config")
LANGS = ("go", "python", "java", "kotlin", "typescript", "javascript", "php", "rust")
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
