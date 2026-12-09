"""Triage of the runs of a batch: measures and flags of each run, tables, paired differences and adoption.

    python3 -m bench.triage report -batch <name> [-out <dir>] [-rescore]   (run from live-test)
    python3 -m bench.triage table -batch <name>
    python3 -m bench.triage ledger -batch <name> [-out <dir>] [-rescore]
    python3 -m bench.triage diffs -batch <name> [-out <dir>]

The input is a batch folder `RUNS/<batch>/` of `bench.runner`: one folder for each run, with `run.json`,
`transcript.jsonl` and `proxy.jsonl`. A folder `<run id>.invalid-<k>` or `<run id>.api-error-<k>` is a try that the
batch set aside: it is counted, not read. A folder with no `run.json` is counted as `unfinished`. The module makes no
model call, starts no container and calls no IDE.

Outcomes: an EXCLUDED run is no measurement (counted, in no mean). The score of an ANSWER_OUTCOMES run counts. A
FAILED run has f1, precision and recall 0 and exact False. A `stopped` run (`-stop-after-tools`) is only in the
adoption table, also when it has an answer.

The question of a run is the field `question` of `run.json`. An old record has the field `challenge` and no
`question`: its question is the tracked question whose `old_ids` hold the challenge id (`qfiles.by_old_id`), or the
challenge id itself when no tracked key has it (`load_batch`). A record with neither field is a ValueError. The key
of a run is the tracked key of its question (`qfiles.load_key`), and its line classes are `score.line_classes`. The tree root of a question is its slot path
(`trees.load_slots`). A site of an IDE result with an absolute path below the root is made relative to the root, as
`score.parse_sites` does; another site stays as it is. A line that is in no answer list of the key has no class.

A run is left out when its question file changed after the run (`old_text`): its `question_sha256` is a text, and
it is not the SHA-256 of the present question file (`qfiles.question_path`), or that file does not exist. Such a
run answered another text. `batch_of` moves it from the runs to `left_out`, so no table and no line of `runs.jsonl`
holds it. The section "Batch" counts it and names its question, and the ledger gives its cost. `table` lists it. A
record with no `question_sha256` stays. The other runs of the question stay too: a batch can go on after a change
of the text.

`report` writes into `-out` (default `RUNS/<batch>.triage/`):
- `runs.jsonl`: one JSON object for each run, sorted by id: `id`, `question`, `model`, `arm_label`, `n`, `outcome`,
  `oom_killed` (of `run.json`; null with no field), the measures (`measures`), the flags (`flags`) and
  `plugin_wrong_control_right` (`batch_flags`). A set of sites is a sorted list of `path:line`.
- `summary.md`, with one Markdown table in each section: "Batch" (the run count of each outcome, set aside,
  unfinished, left out (changed question), the total cost of the runs; then a sentence that names the questions of
  the left-out runs), "Memory limit" (`memory_rows`: for each product, the runs (the runs of the line `runs` of
  "Batch": also the EXCLUDED and the `stopped` runs, but no left-out run), the runs at the memory limit
  (`oom_killed` true), the runs with no value (`not read`: `oom_killed` null or absent) and at most FLAG_IDS ids of
  the runs at the limit; then, when a left-out run reached the limit, a sentence with the count and at most FLAG_IDS
  ids of these left-out runs), "By question, model and arm" (`summary_rows`), "By language, model and
  arm" and "By kind, model and arm" (`group_rows`), "Paired differences" (`paired`: each plugin arm - C, and each arm
  of PF_BASED (PFN, PFR, PFL, PFG, PFI, PFS and PFK) and arm PF with a variant (`PF-<variant>`) - PF; after the lines
  of the questions of a model, an arm and a base, the line `all` has the means over the questions and, for each
  difference, its mean and its 95 % interval from `bootstrap`), "Paired differences by language" and "Paired
  differences by kind" (`paired_group_rows`), "Adoption" (`adoption_rows`) and "Flags" (for each flag the count of the
  runs where it is true or above 0, and at most FLAG_IDS run ids). The tables give the arms in the order of
  `runner.ARMS` (C, P, PS, PF, PFN, PFR, PFL, PFG, PFI, PFS, PFK). Numbers: 3 decimals for scores and shares, 4 for
  USD, 1 for seconds and the means of counts, 0 for tokens; `-` for None.
  A row of the four tables by language and by kind holds the questions of one set and one value of the field `lang`
  or `family` of their keys (GROUPS). The column `set` (`set_of`) keeps the two question sets apart: `first` for a
  key of the five families of the first set (`sets.FAMILIES`), `wide` for a key of a kind of `wide.FAMILIES`. The
  unit is the question: a measure of a group is the mean over its questions of the measure of each question (a row
  of `summary_rows` or of `paired`), not the mean over the runs. The columns `questions`, `runs` and `excluded` are
  counts. The rows come in the order of SETS, then of the languages `wide.LANGS` or of the kinds `sets.FAMILIES` and
  `wide.FAMILIES` (another value comes after them, by its text), then of the model and of the arm (and of the base).

The flags of a run (`flags`) and of a batch (`batch_flags`). A COUNT is a number, a MARK is true or false, and a
LIST holds sites (`path:line`) or texts. The table "Flags" counts the runs whose flag is true, above 0 or not empty.
`ide_calls`, `ide_tools` and `text_after_ide` describe what the agent did: a value above 0 is no problem. For each
other flag that is set, read the transcript of the run (`transcript.jsonl` in its run folder). The accepted list of
the audit is `live-test/audit/accepted/<product>.jsonl`.
- `no_plugin_call` (mark): a run of a plugin arm that is not EXCLUDED made no IDE call. In arm `P` this is the
  adoption that the arm measures. In an arm with `runner.PF_SENTENCE`, the agent did not follow the sentence: read
  why.
- `ide_calls` (count): the IDE calls, the tool uses whose name starts with `claude_code.IDE_PREFIX`.
- `ide_tools` (an object): the count of the IDE calls of each tool.
- `ide_error` (count): the IDE results with `is_error` true, plus the `tools/call` lines of the proxy log with
  `refused` true. Read `ide_error_texts` and the input of each call: a wrong input of the agent, a tool that the
  proxy refused, or a defect of the plugin.
- `anchor_error` (count): the IDE results that are an error (`is_error`, or a text `error` in the result JSON) and
  hold a text of ANCHOR_PHRASES in their first TEXT_CHARS characters: the IDE found no symbol or no file at the
  input. Compare the input with the source: a wrong position of the agent, or a defect of the plugin.
- `ide_error_texts` (list): the distinct texts of the IDE results with `is_error` true, at most ERROR_TEXTS, each
  cut to TEXT_CHARS characters. The ledger summary shows only the run ids: read the texts in `runs.jsonl`.
- `has_more_no_cursor` (count): the IDE results with `hasMore` true after which the run made no IDE call with the
  argument `cursor`: the agent did not read the next page, and the answer can lack the lines of that page.
- `ide_forbidden_lines` (list): the `forbidden` lines of the key that an IDE result of the run holds (each pair of
  `file` and `line` of the result JSON). Look for them in the accepted list of the audit.
- `answer_repeats_ide_forbidden` (count): the lines of `ide_forbidden_lines` that the answer holds too.
- `ide_missed_required` (list): for a run with an IDE call, the `required` lines of the key that no IDE result of the
  run holds; empty for a run with no IDE call. A line is absent when the tool did not give it, or when the agent
  did not ask a tool that gives it: read the calls. Look for the lines in the accepted list of the audit.
- `answer_miss_not_in_ide` (count): the lines of `ide_missed_required` that the answer does not hold either.
- `text_after_ide` (count): the text searches after the first IDE call: the uses of `claude_code.TEXT_TOOLS`, and
  the shell commands with `grep`, `rg`, `ag` or `ack`.
- `edit_then_ide_no_sync` (count): the IDE calls after an edit (`claude_code.EDIT_TOOLS`) with no call of
  `ide_sync_files` in between: the IDE can answer for the old text of the file. Read the edits and these results.
- `repo_access` (mark): the run can read its key (the next paragraph). Read the tool uses, and find out if the agent
  read a key or a question.
- `leak_words` (an object): the words with a count above 0 in the field `leak_words` of `run.json`, each with its
  count. The runner counts the words of `runner.LEAK_WORDS` in the transcript: such a word can name the benchmark.
  Find where the transcript has the word, and what the agent saw. A record with no field `leak_words` (an older runner)
  gives an empty object.
- `plugin_wrong_control_right` (mark, `batch_flags`): a run of a plugin arm with an ANSWER_OUTCOMES or FAILED outcome
  is not exact, and the same question and model has runs of arm `C` (label `C`) with such an outcome, each exact.
  Read `ide_missed_required` and `ide_forbidden_lines` of the run, and look for its lines in the accepted list of
  the audit.

The flag `repo_access` is true when the input of a tool use of `claude_code.REPO_TOOLS` (`Bash`, `WebFetch`,
`WebSearch`) holds, with no case, the text REPO_TEXT (`bench/keys`) or the slug `<owner>/<repository>` of the remote
`origin` of this repository. The tracked keys are public, so such a run can read its key. `repo_slug` reads the slug
at run time (`git remote get-url origin` in `settings.repo_root()`) from a URL
`https://github.com/<owner>/<repository>[.git]` or `git@github.com:<owner>/<repository>[.git]`; with no git, no
remote or another URL there is no slug, and only REPO_TEXT counts. No file holds the slug. The names of the tools of
Claude Code (the text search, edit and shell tools, the prefix of an MCP tool, the answer tool) are in
`bench.claude_code`.

`table` prints one line for each run: question, arm label, model, n, outcome, tp, fp, miss, exact, USD, turns,
seconds, tool calls, IDE calls.

`ledger` writes `<-out>/<date>-<batch>.md` (default `-out`: LEDGER, `live-test/bench/ledger/`), the tracked summary of
the batch. A maintainer compares batches by reading these files; the run folders stay in the data root. `<date>` is
the date of the earliest `started` of the runs, also of the left-out runs (UTC, as the runner writes it); a batch whose
runs have no `started` is a ValueError. A second call writes the file again. The summary holds, in this order: the batch
name and the date; a note when `qfiles.rescore` of this batch only (no other batch is read) gives `different` runs (the
runner scored them with an earlier key; its last sentence names the scores of the tables); the plan (`plan.json` of the
batch, or a sentence that there is no stored plan); the versions of the recorded manifest (`manifest.json`: the plugin
version of each product, the agent version of each image record (`claude_versions`; an older record without it gives the
agent pin of `live-test/manifest.json` at the batch start), `plan_models`, `image_ids`, the repository commit with the
word `dirty`, the login kind, and the IDEs BENCH_IDES of `machine_ides`), then, also for a batch with no recorded
manifest, the plugin versions and the image ids of each product and the models of the run records (the values that the
runs had); the sections of summary.md after its batch folder line; the total cost of the runs, of the left-out runs when
there are any, and, when the batch has set-aside tries, of the tries (`cost_usd` of their `run.json`). It holds no path
and no text of a transcript: no table of summary.md holds a free text field of a run (the flag `ide_error_texts` shows
the run count and the run ids). `ledger` writes nothing else. The note counts only the runs of the tables, with and
without `-rescore`. It does not count a run that the report leaves out (a changed question file): `qfiles._rescored`
gives the status of that run.

`-rescore` (`report`, `ledger`) scores each run of the tables again with its present tracked key, as `qfiles rescore`
does (`qfiles._rescored`: the stored answer, the tracked key and the master manifest `TREES/<tree>.manifest`). A run
with the status `equal` or `different` gets the new score. A run with no answer keeps its stored score. The tables (of
summary.md and of the ledger), the measures of `runs.jsonl` and the flag `plugin_wrong_control_right` then use the new
scores. A left-out run gets no new score, and it is in no table. After the line of the batch folder, summary.md has a
sentence with the count of the runs whose new score differs from the stored score. The count holds each run of the
tables with an answer, also a run whose score no table uses (an outcome that is not in ANSWER_OUTCOMES, for example
`invalid` or `error`). The note of the ledger counts in the same way. The last sentence of the note of the ledger
says that the tables show the scores of the present keys. With no option, the tables show the stored scores: a report
of an earlier batch gives the same numbers again.

`diffs` writes `<-out>/diffs.jsonl` (default `-out`: `RUNS/<batch>.triage/`), the list for the referee of
`bench.verdicts`. It has one JSON object for each distinct difference between an answer and its tracked key. Only the
runs with an outcome of ANSWER_OUTCOMES count. As in the report, a run that `batch_of` leaves out (a changed question
file) is in no row. An answer line whose path is no file of the master manifest of its tree (`qfiles.tree_files`) is
`outside`, as in the score, and it is no difference. The kind of a difference is one of `verdicts.KINDS`, and the module
text of `bench.verdicts` defines each kind. A `not_counted` line is no difference. The fields, in this order:
`question`, `line` (`path:line`), `kind`, `key_sha256` (the SHA-256 of the present key file, `verdicts.key_sha256`),
`runs` (the runs with the difference), `answers` (the runs of the question with an outcome of ANSWER_OUTCOMES), `arms`
({arm label: the runs with the difference}, in the order of `_arm_order`), `ids` (the sorted ids of the runs with the
difference), `chain` (`chains[line]` of the key when `chains` is an object with the line, else null), `verdict` and
`reason` (of the verdict of the line and the kind in `verdicts.VERDICTS`), and `old` (true when the `key_sha256` of that
verdict is not the SHA-256 of the present key file, else false). With no verdict, `verdict`, `reason` and `old` are
null. The rows are sorted by question, path, line number and the order of `verdicts.KINDS`. The file is local data of
the batch: it holds lines `path:line` and the texts of the tracked keys and verdicts, and no source text. `diffs` prints
the path, then the line `<d> differences in <q> questions: <n> with a verdict of the present key, <n> with a verdict of
another key state, <n> with no verdict` (with `difference` and `question` for a count of 1).

Exit codes: 0 done; 2 the batch folder does not exist, or a key or a run cannot be read, or (`ledger`) no run has a
start time, or (`ledger`, `-rescore`, `diffs`) the master manifest of a tree cannot be read, or (`diffs`) a verdict
file cannot be read (`verdicts.load`).
"""
import argparse
import collections
import json
import math
import os
import random
import re
import subprocess
import sys

