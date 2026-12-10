# Questions of the agent benchmark

This folder holds the questions of the agent benchmark of IdeSense, a plugin that gives coding
agents the code-analysis engines of a JetBrains IDE (see the [README](../../../README.md) of the
repository). A question asks a coding agent
for a closed list of source lines of an open source product at a pinned release: for example each
implementer of an interface, or each caller of a function. Each question has a key with the
correct answer. You can score any agent on these questions with Python 3.10 or later and git: you
need no IDE, no container and no data of the maintainers.

The folder has two sets of questions:

- **The first set.** Each question is about one symbol of the product caddy or beets. The set
  makers of the harness made these questions.
- **The wide set.** It has one product for each of eight languages, and eight kinds of question.
  It has 64 questions, 8 for each language. The products of Java, Kotlin and PHP have more
  questions about a data flow (the kinds `origins` and `taint`), so the kinds do not have the same
  count ([METHOD.md](../../METHOD.md), section 5.1). A maker chose each target by hand and derived
  its key. A second method checked the key. A blind answer is an answer of an agent that gets
  only the question text and the checkout of the product. A referee read the source and decided
  each line where a blind answer and the key differ. The referee is a second agent of a
  maintainer ([METHOD.md](../../METHOD.md), section 3.5).

## Files

| Path (below `live-test/bench/`) | Content |
|---|---|
| `questions/<name>.md` | The text of the task that the agent gets |
| `keys/<name>.json` | The key of the question: the product, its pin, and the answer lines by class |
| `keys/verdicts/<name>.jsonl` | The verdicts of a referee on the lines where an answer of a batch of the maintainers and the key differ ([METHOD.md](../../METHOD.md), section 6.1). You do not need them to score an agent |
| `score.py` | The score of one answer against one key |

A name is in lowercase. A name of the first set holds the product (or the planted tree), the
family and the symbol, for example `caddy-impls-validator`. A name of the wide set is
`<product>-<kind>-<target>`, for example `vitess-trace-utf8mb4-0900-ai-ci.collate`. `<name>.md`
and `<name>.json` belong together.

## A question

A question file holds the complete text of the task. `{root}` stands for the absolute path of the
checkout of the product. The last paragraph of the text gives the answer format. Each path of an
answer is relative to the root of the checkout, and each line number starts at 1.

A question of the wide set has five paragraphs: the first sentence, the task, the conventions
paragraph, one answer sentence and the answer format. The conventions paragraph is the same in
each question of the wide set. It says what counts as a part of the answer and how to read the
task. The answer sentence says which line the answer gives for each thing of the list, for
example the line that holds the name of a function, or the line of a call. The task names no
mechanism.

## A key

| Field | Content |
|---|---|
| `question` | The name of the question |
| `old_ids` | The ids that the question had before the tracked files. A run record of an earlier batch of the maintainers names the question by one of them. You do not need them to score an agent |
| `product` | The product |
| `pin` | The release tag of the product |
| `tree` | The tree of the question: the product name, or `<product>-plant-<n>` for a planted tree (see "Planted trees"). For the wide set: the product |
| `family` | What the question asks for: one of the five families of the first set (`refs`, `impls`, `rename`, `callers` or `dyncallers`), or one of the eight kinds of the wide set (`trace`, `overrides`, `writers`, `origins`, `wrapper`, `dispatch`, `taint` or `config`). The table is in [METHOD.md](../../METHOD.md), section 5.1 |
| `lang` | `go`, `python`, `java`, `kotlin`, `typescript`, `javascript`, `php` or `rust` |
| `symbol` | The first set: the id of the symbol in the key file that `key_file` names: `go:<package path>.<name>`, `py:<dotted name>`, or `plant:<language>:<tree>:<name>` for a planted name. The wide set: the target of the question in the words of its task |
| `name` | The first set: the name of the symbol in the question. The wide set: the target part of the question name |
| `answer` | Three lists of `<path>:<line>`: `required`, `forbidden` and `not_counted` |
| `pick` | How the question was chosen. `sample` is the kind of the pick: `hard` (a rule chose the symbol for one class of difficult case), `random` or `control` (a seeded choice among the symbols that fit a size condition), or `hand` (a maker chose the target by hand and derived the key). `rule` is the sentence of the rule. For `hand`, `rule` says in one sentence what makes the question hard. See [METHOD.md](../../METHOD.md), section 5.1 |
| `key_file`, `source` | `key_file`: the file from which the answer comes. It holds one record for each symbol of the tree, it is on the machine of the maintainers and not in git, and the tools of [keygen](../../keygen/README.md) make it again. `source`: one sentence that says how the answer was made, for example `name resolution of the Go compiler library (go/types)`. For the wide set, `key_file` is null. `source` has two or three sentences: the derivation of the maker and the second method, with the count of required lines that the second method saw. You do not need these fields to score an agent |

A key of the wide set has five more fields:

| Field | Content |
|---|---|
| `conventions` | The version of the conventions that the key follows. The conventions are in the file `live-test/bench/wide-conventions.txt` |
| `chains` | A short text for each line of the three lists: why the line has its class. Read it when an answer and the key differ |
| `hidden` | The mechanism that the task does not name |
| `naive` | What the maker expects a text search, a plain usage search and a call hierarchy to give. No maker called an IDE: it is a prediction, not an observation |
| `inputs` | The input values that the task gives. They are no source text of the product |

The classes of `answer`:

- `required`: an exact answer has each of these lines.
- `forbidden`: an exact answer has none of these lines, for example a line with the same name that
  is another symbol.
