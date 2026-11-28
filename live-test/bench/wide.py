"""The wide question set of the agent benchmark: its kinds, its languages and its conventions.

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