from bench import claude_code, qfiles, runner, score, sets, verdicts, wide
from common import benchproducts, manifest, settings, trees

RUNS = runner.RUNS
SLOTS_FILE = trees.SLOTS_FILE
LEDGER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ledger")
BENCH_IDES = tuple(benchproducts.IDES)  # the IDEs of the benchmark: their folders in `machine_ides`

# The arms whose labels have the base PF too (`paired`), in the order of runner.ARMS.
PF_BASED = ("PFN", "PFR", "PFL", "PFG", "PFI", "PFS", "PFK")
EXCLUDED = ("invalid", "api_error", "key_leak")       # no measurement: counted, not in any mean
ANSWER_OUTCOMES = ("ok",)                              # the score of run.json counts
FAILED = ("timeout", "no_answer", "error")             # a run of the agent with no usable answer: f1 0, exact False
# `stopped` runs are only in the adoption table.
ANCHOR_PHRASES = ("No named element at position", "Could not resolve symbol", "Symbol not found in project files",
                  "File not found")
TEXT_COMMAND = re.compile(r"(?<![\w.-])(?:grep|rg|ag|ack)(?![\w.-])")
SYNC_TOOL = "ide_sync_files"
SET_ASIDE = re.compile(r"\.(?:invalid|api-error)-[0-9]+$")
TOKEN_FIELDS = ("input_tokens", "output_tokens", "cache_creation_input_tokens", "cache_read_input_tokens")
TEXT_CHARS = 200     # the characters of `text` of an IDE result
ERROR_TEXTS = 5      # the distinct error texts of a run
FLAG_IDS = 10        # the run ids of a flag in summary.md
BOOTSTRAP = (0.025, 0.975)
FLAGS = ("no_plugin_call", "ide_calls", "ide_tools", "ide_error", "anchor_error", "ide_error_texts",
         "has_more_no_cursor", "ide_forbidden_lines", "answer_repeats_ide_forbidden", "ide_missed_required",
         "answer_miss_not_in_ide", "text_after_ide", "edit_then_ide_no_sync", "repo_access", "leak_words",
         "plugin_wrong_control_right")