- `not_counted`: the answer can have these lines or not. They do not change the score.

Each other line of an answer is a false line, as a `forbidden` line is. A key holds positions,
names and classes, and no source text of the product.

## Score an agent

Get a checkout of this repository. Run the commands from its root. The steps are the same for both
sets. A question of the wide set needs the checkout of its product at the pin.

1. **Check out the product at the pin.** The repository of each product is the field `repo` (a
   GitHub `<owner>/<name>`) of its entry in `live-test/real-products/products.json`: the entry
   whose field `folder` is the `product` of the key.

   ```bash
   git clone --depth 1 --branch <pin> https://github.com/<repo> <checkout>
   ```

   The benchmark gives the agent a copy of the checkout with none of these paths:

   - the files `CLAUDE.md`, `AGENTS.md`, `GEMINI.md` and `.cursorrules`, in each folder;
   - the file `.github/copilot-instructions.md`;
   - the folders `.claude`, `.cursor`, `.idea` and `.venv`, in each folder;
   - each path of the field `left_out` of the product in `live-test/bench/products.json`, for
     example the folder `.agents` of vitess and ruff.

   Remove them from the checkout for a run that is comparable with the benchmark. Keep the folder
   `.git`: the score reads the files of the checkout with `git ls-files`. The copy of the
   benchmark has no `.git` of the product. It is a new git repository with one commit.
2. **Give the agent the question.** Replace `{root}` with the absolute path of the checkout, and
   give the text to the agent as its task, in the checkout:

   ```bash
   sed "s|{root}|$(cd <checkout> && pwd)|g" live-test/bench/questions/<name>.md
   ```

   The arm of the benchmark with no plugin (arm `C` in [METHOD.md](../../METHOD.md), section 5.2)
   gives this text and nothing more. It also gives Claude Code the JSON schema of the answer, with
   the option `--json-schema`:

   ```json
   {"type": "object", "properties": {"sites": {"type": "array", "items": {"type": "string"}}}, "required": ["sites"], "additionalProperties": false}
   ```

   An agent with no such option gets the answer format from the last paragraph of the question.
   The keys are public, so an agent that can
   read this repository or the web can find the answer: read the transcript of a run for an
   access to `bench/keys`.
3. **Score the answer.** Write the answer of the agent into a file, for example `answer.json`,
   and run:

   ```bash
   python3 live-test/bench/score.py live-test/bench/keys/<name>.json answer.json --root <checkout>
   ```

## The answer format

The answer is the JSON object `{"sites": ["<path>:<line>", ...]}`.

- An entry is `path:line` or `path:line:column`. The script drops the column.
- A path is relative to the root of the checkout, or absolute below the path of `--root`. A
  leading `./` goes.
- An entry is invalid when it has no line, a line range, a line below 1, a path outside the root,
  or when it is not a string. With no `--root`, each absolute path is invalid.
- Each line counts one time: two entries on one line are one answer line.
- With `--root`, an answer line whose path is no file of the checkout (`git ls-files`) is not
  scored. It counts in `outside`.

## The output

The first line is

```
exact=<True|False> tp=<n> fp=<n> miss=<n> ignored=<n> outside=<n> invalid=<n>
```

Then the script prints one line `missed <path>:<line>` for each required line that the answer does
not have, and one line `false <path>:<line>` for each false line.

| Field | Meaning |
|---|---|
| `exact` | `True` when `miss` and `fp` are 0 |
| `tp` | The answer lines that are `required` |
| `fp` | The false answer lines: `forbidden`, or not in the key |
| `miss` | The `required` lines that the answer does not have |
| `ignored` | The answer lines that are `not_counted` |
| `outside` | The answer lines whose path is no file of the checkout |
| `invalid` | The entries that cannot be read |

The benchmark computes precision as `tp / (tp + fp)` and recall as `tp / (tp + miss)`. The exit
code is 0 for an exact answer, 1 for an answer that is not exact, and 2 for an error (for example
a file that cannot be read, or an answer with no list `sites`).

## Planted trees

A question whose `tree` is `<product>-plant-<n>` is about a planted tree: a copy of the product at
the pin in which four methods with unique names got one shared name. The `name` of the key is the
shared name. A checkout at the pin does not have this name, so an agent cannot answer the question
in it. This repository holds no made planted tree. With no planted tree, leave these questions
out: their names have `-plant<n>-` after the product. The recipe of each planted tree (the four names and the shared name) is in
`live-test/keygen/trees.json`. To make a planted tree you need the harness of this repository and
more than Python: see "Trees" in [keygen/README.md](../../keygen/README.md#trees). The files of a
planted tree have the paths and the line numbers of the checkout at the pin.

## A changed question or key

A maintainer can change a key or the text of a question, in a commit that a maintainer reviews.
The question keeps its name. A maintainer can also replace a question with a new question that has
a new name. Then a summary of an earlier batch can name a question that is no longer in this
folder. A batch is a set of runs of the benchmark by the maintainers. The
summaries of the batches are in `live-test/bench/ledger/`. To compare a score with a batch of the
maintainers, use the question and key files of the same commit.

**For the maintainers.** Each batch records the SHA-256 of the question file and of the key file
of each question. A batch before a change and a batch after it do not compare for that question.
After a change of a question text, the maintainers answer the new text one time with the control
arm (arm `C`: an agent with no plugin tools). They review each line where this answer and the key
differ. After this review, a batch can use the text.

## More

How the questions were chosen, what each family asks and how the benchmark scores a batch:
[METHOD.md](../../METHOD.md), section 5. The batches of the maintainers and their results:
`live-test/bench/ledger/`.