REPO_TEXT = "bench/keys"
SLUG = re.compile(r"(?:https://github\.com/|git@github\.com:)([^/\s]+/[^/\s]+?)(?:\.git)?")
MEANS = ("f1", "precision", "recall", "cost_usd", "seconds", "turns", "tool_calls", "ide_calls", "tokens")
PAIRED = ("f1", "exact", "cost_usd", "seconds", "tool_calls")
DIGITS = {"f1": 3, "precision": 3, "recall": 3, "exact": 3, "adoption": 3, "share": 3, "cost_usd": 4,
          "seconds": 1, "turns": 1, "tool_calls": 1, "ide_calls": 1, "tokens": 0}
NAMES = {"cost_usd": "USD", "tool_calls": "tool calls", "ide_calls": "IDE calls"}
SETS = ("first", "wide")  # the question sets (`set_of`), in the order of the tables
# The groups of the tables by language and by kind: the field of the key -> (the column, the order of the values).
GROUPS = {"lang": ("language", wide.LANGS), "family": ("kind", sets.FAMILIES + wide.FAMILIES)}


# ---------------------------------------------------------------- runs

def arm_label(rec: dict) -> str:
    """The arm part of the run id (`runner.run_id_of`): `C`, `P`, `PS-rule`, `PF`, `P-instructions`, `C-no-tools`,
    `PS-rule-stop-5`, ..."""
    args = argparse.Namespace(question="", model="", n=0, arm=rec["arm"], aid=rec.get("aid"),
                              variant=rec.get("variant"), no_tools=rec.get("no_tools"),
                              stop_after_tools=rec.get("stop_after_tools"), env_scrub=rec.get("env_scrub"))
    return runner.run_id_of(args).split("__")[1]


def load_batch(batch_dir: str) -> dict:
    """{"runs": the run.json records sorted by id, each with "folder" and "question" (module text); "set_aside": n;
    "unfinished": n}."""
    runs, set_aside, unfinished, old_ids = [], 0, 0, None
    for name in sorted(os.listdir(batch_dir)):
        folder = os.path.join(batch_dir, name)
        if not os.path.isdir(folder):
            continue
        if SET_ASIDE.search(name):
            set_aside += 1
            continue
        path = os.path.join(folder, "run.json")
        try:
            with open(path, encoding="utf-8") as f:
                rec = json.load(f)
        except FileNotFoundError:
            unfinished += 1
            continue
        except ValueError as e:
            raise ValueError(f"{path}: {e}") from None
        rec["folder"] = folder
        if not rec.get("question"):
            if not rec.get("challenge"):
                raise ValueError(f"{path}: the run record has no question and no challenge")
            if old_ids is None:
                old_ids = qfiles.by_old_id(qfiles.KEYS)
            rec["question"] = old_ids.get(rec.get("challenge"), rec.get("challenge"))
        runs.append(rec)
    runs.sort(key=lambda r: r["id"])
    return {"runs": runs, "set_aside": set_aside, "unfinished": unfinished}


def old_text(records: list[dict]) -> list[dict]:
    """The records whose `question_sha256` is a text that is not the SHA-256 of the present question file (None
    with no file), in their order. One file read for each question."""
    present, out = {}, []
    for rec in records:
        digest = rec.get("question_sha256")
        if not isinstance(digest, str):
            continue
        name = rec["question"]
        if name not in present:
            present[name] = manifest.file_sha256(qfiles.question_path(name, qfiles.QUESTIONS))
        if digest != present[name]:
            out.append(rec)
    return out


def batch_of(batch_dir: str) -> dict:
    """`load_batch`, with the records of `old_text` moved from "runs" to the new list "left_out" (module text)."""
    batch = load_batch(batch_dir)
    old = {rec["id"] for rec in old_text(batch["runs"])}
    batch["left_out"] = [rec for rec in batch["runs"] if rec["id"] in old]
    batch["runs"] = [rec for rec in batch["runs"] if rec["id"] not in old]
    return batch


def _count(tools: dict | None, pred) -> int | None:
    return None if tools is None else sum(n for name, n in tools.items() if pred(name))


def measures(rec: dict) -> dict:
    """f1, precision, recall, exact (module text: None for EXCLUDED and `stopped`), cost_usd, turns, seconds,
    tool_calls (without StructuredOutput), ide_calls and tokens of `usage`."""
    out = dict.fromkeys(("f1", "precision", "recall", "exact"))
    score, outcome = rec.get("score"), rec.get("outcome")
    if outcome in ANSWER_OUTCOMES and score:
        p, r = score["precision"], score["recall"]
        out.update(f1=2 * p * r / (p + r) if score["tp"] else 0.0, precision=p, recall=r, exact=score["exact"])
    elif outcome in FAILED:
        out.update(f1=0.0, precision=0.0, recall=0.0, exact=False)
    tools, usage = rec.get("tools"), rec.get("usage")
    out.update(cost_usd=rec.get("cost_usd"), turns=rec.get("turns"), seconds=rec.get("seconds"),
               tool_calls=_count(tools, lambda name: name != claude_code.ANSWER_TOOL),
               ide_calls=_count(tools, lambda name: name.startswith(claude_code.IDE_PREFIX)),
               tokens=sum(usage.get(k) or 0 for k in TOKEN_FIELDS) if isinstance(usage, dict) else None)
    return out


# ---------------------------------------------------------------- transcript

def _events(lines):
    """The JSON objects of the lines (str, bytes or already a dict)."""
    for raw in lines:
        event = raw if isinstance(raw, dict) else claude_code.event(raw)
        if event is not None:
            yield event


def _blocks(event: dict, kind: str) -> list[dict]:
    message = event.get("message")
    content = message.get("content") if isinstance(message, dict) else None
    return [b for b in content if isinstance(b, dict) and b.get("type") == kind] if isinstance(content, list) else []


def _calls(lines) -> list[dict]:
    """Each tool use of the transcript in order, one time for each block id (as `claude_code.parse_transcript`
    counts them): `index`, `name`, `input` and `result` (the tool_result block with the same id, or None)."""
    calls, seen, results = [], set(), {}
    for event in _events(lines):
        inputs = {b.get("id"): b.get("input") for b in _blocks(event, "tool_use")}
        for block_id, name in claude_code.tool_uses(event):
            if block_id is not None:
                if block_id in seen:
                    continue
                seen.add(block_id)
            calls.append({"index": len(calls), "id": block_id, "name": name, "input": inputs.get(block_id)})
        for block in _blocks(event, "tool_result"):
            results.setdefault(block.get("tool_use_id"), block)
    for call in calls:
        call["result"] = results.get(call["id"]) if call["id"] is not None else None
    return calls


def _tool(name: str) -> str:
    return name.rsplit("__", 1)[-1]


def _text(content) -> str:
    """The text of a tool result: a string, or the joined `text` parts of a list of blocks."""
    if isinstance(content, list):
        return "".join(b["text"] for b in content
                       if isinstance(b, dict) and b.get("type") == "text" and isinstance(b.get("text"), str))
    return content if isinstance(content, str) else ""


def _walk(value, sites: set) -> bool:
    """Add each `(file, line)` of the JSON value to `sites`; True when a key `hasMore` has the value true."""
    more = False
    if isinstance(value, dict):
        line = value.get("line")
        if isinstance(value.get("file"), str) and isinstance(line, int) and not isinstance(line, bool):
            sites.add((value["file"], line))
        more = value.get("hasMore") is True
        for item in value.values():
            more = _walk(item, sites) or more
    elif isinstance(value, list):
        for item in value:
            more = _walk(item, sites) or more
    return more


def _ide_result(call: dict) -> dict:
    out = {"tool": _tool(call["name"]), "input": call["input"], "is_error": None, "sites": set(), "has_more": False,
           "text": None, "index": call["index"], "error": None}
    block = call["result"]
    if block is None:
        return out
    text = _text(block.get("content"))
    out["is_error"] = block.get("is_error") is True
    try:
        value = json.loads(text)
    except ValueError:
        out["text"] = text[:TEXT_CHARS]
        return out
    out["has_more"] = _walk(value, out["sites"])
    if isinstance(value, dict) and isinstance(value.get("error"), str):
        out["error"] = value["error"]
    if out["is_error"] or out["error"] is not None:
        out["text"] = text[:TEXT_CHARS]
    return out


def ide_results(lines) -> list[dict]:
    """One dict for each IDE tool use (`mcp__<server>__<tool>`), in order: `tool`, `input`, `is_error` (None with no
    result), `sites` (the raw `(file, line)` of the result JSON), `has_more`, `text` (the first TEXT_CHARS characters
    of a result that is no JSON, is an error or has a str `error` in its JSON; else None), `index` (among all tool
    uses, 0-based) and `error` (the str `error` of the result JSON, or None)."""
    return [_ide_result(call) for call in _calls(lines) if call["name"].startswith(claude_code.IDE_PREFIX)]


# ---------------------------------------------------------------- flags

def _site_of(site: tuple[str, int], prefix: str | None) -> tuple[str, int]:
    """The site relative to the root (`score._site`, as parse_sites reads an answer entry), or as it is."""
    if prefix is None:
        return site
    return score._site(f"{site[0]}:{site[1]}", prefix) or site


def _answer(rec: dict) -> set[tuple[str, int]]:
    out = set()
    for entry in rec.get("answer") or []:
        path, _, line = entry.rpartition(":")
        out.add((path, int(line)))
    return out


def _text_search(call: dict) -> bool:
    if call["name"] in claude_code.TEXT_TOOLS:
        return True
    command = call["input"].get("command") if isinstance(call["input"], dict) else None
    return (call["name"] == claude_code.SHELL_TOOL and isinstance(command, str)
            and TEXT_COMMAND.search(command) is not None)


def _edit_then_ide(calls: list[dict]) -> int:
    count, edited = 0, False
    for call in calls:
        if call["name"] in claude_code.EDIT_TOOLS:
            edited = True
        elif call["name"].startswith(claude_code.IDE_PREFIX):
            if _tool(call["name"]) == SYNC_TOOL:
                edited = False
            elif edited:
                count += 1
    return count


def _has_cursor(result: dict) -> bool:
    return isinstance(result["input"], dict) and "cursor" in result["input"]


def repo_slug() -> str | None:
    """The slug `<owner>/<repository>` of the remote `origin` of this repository (module text), or None."""
    try:
        url = subprocess.run(["git", "--no-optional-locks", "-C", settings.repo_root(), "remote", "get-url", "origin"],
                             capture_output=True, text=True, timeout=60).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return None
    match = SLUG.fullmatch(url)
    return match.group(1) if match else None


def _reads_repo(call: dict, slug: str | None) -> bool:
    """True when the input of a tool use of `claude_code.REPO_TOOLS` holds REPO_TEXT or the slug, with no case."""
    if call["name"] not in claude_code.REPO_TOOLS:
        return False
    text = json.dumps(call["input"], ensure_ascii=False).lower()
    return REPO_TEXT in text or (bool(slug) and slug.lower() in text)


def flags(rec: dict, lines, proxy_lines, key, root: str | None = None, slug: str | None = None) -> dict:
    """The flags of one run (each value a count unless the name says more): `lines` are the transcript
    lines, `proxy_lines` the proxy log lines (str, bytes or dicts), `key` the tracked key of the question, `root`
    the tree root of the question (None: no site path changes) and `slug` the slug of `repo_slug` (None: only
    REPO_TEXT counts for `repo_access`)."""
    calls = _calls(lines)
    ide = [_ide_result(call) for call in calls if call["name"].startswith(claude_code.IDE_PREFIX)]
    prefix = root.rstrip("/") + "/" if root else None
    listed = {_site_of(site, prefix) for result in ide for site in result["sites"]}
    classes = score.line_classes(key)
    answer = _answer(rec)
    ide_calls = measures(rec)["ide_calls"] or 0
    tools = collections.Counter()
    for name, n in (rec.get("tools") or {}).items():
        if name.startswith(claude_code.IDE_PREFIX):
            tools[_tool(name)] += n
    errors = [result for result in ide if result["is_error"]]
    refused = sum(1 for line in _events(proxy_lines)
                  if line.get("method") == "tools/call" and line.get("refused") is True)
    forbidden = {site for site in listed if classes.get(site) == "forbidden"}
    missed = ({site for site, cls in classes.items() if cls == "required" and site not in listed}
              if ide_calls else set())
    first = ide[0]["index"] if ide else None
    return {
        "no_plugin_call": rec.get("arm") in runner.PLUGIN_ARMS and rec.get("outcome") not in EXCLUDED and not ide_calls,
        "ide_calls": ide_calls,
        "ide_tools": dict(tools),
        "ide_error": len(errors) + refused,
        "anchor_error": sum(1 for result in ide if (result["is_error"] or result["error"] is not None)
                            and any(phrase in (result["text"] or "") for phrase in ANCHOR_PHRASES)),
        "ide_error_texts": list(dict.fromkeys(result["text"] for result in errors))[:ERROR_TEXTS],
        "has_more_no_cursor": sum(1 for result in ide if result["has_more"] and not any(
            _has_cursor(later) for later in ide if later["index"] > result["index"])),
        "ide_forbidden_lines": forbidden,
        "answer_repeats_ide_forbidden": len(forbidden & answer),
        "ide_missed_required": missed,
        "answer_miss_not_in_ide": len(missed - answer),
        "text_after_ide": 0 if first is None else sum(1 for call in calls
                                                      if call["index"] > first and _text_search(call)),
        "edit_then_ide_no_sync": _edit_then_ide(calls),
        "repo_access": any(_reads_repo(call, slug) for call in calls),
        "leak_words": {word: n for word, n in (rec.get("leak_words") or {}).items() if n},
    }


def _decided(rec: dict) -> bool:
    return rec.get("outcome") in ANSWER_OUTCOMES + FAILED


def batch_flags(records: list[dict]) -> None:
    """Add `plugin_wrong_control_right` to each record: a plugin arm run with an ANSWER or FAILED outcome is not
    exact, and the same question and model has C runs (label `C`) with an ANSWER or FAILED outcome, each exact."""
    control: dict[tuple, list] = {}
    for rec in records:
        if arm_label(rec) == "C" and _decided(rec):
            control.setdefault((rec["question"], rec["model"]), []).append(measures(rec)["exact"])
    for rec in records:
        c = control.get((rec["question"], rec["model"]))
        rec["plugin_wrong_control_right"] = bool(rec.get("arm") in runner.PLUGIN_ARMS and _decided(rec)
                                                 and measures(rec)["exact"] is False and c and all(c))


# ---------------------------------------------------------------- tables

def _mean(values) -> float | None:
    values = [float(v) for v in values if v is not None]
    return sum(values) / len(values) if values else None


def _plugin_label(label: str) -> bool:
    return label.split("-", 1)[0] in runner.PLUGIN_ARMS


def _arm_order(label: str) -> tuple:
    """The sort key of an arm label: the arm in the order of runner.ARMS (C, P, PS, PF, PFN, PFR, PFL, PFG, PFI,
    PFS, PFK), then the label."""
    return runner.ARMS.index(label.split("-", 1)[0]), label


def summary_rows(records) -> list[dict]:
    """One row for each (question, model, arm label), over the runs that are not EXCLUDED and not `stopped`: `runs`,
    `outcomes`, the means of MEANS, the share `exact`, `adoption` (plugin arms: the share of runs with an IDE call;
    else None) and `excluded` (the count of EXCLUDED runs)."""
    groups: dict[tuple, list] = {}
    for rec in records:
        if rec.get("outcome") != "stopped":
            groups.setdefault((rec["question"], rec["model"], arm_label(rec)), []).append(rec)
    rows = []
    for (question, model, label), recs in sorted(groups.items(), key=lambda g: (g[0][:2], _arm_order(g[0][2]))):
        counted = [rec for rec in recs if rec.get("outcome") not in EXCLUDED]
        ms = [measures(rec) for rec in counted]
        row = {"question": question, "model": model, "arm_label": label, "runs": len(counted),
               "outcomes": dict(sorted(collections.Counter(rec["outcome"] for rec in counted).items()))}
        row.update({k: _mean(m[k] for m in ms) for k in MEANS[:3]})
        row["exact"] = _mean(m["exact"] for m in ms)
        row.update({k: _mean(m[k] for m in ms) for k in MEANS[3:]})
        row["adoption"] = _mean([(m["ide_calls"] or 0) > 0 for m in ms]) if _plugin_label(label) else None
        row["excluded"] = len(recs) - len(counted)
        rows.append(row)
    return rows


def paired(records) -> list[dict]:
    """One row for each (model, plugin arm label, base label, question) where the arm and the base both have a run
    that is not EXCLUDED and not `stopped`. The base of each plugin arm label is `C`; a label whose arm is in
    PF_BASED (`PFN<rest>`, `PFR<rest>`, `PFL<rest>`, `PFG<rest>`, `PFI<rest>`, `PFS<rest>` or `PFK<rest>`) also has
    the base `PF<rest>`, and so does a label of arm PF with a variant of runner.VARIANTS (`PF-<variant><rest>`). For
    each PAIRED measure: `<m>_arm`, `<m>_base` (the means) and `<m>_diff` (arm - base)."""
    rows = {(r["question"], r["model"], r["arm_label"]): r for r in summary_rows(records) if r["runs"]}
    out = []
    for (question, model, label), row in rows.items():
        if not _plugin_label(label):
            continue
        variant = next((v for v in runner.VARIANTS if label == f"PF-{v}" or label.startswith(f"PF-{v}-")), None)
        pf_rest = label[3:] if label.split("-", 1)[0] in PF_BASED else label[3 + len(variant):] if variant else None
        for base_label in ["C"] + (["PF" + pf_rest] if pf_rest is not None else []):
            base = rows.get((question, model, base_label))
            if base is None:
                continue
            item = {"model": model, "arm_label": label, "base_label": base_label, "question": question}
            for k in PAIRED:
                a, b = row[k], base[k]
                item.update({f"{k}_arm": a, f"{k}_base": b, f"{k}_diff": None if a is None or b is None else a - b})
            out.append(item)
    return sorted(out, key=lambda r: (r["model"], _arm_order(r["arm_label"]), _arm_order(r["base_label"]),
                                      r["question"]))


def set_of(key: dict) -> str:
    """The question set of a key: `wide` when `wide.is_wide(key)`, else `first`."""
    return "wide" if wide.is_wide(key) else "first"


def _group_order(field: str, row_set: str, group: str, model: str, label: str) -> tuple:
    """The sort key of a group row: the set in the order of SETS, the value in the order of GROUPS[field] (a value
    outside the order comes after, by its text), the model, then the arm label (`_arm_order`)."""
    order = GROUPS[field][1]
    return (SETS.index(row_set), order.index(group) if group in order else len(order), group, model,
            _arm_order(label))


def group_rows(records: list[dict], keys: dict[str, dict], field: str) -> list[dict]:
    """One row for each (set, value of `keys[question][field]`, model, arm label) over the rows of `summary_rows`:
    `set` (`set_of`), `group`, `model`, `arm_label`, `questions` (the question rows with `runs` above 0), `runs`
    (their sum), `excluded` (the sum of `excluded` of each question row of the group, also of a row with `runs` 0),
    and f1, precision, recall, exact and MEANS[3:]: the means over the question rows with `runs` above 0. Order:
    `_group_order`."""
    groups: dict[tuple, list] = {}
    for row in summary_rows(records):
        key = keys[row["question"]]
        groups.setdefault((set_of(key), key[field], row["model"], row["arm_label"]), []).append(row)
    out = []
    for (row_set, group, model, label), members in sorted(groups.items(), key=lambda g: _group_order(field, *g[0])):
        counted = [row for row in members if row["runs"]]
        item = {"set": row_set, "group": group, "model": model, "arm_label": label, "questions": len(counted),
                "runs": sum(row["runs"] for row in counted), "excluded": sum(row["excluded"] for row in members)}
        item.update({k: _mean(row[k] for row in counted) for k in ("f1", "precision", "recall", "exact") + MEANS[3:]})
        out.append(item)
    return out


def paired_group_rows(records: list[dict], keys: dict[str, dict], field: str) -> list[dict]:
    """One row for each (set, value of `keys[question][field]`, model, arm label, base label) over the rows of
    `paired`: `set`, `group`, `model`, `arm_label`, `base_label`, `questions` (the count of the rows), and for each
    PAIRED measure: `<m>_arm` and `<m>_base` (the means over the rows), and `<m>_diff`, `<m>_low` and `<m>_high`
    (`bootstrap` of the values of `<m>_diff` that are not None, in the order of the rows). Order: `_group_order`,
    then the base label (`_arm_order`)."""
    groups: dict[tuple, list] = {}
    for row in paired(records):
        key = keys[row["question"]]
        groups.setdefault((set_of(key), key[field], row["model"], row["arm_label"], row["base_label"]),
                          []).append(row)
    out = []
    for (row_set, group, model, label, base), members in sorted(
            groups.items(), key=lambda g: _group_order(field, *g[0][:4]) + (_arm_order(g[0][4]),)):
        item = {"set": row_set, "group": group, "model": model, "arm_label": label, "base_label": base,
                "questions": len(members)}
        for k in PAIRED:
            mean, low, high = bootstrap([row[f"{k}_diff"] for row in members if row[f"{k}_diff"] is not None])
            item.update({f"{k}_arm": _mean(row[f"{k}_arm"] for row in members),
                         f"{k}_base": _mean(row[f"{k}_base"] for row in members),
                         f"{k}_diff": mean, f"{k}_low": low, f"{k}_high": high})
        out.append(item)
    return out


def bootstrap(values: list[float], seed: int = 1, n: int = 10000) -> tuple[float, float, float]:
    """The mean of `values` (one difference for each question) and the 2.5 % and 97.5 % percentiles (nearest rank)
    of the means of `n` resamples with replacement (`random.Random(seed)`). Fewer than 2 values: no interval."""
    if not values:
        return None, None, None
    mean = sum(values) / len(values)
    if len(values) < 2:
        return mean, None, None
    rng = random.Random(seed)
    means = sorted(sum(rng.choices(values, k=len(values))) / len(values) for _ in range(n))
    low, high = (means[max(math.ceil(q * n), 1) - 1] for q in BOOTSTRAP)
    return mean, low, high


def adoption_rows(records) -> list[dict]:
    """One row for each (plugin arm label, model), over the runs that are not EXCLUDED (`stopped` included): `runs`,
    `ide_first` (the runs with an IDE tool in `first_tools`) and `share`."""
    groups: dict[tuple, list] = {}
    for rec in records:
        if rec.get("arm") in runner.PLUGIN_ARMS and rec.get("outcome") not in EXCLUDED:
            groups.setdefault((arm_label(rec), rec["model"]), []).append(rec)
    rows = []
    for (label, model), recs in sorted(groups.items(), key=lambda g: (_arm_order(g[0][0]), g[0][1])):
        hits = sum(1 for rec in recs
                   if any(str(name).startswith(claude_code.IDE_PREFIX) for name in rec.get("first_tools") or []))
        rows.append({"arm_label": label, "model": model, "runs": len(recs), "ide_first": hits,
                     "share": hits / len(recs)})
    return rows


def memory_rows(records: list[dict], keys: dict[str, dict]) -> list[dict]:
    """One row for each product (`keys[question]["product"]`), sorted by name: `product`, `runs`, `oom_killed` (the
    runs with `oom_killed` true), `not_read` (the runs with null or no `oom_killed`) and `ids` (the sorted ids of
    the runs with `oom_killed` true)."""
    groups: dict[str, list] = {}
    for rec in records:
        groups.setdefault(keys[rec["question"]]["product"], []).append(rec)
    rows = []
    for product, recs in sorted(groups.items()):
        ids = sorted(rec["id"] for rec in recs if rec.get("oom_killed") is True)
        rows.append({"product": product, "runs": len(recs), "oom_killed": len(ids),
                     "not_read": sum(1 for rec in recs if rec.get("oom_killed") is None), "ids": ids})
    return rows


# ---------------------------------------------------------------- report

def _fmt(value, key: str) -> str:
    return "-" if value is None else f"{value:.{DIGITS[key]}f}"


def _raw(value) -> str:
    return "-" if value is None else str(value)


def _md(header: list[str], rows: list[list[str]]) -> str:
    lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    return "\n".join(lines + ["| " + " | ".join(row) + " |" for row in rows])


def _plain(value):
    """A set of sites as a sorted list of `path:line`."""
    if isinstance(value, set):
        return [f"{path}:{line}" for path, line in sorted(value)]
    return value


def _flagged(value) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value > 0
    return bool(value)


def _ids(ids: list[str]) -> str:
    """At most FLAG_IDS run ids in backticks, `, ...` after them when there are more, or `-` with no id."""
    return ", ".join(f"`{i}`" for i in ids[:FLAG_IDS]) + (", ..." if len(ids) > FLAG_IDS else "") or "-"


def _batch_section(batch: dict) -> str:
    runs, left_out = batch["runs"], batch["left_out"]
    rows = [[outcome, str(n)] for outcome, n in sorted(collections.Counter(r.get("outcome") for r in runs).items())]
    rows += [["runs", str(len(runs))], ["set aside", str(batch["set_aside"])],
             ["unfinished", str(batch["unfinished"])], ["left out (changed question)", str(len(left_out))],
             ["total cost (USD)", _fmt(sum(r.get("cost_usd") or 0 for r in runs), "cost_usd")]]
    text = _md(["outcome", "runs"], rows)
    if left_out:
        names = ", ".join(f"`{q}`" for q in sorted({r["question"] for r in left_out}))
        text += (f"\n\nThe tables leave out {len(left_out)} run{'' if len(left_out) == 1 else 's'} whose question "
                 f"file changed after the run: {names}.")
    return text


def _memory_section(batch: dict, keys: dict[str, dict]) -> str:
    text = _md(["product", "runs", "at the limit", "not read", f"ids (at most {FLAG_IDS})"],
               [[r["product"], str(r["runs"]), str(r["oom_killed"]), str(r["not_read"]), _ids(r["ids"])]
                for r in memory_rows(batch["runs"], keys)])
    ids = sorted(rec["id"] for rec in batch["left_out"] if rec.get("oom_killed") is True)
    if ids:
        text += (f"\n\nThe table leaves out {len(ids)} run{'' if len(ids) == 1 else 's'} whose question file changed "
                 f"after the run and whose container reached its memory limit: {_ids(ids)}.")
    return text


def _summary_section(records) -> str:
    header = (["question", "model", "arm", "runs", "outcomes", "f1", "precision", "recall", "exact"]
              + [NAMES.get(k, k) for k in MEANS[3:]] + ["adoption", "excluded"])
    rows = [[f"`{r['question']}`", r["model"], r["arm_label"], str(r["runs"]),
             ", ".join(f"{k} {n}" for k, n in r["outcomes"].items()) or "-"]
            + [_fmt(r[k], k) for k in ("f1", "precision", "recall", "exact") + MEANS[3:] + ("adoption",)]
            + [str(r["excluded"])] for r in summary_rows(records)]
    return _md(header, rows)


def _paired_section(records) -> str:
    sides = ("arm", "base", "diff")
    header = ["model", "arm", "base", "question"] + [f"{NAMES.get(k, k)} {side}" for k in PAIRED for side in sides]
    groups: dict[tuple, list] = {}
    for row in paired(records):
        groups.setdefault((row["model"], row["arm_label"], row["base_label"]), []).append(row)
    rows = []
    for (model, label, base), group in groups.items():
        rows += [[model, label, base, f"`{r['question']}`"]
                 + [_fmt(r[f"{k}_{side}"], k) for k in PAIRED for side in sides] for r in group]
        line = [model, label, base, "all"]
        for k in PAIRED:
            mean, low, high = bootstrap([r[f"{k}_diff"] for r in group if r[f"{k}_diff"] is not None])
            line += [_fmt(_mean(r[f"{k}_arm"] for r in group), k), _fmt(_mean(r[f"{k}_base"] for r in group), k),
                     _fmt(mean, k) + ("" if low is None else f" [{_fmt(low, k)}, {_fmt(high, k)}]")]
        rows.append(line)
    return _md(header, rows)


def _group_section(records, keys: dict[str, dict], field: str) -> str:
    header = (["set", GROUPS[field][0], "model", "arm", "questions", "runs", "f1", "precision", "recall", "exact"]
              + [NAMES.get(k, k) for k in MEANS[3:]] + ["excluded"])
    rows = [[r["set"], r["group"], r["model"], r["arm_label"], str(r["questions"]), str(r["runs"])]
            + [_fmt(r[k], k) for k in ("f1", "precision", "recall", "exact") + MEANS[3:]] + [str(r["excluded"])]
            for r in group_rows(records, keys, field)]
    return _md(header, rows)


def _paired_group_section(records, keys: dict[str, dict], field: str) -> str:
    sides = ("arm", "base", "diff")
    header = (["set", GROUPS[field][0], "model", "arm", "base", "questions"]
              + [f"{NAMES.get(k, k)} {side}" for k in PAIRED for side in sides])
    rows = []
    for r in paired_group_rows(records, keys, field):
        line = [r["set"], r["group"], r["model"], r["arm_label"], r["base_label"], str(r["questions"])]
        for k in PAIRED:
            low, high = r[f"{k}_low"], r[f"{k}_high"]
            line += [_fmt(r[f"{k}_arm"], k), _fmt(r[f"{k}_base"], k),
                     _fmt(r[f"{k}_diff"], k) + ("" if low is None else f" [{_fmt(low, k)}, {_fmt(high, k)}]")]
        rows.append(line)
    return _md(header, rows)


def _adoption_section(records) -> str:
    return _md(["arm", "model", "runs", "IDE tool in first_tools", "share"],
               [[r["arm_label"], r["model"], str(r["runs"]), str(r["ide_first"]), _fmt(r["share"], "share")]
                for r in adoption_rows(records)])


def _flags_section(rows: list[dict]) -> str:
    out = []
    for flag in FLAGS:
        ids = [row["id"] for row in rows if _flagged(row[flag])]
        out.append([flag, str(len(ids)), _ids(ids)])
    return _md(["flag", "runs", f"ids (at most {FLAG_IDS})"], out)


def _keys(records: list[dict]) -> dict[str, dict]:
    """The tracked key of each question of the records (`qfiles.load_key`); a ValueError for a question with no
    key."""
    tracked = {}
    for rec in records:
        name = rec["question"]
        if name not in tracked:
            try:
                tracked[name] = qfiles.load_key(name, qfiles.KEYS)
            except FileNotFoundError:
                raise ValueError(f"{qfiles.KEYS}: no key of the question {name!r} (run {rec['id']})") from None
    return tracked


def _triage(batch_dir: str, rescore: bool = False) -> tuple[dict, list[dict], dict]:
    """The batch (`batch_of`), the rows of runs.jsonl and the tracked key of each question of its runs. With
    `rescore`, the runs have the scores of the present tracked keys (module text)."""
    batch = batch_of(batch_dir)
    if rescore:
        runs = {os.path.basename(rec["folder"]): rec for rec in batch["runs"]}
        root = os.path.normpath(batch_dir)
        batch["rescored"] = 0
        for _, run, _, status, _, new in qfiles._rescored(os.path.dirname(root), os.path.basename(root)):
            if run in runs and status in ("equal", "different"):
                runs[run]["score"] = new
                batch["rescored"] += status == "different"
    slots = trees.load_slots(SLOTS_FILE)
    slug = repo_slug()
    tracked, run_flags = _keys(batch["runs"]), []
    for rec in batch["runs"]:
        key = tracked[rec["question"]]
        try:
            with open(os.path.join(rec["folder"], "transcript.jsonl"), "rb") as f:
                lines = f.readlines()
        except FileNotFoundError:
            lines = []
        proxy_lines = runner._read_jsonl(os.path.join(rec["folder"], "proxy.jsonl"))
        run_flags.append(flags(rec, lines, proxy_lines, key, (slots.get(key["tree"]) or {}).get("path"), slug))
    batch_flags(batch["runs"])
    rows = []
    for rec, rec_flags in zip(batch["runs"], run_flags):
        rows.append({"id": rec["id"], "question": rec["question"], "model": rec["model"], "arm_label": arm_label(rec),
                     "n": rec.get("n"), "outcome": rec.get("outcome"), "oom_killed": rec.get("oom_killed"),
                     **measures(rec), **rec_flags,
                     "plugin_wrong_control_right": rec["plugin_wrong_control_right"]})
    return batch, rows, tracked


def _tables(batch: dict, rows: list[dict], keys: dict[str, dict]) -> list[str]:
    """The sections of summary.md after its batch folder line; `keys` holds the tracked key of each question."""
    records = batch["runs"]
    by_group, paired_by_group = [], []
    for field, (column, _) in GROUPS.items():
        by_group += [
            f"## By {column}, model and arm",
            f"Each row holds the questions of one set and one {column} (the field {field} of the key), for a model "
            "and an arm. The columns questions, runs and excluded are counts. Each other value is the mean over the "
            "questions of the value of each question.",
            _group_section(records, keys, field)]
        paired_by_group += [
            f"## Paired differences by {column}",
            f'The rows of "Paired differences" for the questions of one set and one {column}: the means over the '
            "questions, and each difference with its bootstrap mean and 95 % interval over these questions.",
            _paired_group_section(records, keys, field)]
    return [
        "## Batch", _batch_section(batch),
        "## Memory limit",
        "The runs whose container reached its memory limit (oom_killed of run.json), for each product. The column runs "
        "holds the same runs as the line runs of the section Batch: also the excluded and the stopped runs, but no "
        "left-out run. not read: the record has no value, because the runner could not read the state of the "
        "container or an older runner wrote the record.",
        _memory_section(batch, keys),
        "## By question, model and arm", _summary_section(records),
        *by_group,
        "## Paired differences",
        "Arm - base, for each question of a model, an arm and a base. The base is C for each plugin arm, and also PF "
        "for PFN, PFR, PFL, PFG, PFI, PFS, PFK and PF with a variant (for example PF-no-tool-search). The line `all`: "
        "the means over the questions; each difference with its bootstrap mean and 95 % interval over the questions.",
        _paired_section(records),
        *paired_by_group,
        "## Adoption", _adoption_section(records),
        "## Flags", _flags_section(rows)]


def report(batch_dir: str, out_dir: str, rescore: bool = False) -> str:
    """Write `<out_dir>/runs.jsonl` and `<out_dir>/summary.md` (module text); return the path of summary.md."""
    batch, rows, keys = _triage(batch_dir, rescore)
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "runs.jsonl"), "w", encoding="utf-8") as f:
        for row in rows:
            f.write(json.dumps({k: _plain(v) for k, v in row.items()}, ensure_ascii=False) + "\n")
    parts = [f"# Triage of the batch `{os.path.basename(os.path.normpath(batch_dir))}`",
             f"Batch folder `{batch_dir}`."]
    if rescore:
        n = batch["rescored"]
        parts.append(f"The tables show the scores with the present tracked keys (-rescore): {n} run"
                     f"{'' if n == 1 else 's'} got a score that differs from the stored score. The count holds each "
                     "run of the tables with an answer, also a run whose score no table uses (an outcome other than "
                     f"{', '.join(ANSWER_OUTCOMES)}, for example invalid or error).")
    text = "\n\n".join(parts + _tables(batch, rows, keys)) + "\n"
    path = os.path.join(out_dir, "summary.md")
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    return path


# ---------------------------------------------------------------- ledger

def _plan_section(batch_dir: str) -> str:
    try:
        with open(os.path.join(batch_dir, "plan.json"), encoding="utf-8") as f:
            plan = json.load(f)
    except FileNotFoundError:
        return "The batch has no stored plan (`plan.json`)."
    return ("The plan of the batch (`plan.json`):\n\n```json\n" + json.dumps(plan, indent=2, ensure_ascii=False)
            + "\n```")


def _ide_version(value) -> str:
    return f"{value['version']} (build {value['build']})" if isinstance(value, dict) else "-"


def _manifest_rows(record: dict) -> list[list[str]]:
    """The rows of the recorded manifest of a batch (module text)."""
    plugin = record.get("plugin")
    if isinstance(plugin, dict):
        rows = [[f"plugin version ({product})", _raw(v)] for product, v in sorted(plugin.items())]
    else:
        rows = [["plugin version (each product)", _raw(plugin)]]
    agent = record.get("agent") or {}
    if isinstance(record.get("claude_versions"), dict):
        rows += [[f"agent ({product})", " ".join(str(part) for part in (agent.get("name"), version) if part) or "-"]
                 for product, version in sorted(record["claude_versions"].items())]
    else:  # an older record: the pin of live-test/manifest.json at the start, not the agent of the images
        rows.append(["agent (pin at the batch start)",
                     " ".join(str(agent[k]) for k in ("name", "version") if agent.get(k)) or "-"])
    rows.append(["models", ", ".join(record.get("plan_models") or []) or "-"])
    rows += [[f"image ({product})", _raw(image)] for product, image in sorted((record.get("image_ids") or {}).items())]
    repo = record.get("repository") or {}
    rows.append(["repository commit", _raw(repo.get("commit")) + (" (dirty)" if repo.get("dirty") else "")])
    # Another value of `login` is the text of an error, and it can hold a value of the environment.
    rows.append(["login", record.get("login") if record.get("login") in settings.LOGINS else "unknown"])
    ides = record.get("machine_ides")
    rows += [[f"IDE {name}", _ide_version(ides.get(name) if isinstance(ides, dict) else None)] for name in BENCH_IDES]
    return rows


def _record_rows(runs: list[dict], keys: dict) -> list[list[str]]:
    """The plugin versions and the image ids of each product, and the models, of the run records."""
    by_product: dict[str, list] = {}
    for rec in runs:
        by_product.setdefault(keys[rec["question"]]["product"], []).append(rec)
    rows = []
    for product, recs in sorted(by_product.items()):
        versions = {v for rec in recs for v in (rec.get("plugin_version_start"), rec.get("plugin_version_end")) if v}
        rows.append([f"plugin version ({product})", ", ".join(sorted(versions)) or "-"])
    rows.append(["models", ", ".join(sorted({rec["model"] for rec in runs})) or "-"])
    for product, recs in sorted(by_product.items()):
        images = {rec["image_id"] for rec in recs if rec.get("image_id")}
        rows.append([f"image ({product})", ", ".join(sorted(images)) or "-"])
    return rows


def _versions_section(batch_dir: str, runs: list[dict], keys: dict) -> str:
    try:
        with open(os.path.join(batch_dir, "manifest.json"), encoding="utf-8") as f:
            record = json.load(f)
    except FileNotFoundError:
        return ("The batch has no recorded manifest (`manifest.json`). The values of the run records:\n\n"
                + _md(["item", "value"], _record_rows(runs, keys)))
    return ("The recorded manifest of the batch (`manifest.json`, the values of the last start with a run to do):\n\n"
            + _md(["item", "value"], _manifest_rows(record))
            + "\n\nThe values of the run records (the plugin versions and the image ids that the runs had):\n\n"
            + _md(["item", "value"], _record_rows(runs, keys)))


def _set_aside_cost(batch_dir: str) -> float:
    """The sum of `cost_usd` of the set-aside tries of the batch (a try with no run.json counts 0)."""
    total = 0.0
    for name in os.listdir(batch_dir):
        folder = os.path.join(batch_dir, name)
        if SET_ASIDE.search(name) and os.path.isdir(folder):
            try:
                with open(os.path.join(folder, "run.json"), encoding="utf-8") as f:
                    total += json.load(f).get("cost_usd") or 0
            except FileNotFoundError:
                pass
    return total


def _cost_section(batch_dir: str, batch: dict) -> str:
    runs = batch["runs"]
    rows = [["runs of the batch", str(len(runs)), _fmt(sum(r.get("cost_usd") or 0 for r in runs), "cost_usd")]]
    if batch["left_out"]:
        rows.append(["left-out runs", str(len(batch["left_out"])),
                     _fmt(sum(r.get("cost_usd") or 0 for r in batch["left_out"]), "cost_usd")])
    if batch["set_aside"]:
        rows.append(["set-aside tries", str(batch["set_aside"]), _fmt(_set_aside_cost(batch_dir), "cost_usd")])
    return _md(["part", "count", "USD"], rows)


def ledger(batch_dir: str, out_dir: str, rescore: bool = False) -> str:
    """Write the tracked summary `<out_dir>/<date>-<batch>.md` of the batch (module text); return its path."""
    name = os.path.basename(os.path.normpath(batch_dir))
    batch, rows, keys = _triage(batch_dir, rescore)
    started = [rec["started"] for rec in batch["runs"] + batch["left_out"] if rec.get("started")]
    if not started:
        raise ValueError(f"{batch_dir}: no run of the batch has a start time")
    date = min(started)[:10]  # the runner writes UTC times of one form (`runner._now`)
    runs_root = os.path.dirname(os.path.normpath(batch_dir))
    different = (qfiles.rescore(runs_root, batch=name).get(name) or {}).get("different", 0)
    left_out = {os.path.basename(rec["folder"]) for rec in batch["left_out"]}
    if left_out:  # the note counts only the runs of the tables
        different -= sum(1 for _, run, _, status, _, _ in qfiles._rescored(runs_root, name)
                         if run in left_out and status == "different")
    parts = [
        f"# Batch `{name}`",
        f"The summary of the benchmark batch `{name}`. The command `python3 -m bench.triage ledger -batch {name}"
        f"{' -rescore' if rescore else ''}` (run from `live-test`) wrote it from the run folders of the batch. The run "
        "folders stay in the data root, outside the repository. The tables are the tables of `summary.md` of "
        "`python3 -m bench.triage report`. The module text of `bench/triage.py` defines each table, column and flag. "
        "The first run of the batch started on "
        f"{date} (UTC)."]
    if different:
        parts.append(f"Note: {different} run{' was' if different == 1 else 's were'} scored with an earlier key. The "
                     "stored score differs from the score with the present tracked key (`python3 -m bench.qfiles "
                     "rescore`). " + ("The tables show the scores with the present tracked keys (-rescore)." if rescore
                                      else "The tables show the stored scores."))
    parts += ["## Plan", _plan_section(batch_dir),
              "## Versions", _versions_section(batch_dir, batch["runs"], keys),
              *_tables(batch, rows, keys),
              "## Total cost", _cost_section(batch_dir, batch)]
    os.makedirs(out_dir, exist_ok=True)
    path = os.path.join(out_dir, f"{date}-{name}.md")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n\n".join(parts) + "\n")
    return path


def _table_lines(records: list[dict]) -> list[str]:
    rows = [["question", "arm", "model", "n", "outcome", "tp", "fp", "miss", "exact", "USD", "turns", "seconds",
             "tools", "IDE"]]
    for rec in records:
        score, m = rec.get("score") or {}, measures(rec)
        rows.append([rec["question"], arm_label(rec), rec["model"], _raw(rec.get("n")), _raw(rec.get("outcome"))]
                    + [_raw(score.get(k)) for k in ("tp", "fp", "miss", "exact")]
                    + [_fmt(rec.get("cost_usd"), "cost_usd"), _raw(rec.get("turns")),
                       _fmt(rec.get("seconds"), "seconds"), _raw(m["tool_calls"]), _raw(m["ide_calls"])])
    widths = [max(len(row[i]) for row in rows) for i in range(len(rows[0]))]
    return ["  ".join(cell.ljust(w) for cell, w in zip(row, widths)).rstrip() for row in rows]


# ---------------------------------------------------------------- diffs

def differences(records: list[dict], keys: dict[str, dict], files: dict[str, set[str]]) -> list[dict]:
    """One row for each distinct difference between the answers of the ANSWER_OUTCOMES runs and their keys: the
    fields `question` to `chain` of diffs.jsonl, in the order of its rows (module text). `files` holds the files of
    each tree."""
    found: dict[tuple, list] = {}
    answers, classes = collections.Counter(), {}
    for rec in records:
        if rec.get("outcome") not in ANSWER_OUTCOMES:
            continue
        name = rec["question"]
        key = keys[name]
        answers[name] += 1
        if name not in classes:
            classes[name] = score.line_classes(key)
        inside = {site for site in _answer(rec) if site[0] in files[key["tree"]]}
        lines = [(site, "missed") for site, cls in classes[name].items() if cls == "required" and site not in inside]
        lines += [(site, "forbidden") for site in inside if classes[name].get(site) == "forbidden"]
        lines += [(site, "not_in_key") for site in inside if site not in classes[name]]
        for (path, line), kind in lines:
            found.setdefault((name, path, line, verdicts.KINDS.index(kind)), []).append(rec)
    rows = []
    for (name, path, line, kind), recs in sorted(found.items()):
        entry, chains = f"{path}:{line}", keys[name].get("chains")
        arms = collections.Counter(arm_label(rec) for rec in recs)
        rows.append({"question": name, "line": entry, "kind": verdicts.KINDS[kind], "runs": len(recs),
                     "answers": answers[name], "arms": {label: arms[label] for label in sorted(arms, key=_arm_order)},
                     "ids": sorted(rec["id"] for rec in recs),
                     "chain": chains.get(entry) if isinstance(chains, dict) else None})
    return rows


def diffs(batch_dir: str, out_dir: str) -> tuple[str, dict[str, int]]:
    """Write `<out_dir>/diffs.jsonl` (module text); return its path and the counts `differences`, `questions`,
    `present`, `old` and `none` of its rows."""
    records = batch_of(batch_dir)["runs"]
    keys = _keys(records)
    files = {tree: qfiles.tree_files(tree) for tree in sorted({key["tree"] for key in keys.values()})}
    shas, found, out = {}, {}, []
    for row in differences(records, keys, files):
        name = row["question"]
        if name not in shas:
            shas[name] = verdicts.key_sha256(name, qfiles.KEYS)
            found[name] = verdicts.load(name, verdicts.VERDICTS)
        verdict = found[name].get((row["line"], row["kind"]))
        out.append({"question": name, "line": row["line"], "kind": row["kind"], "key_sha256": shas[name],
                    "runs": row["runs"], "answers": row["answers"], "arms": row["arms"], "ids": row["ids"],
                    "chain": row["chain"], "verdict": None if verdict is None else verdict.get("verdict"),
                    "reason": None if verdict is None else verdict.get("reason"),
                    "old": None if verdict is None else verdict.get("key_sha256") != shas[name]})
    os.makedirs(out_dir, exist_ok=True)
    path = os.path.join(out_dir, "diffs.jsonl")
    with open(path, "w", encoding="utf-8") as f:
        for row in out:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")
    return path, {"differences": len(out), "questions": len(shas), "present": sum(r["old"] is False for r in out),
                  "old": sum(r["old"] is True for r in out), "none": sum(r["old"] is None for r in out)}


# ---------------------------------------------------------------- CLI

def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python3 -m bench.triage", description=__doc__.splitlines()[0],
                                     allow_abbrev=False)
    sub = parser.add_subparsers(dest="command", required=True)
    rep = sub.add_parser("report", help="write runs.jsonl and summary.md", allow_abbrev=False)
    rep.add_argument("-batch", required=True, help="the folder below RUNS")
    rep.add_argument("-out", help="output folder (default: RUNS/<batch>.triage)")
    tab = sub.add_parser("table", help="print one line for each run", allow_abbrev=False)
    tab.add_argument("-batch", required=True, help="the folder below RUNS")
    led = sub.add_parser("ledger", help="write the tracked summary of the batch", allow_abbrev=False)
    led.add_argument("-batch", required=True, help="the folder below RUNS")
    led.add_argument("-out", help="output folder (default: live-test/bench/ledger)")
    for command in (rep, led):
        command.add_argument("-rescore", action="store_true",
                             help="score each run again with the present tracked keys (as qfiles rescore)")
    dif = sub.add_parser("diffs", help="write diffs.jsonl: each difference between an answer and its key",
                         allow_abbrev=False)
    dif.add_argument("-batch", required=True, help="the folder below RUNS")
    dif.add_argument("-out", help="output folder (default: RUNS/<batch>.triage)")
    args = parser.parse_args(argv)
    batch_dir = os.path.join(RUNS, args.batch)
    if not os.path.isdir(batch_dir):
        print(f"triage: {batch_dir}: no batch folder", file=sys.stderr)
        return 2
    try:
        if args.command == "table":
            for line in _table_lines(load_batch(batch_dir)["runs"]):
                print(line)
            return 0
        if args.command == "diffs":
            path, n = diffs(batch_dir, args.out or os.path.join(RUNS, args.batch + ".triage"))
            d, q = n["differences"], n["questions"]
            print(path)
            print(f"{d} difference{'' if d == 1 else 's'} in {q} question{'' if q == 1 else 's'}: {n['present']} "
                  f"with a verdict of the present key, {n['old']} with a verdict of another key state, {n['none']} "
                  "with no verdict")
            return 0
        if args.command == "ledger":
            path = ledger(batch_dir, args.out or LEDGER, args.rescore)
        else:
            path = report(batch_dir, args.out or os.path.join(RUNS, args.batch + ".triage"), args.rescore)
    except (OSError, ValueError, KeyError) as e:
        print(f"triage: {type(e).__name__}: {e}", file=sys.stderr)
        return 2
    print(path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
