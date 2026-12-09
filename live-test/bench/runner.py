"""One run of the agent benchmark: Claude Code in print mode in a product container answers one question.

    python3 -m bench.runner run -question <name> -arm <C|P|PS|PF|PFN|PFR|PFL|PFG|PFI|PFS|PFK>
        -model <model> -batch <name> [-aid skill|rule] [-variant instructions|no-tool-search|guide]
        [-stop-after-tools N] [-no-tools] [-env-scrub] [-n <run number>] [-plugin-version <text>] [-dry-run]
        (run from live-test)
    python3 -m bench.runner batch -plan <plan name or file> -batch <name> [-jobs 2] [-seed 1] [-plugin-version <text>]
        [-products <product>[,<product>...]] [-no-model-check]
    python3 -m bench.runner handshake -product <a product with a benchmark IDE>
    python3 -m bench.runner canary -product <a product with a benchmark IDE>

The question is the tracked pair of `qfiles` (`-question` matches `qfiles.NAME`, else no run starts): the task text
is `qfiles.load_question(<name>)` with `{root}` replaced by the root of the run, and the key is
`qfiles.load_key(<name>)`. The runner reads no set file and no key file of the data root.

Arms: `C` has no MCP server. `P` has the MCP server of the IDE of the product, through a route of the filter
proxy (`bench.proxy`). `PS` is `P` with an aid (`-aid skill` or `-aid rule`, installed by the entry script of
the image). `PF` is `P` with the sentence PF_SENTENCE as its own paragraph before the answer paragraph of the
prompt. `PFN` is `PF`, and its route has the notes of NOTES_FILE for the language of the product (LANGS): the
proxy appends the note of a tool to the `notes` of each result of that tool. `PFR` and `PFL` are `PF`, and their
route has the additions of the question (`route_additions`): the proxy adds the name-only rows of ADDITIONS_FILE to
a result of ADDITION_TOOL for the target declaration, and appends the note ADDITION_NOTES of the form. `PFR`
(form `rows`) adds them to `usages`, each with `"match": "DYNAMIC"`. `PFL` (form `field`) puts them in the list
ADDITION_FIELD, and `usages` stays. ADDITIONS_FILE is `{"<question name or old id>": {"name": "<attribute name>",
"known": [[file, line], ...], "rows": [<row object>, ...]}}`: the entry of a question is the entry of its name, else
the entry of the first of its `old_ids` that has one. `known` holds the positions of the rows that the IDE gives for
the target declaration. A row object has `file`, `line`, `column`, `preview`, `usageType` and `enclosingScope`, and
never `match`. With no usable entry for the question, a `PFR` or `PFL` run does not start. `PFG` is `PF` with
PFG_SENTENCE after PF_SENTENCE in the same paragraph, and its route has no notes and no additions. `PFI` is `PF`, and
its route has the note PFG_SENTENCE for ADDITION_TOOL, with no read of NOTES_FILE and no additions. `PFS` is `PF`
with PFS_SENTENCE after PF_SENTENCE in the same paragraph, and its route has no notes and no additions. `PFK` is `PF`,
and the entry script installs the skill of the plugin (`BENCH_AID=skill`, the aid of `PS` with `-aid skill`); its
route has no notes and no additions. `PFK` takes no `-aid`, so the field `aid` of its `run.json` is null. `-no-tools`
(arm C only) adds `--tools ""` (the memory probe). `-variant instructions` gives the route the text INSTRUCTIONS;
`-variant no-tool-search` sets `ENABLE_TOOL_SEARCH=false` (arms P, PS and PF). `-variant guide` (arms P, PS and PF)
gives the route the text GUIDE_INSTRUCTIONS and changes no other part of the run. `-stop-after-tools N` kills the
container after the N-th `tool_use` block that is not a block of `StructuredOutput` (the adoption probe).
`-env-scrub` (each arm; default off) sets `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1`: Claude Code removes credentials
such as ANTHROPIC_API_KEY from the environment of Bash. The version of Claude Code of `live-test/manifest.json`
needs bubblewrap for it.

The root of a run is the slot path of the tree (`trees.load_slots()`): the root of the prompt,
the project of the route and the slot that the entry script keeps (`BENCH_SLOT`). The image is the image id of
`IMAGES/<product>.json` (`id`; `server_name`, a text or null; `slots`); its slot of the tree must equal the slot of
`slots.json`. A plugin arm needs a product of IDE_URLS (a product of `common.benchproducts` with a benchmark IDE) and
an image record with a server name; else no run starts. Arm C needs neither. The docker command: `docker run` with
CONTAINER_FLAGS, `--name run-<hex>`, `-e BENCH_SLOT=<slot id>`, `-e BENCH_AID=<aid or none>` (`skill` for arm `PFK`),
`-e <the variable of the secret>` (`claude_code.secret_env` by the login kind
`settings.login()`: ANTHROPIC_API_KEY for `api-key`, CLAUDE_CODE_OAUTH_TOKEN for `subscription`; the name only: the
value is in the environment of the docker process and never in a command line or a file), the image id, then the
arguments of `claude` (`claude_code.flags`). A plugin arm adds `--mcp-config` and the JSON of `claude_code.mcp_config`
(`{"mcpServers": {"<server name>": {"type": "http", "url": "<route url>"}}}`). The route entry
(`proxy.add_route`) has the run, the IDE URL as upstream, the root as project, the instructions, the notes and the
additions of the run. `-dry-run` prints this command as a JSON list, and on stderr one line with the run id, the
arm, the tools of the route notes, and the form and the row count of the route additions. It does nothing else; it
does not read the secret file.

Run id `<question>__<arm>[-<aid>][-<variant>][-no-tools][-stop-<N>][-scrub]__<model>__<n>`, run folder
`RUNS/<batch>/<run id>/` with `transcript.jsonl` (the stdout of the container), `stderr.txt`, `proxy.jsonl` (the
proxy log lines of the route of the run; empty for arm C) and `run.json` (RUN_FIELDS). `run.json` names the question
(`question`) and holds the SHA-256 of its question file and its key file (`question_sha256`, `key_sha256`), and the
login kind (`login`, `settings.login()`; a record of an older runner has no `login`).
`run.json` comes last: a folder with `run.json` holds a finished run, and `run` refuses it.

The docker command of a run has no `--rm`. After the container run, also after the runner kills the container
(timeout, `-stop-after-tools`) or meets an exception, the runner reads `State.OOMKilled` of the container
(`container_oom_killed`) into `oom_killed`. It is null when docker gives no value. Then the runner removes the
container (`remove_container`). A kill of the runner process (SIGTERM, SIGKILL) skips this step: the container of
each run in progress stays ("Before and after a batch" in `bench/README.md` tells how to find and remove it).

A single `run` (not `-dry-run`), `batch` and `handshake` hold the lock of the benchmark IDEs (`common.lock.ide_lock`)
while they run; `batch` takes it one time for all its runs. When another holder has the lock, they print its message
and exit 2, before any route or container exists. `canary` takes no lock.

Guards of each run, in this order:
- a plugin arm needs an answer from the proxy at HEALTH_URL; with no answer `run` exits 2 and starts nothing;
- the secret file `settings.secret_file()` (the variable BENCH_SECRET_FILE; `claude_code.secret_env`); no variable,
  a bad BENCH_LOGIN or a bad secret file exits 2;
- a plugin arm: the IDE of the product (direct, not through the proxy): `serverInfo.version` must be the expected
  version and `ide_index_status` must say smart mode (`common.mcp.wait_ready`, up to READY_TIMEOUT s); else the
  outcome is `invalid` and no container starts. The expected version is the option `-plugin-version`; with no option,
  it is the version of the IDE at the start of the run. Arm C calls no IDE, and its `plugin_version_start` and
  `plugin_version_end` stay null;
- the wall-clock limit WALL_LIMIT: the runner kills the container (`docker kill`), the outcome is `timeout`;
- the MCP servers of the init event (`mcp_status`): a plugin arm needs its server with the status CONNECTED, and
  arm C needs an empty list; else the outcome is `invalid` (not for `stopped`, `timeout` and `api_error`). With no
  init event or no `mcp_servers` list, `mcp_status` is null and the outcome does not change;
- a plugin arm, after the run: the IDE version and the smart mode again, a proxy log line with status 502 (upstream
  failure, for example an IDE restart) or another `server_version`; each one makes the outcome `invalid` (not for
  `api_error`);
- the key search (`search_key`: the value of the secret file, for each login kind) in `transcript.jsonl`,
  `stderr.txt`, `proxy.jsonl` and the text of `run.json`. A hit deletes the three files, sets the outcome
  `key_leak`, keeps only metadata (also `login`), cost and turns in `run.json`, and exits 9. No message names the
  key;
- the leak words LEAK_WORDS in `transcript.jsonl`: `leak_words` holds the count of each one. A hit
  is no failure.

Outcome: `key_leak`; `invalid` (see above); `timeout`; `stopped` (`-stop-after-tools`); `api_error` (the result
event has the terminal reason `api_error`: the API refused or failed, for example with no key or a revoked key; the
run is no measurement); `no_answer` (no result event, the subtype `error_max_structured_output_retries`, or no readable
`structured_output`); `error` (a result event with `is_error` true or another error subtype, a docker exit code of
DOCKER_ERRORS with no result event, or an exception of the runner); else `ok`. The reason of `error` and
`api_error`: the exception of the runner, else `<subtype> / <terminal_reason> / <api_error_status>: <the first
RESULT_TEXT characters of the result text>` (`-` for a missing part), else (no result event) the docker exit code.
When `oom_killed` is true, an outcome other than `ok` with no reason gets the reason `the container reached its
memory limit (exit code <exit code>)`. The outcome does not change.
The answer is read only from a result event with the subtype `success` and
`is_error` false: `score.parse_sites(structured_output, root)`; `answer` is the sorted site list, `invalid` the
entries that cannot be read, and `score` is `score.score` with the key and the files of the master manifest of the
tree (`qfiles.tree_files`).

The transcript parser is `claude_code.parse_transcript` (see the module text of `bench.claude_code`). A transcript can
have more than one result event: "the result event" above is the result event of the answer, and the parser gives
the cost, the turns and the usage values of all result events.

Exit codes of `run`: 0 when `run.json` is written (also with the outcome `invalid`), 1 for the outcome `error`, 2
when no run starts, 9 for a key leak, and
3: the API refused or failed; the run is no measurement (the outcome `api_error`; `run.json` is written).

`batch`: the plan is `planfile.load(<-plan>)`: a name with no `/` is `bench/plans/<name>.json`, else the value is the
path of a plan file. A plan with a problem (`planfile.problems`) exits 2 before any run. Each run line of the plan
(`planfile.expand`) holds the options of `run` without the dash, for example
`{"question": "caddy-refs-ca", "arm": "PS", "model": "claude-opus-5-5", "n": 1, "aid": "skill"}` (`plan_args`). A
plan with a run of a plugin arm (also a finished run) for a product with no benchmark IDE exits 2 before any run and
any write. `-products <product>[,<product>...]` makes the runs to do of a call only the runs of these products, so one
batch folder fills in over more than one call. A name that is not a product of `common.benchproducts` exits 2 before
any read of the plan. The check of a product with no benchmark IDE and the move of `api_error` folders still cover
the whole plan. The first line of a start, `batch <batch>: <n> runs, <k> finished before, <m> to run`, counts the
runs of all products. With the option, a second line follows it:
`batch <batch>: -products <option text>: <j> of these runs in this call`. The batch folder gets `plan.json`, the plan
as JSON with 2 spaces of indent (a later start of the batch writes it again),
before the first run. When the batch folder holds a `plan.json` with another plan (another JSON value, or no JSON),
`batch` exits 2 before any run and any write: a batch is one plan, so use a new batch name. At its start, `batch`
prints the warnings of `live-test/manifest.json` (`common.manifest.warn`); a difference from this machine never
stops a batch. Next to `plan.json`, the batch folder gets `manifest.json` (`common.manifest.write`): the pins, the
IDEs of this machine, the commit of the repository, and `plugin` (the option `-plugin-version`, else {product: the
version that the batch read}; null when no run to do uses an IDE), `plan_models`, `image_ids` ({product: `id` of the
image record}), `claude_versions`
({product: `claude_version` of the image record}), `slots_root`, `login`, `questions` ({question:
{`question_sha256`, `key_sha256`}}) and `model_check` (`none` for a start with `-no-model-check`, else `canary`; a
stored `none` stays). A later start with a run to do writes it again: it describes the last start that
ran, and the values of a product come from the last start with a run of that product to do. So for a product of the
plan with no run to do, the new record keeps the stored `image_ids` and `claude_versions` values of that product; with
no stored value, the record has no value of that product. The `plugin` value of this start: null keeps the stored
value. A dict keeps a stored text, and updates a stored dict. A text updates a stored dict: each product with a run of
a plugin arm to do gets the text. Else the value of this start replaces the stored value. A start with no run to do
keeps the record. Each run of the batch gets the option `-plugin-version` of the batch.
`batch` reads the version of the IDE of each product with a run of a plugin arm to do one time before its first run
(`ide_version`), also with the option; with no option, each run of the product gets it as its expected version. An
IDE that gives no version, or with the option a version that is not the option, exits 2 before the first run and
before any write. Before its first run, a batch waits up to READY_TIMEOUT s for each tree with a run of a plugin arm
to do, until the IDE has the tree open and in smart mode (`check_ide`); an IDE that is not ready exits 2 before any
write. Smart mode is not enough: directly after a start of the IDE, the first file scan or the sync of a build tool
(Cargo, Gradle, Maven) can still run, and a tool then gives `index_not_ready` or a wrong result with no error. So after
the wait for the tree of a product (the tree `<product>`), the batch sends the canary rows of the product to its IDE
(`check_model`: `suite.cli.canary_results` with the snapshots `SNAPSHOTS/<product>/` and the URL of IDE_URLS), each
MODEL_POLL s again, until each row gives its expected result, for at most MODEL_TIMEOUT s. The canary rows are rows of
the tree of the product, so a planted tree gets only the wait. A pass prints
`batch <batch>: <n> canary rows of <product> pass after <s> s`. A row that still fails after MODEL_TIMEOUT s exits 2
before any write, and the message names each failing row and the two causes (a project model that is not
right, or a plugin build that changes these rows). A product with no canary row prints
`batch <batch>: <product> has no canary row; the start check does not test its project model`, and the batch goes on.
`-no-model-check` sends no canary row. When the batch folder has a `manifest.json` of an earlier start, a plugin
version or an image id of a product with a run to do that differs from the stored `plugin` or `image_ids` value of
that product also exits 2 before any write: the runs of one batch have one build and one image, so use a new batch
name. The runs of one question and one model are neighbours, in a random order (`-seed`); the groups keep the order
of their first run line. A run whose folder has `run.json` is skipped, except
a record with the outcome `api_error` that a single `run` left: after the start checks, that folder moves to
`<run id>.api-error-<k>/`. A run
with the outcome `invalid` moves to `<run id>.invalid-<k>/` and runs again one time (a second `invalid` run stays). A
run with the exit code 3 (`api_error`) moves to `<run id>.api-error-<k>/` and runs again one time; when the second
try also gives 3, its folder moves too and the batch stops with 3. So an `api_error` run never leaves `run.json` in
its run folder, and the next start of the batch does it again. A run with the exit code 9 (key leak) or 2 (no run
starts, for example the proxy is down) stops the batch too. A stop means: no new run starts, also no second try; a
run of another worker ends normally. The exit code of the batch: 9 before 3, 3 before 2. `-jobs` runs go at the
same time.

`handshake` (with the lock): with no secret (no read of the secret file, and the environment of the docker process
has no variable of `claude_code.SECRET_VARS`), a container of the product image runs the shell text of
`claude_code.handshake_script` (`claude mcp add --transport http <server name> <route url>` and `claude mcp list`;
the entry point is `/bin/bash`, so the entry script does not run). It prints the output and the proxy log lines of
the route, and exits 0 when the log has an `initialize` with the status 200.

`canary` (no lock, no write): one pass over the canary rows of the product against its IDE, for the slot path of the
tree of the product. It prints one line `<row id> PASS` or `<row id> FAIL` for each row, or the line
`<product>: no canary row`, and exits 0 when each row passes, else 1.
"""
import argparse
import datetime
import hashlib
import http.client
import json
import os
import random
import secrets
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
from pathlib import Path

from bench import claude_code, planfile, proxy, qfiles, score, sets
from common import benchproducts, manifest, mcp, settings, trees
from common.lock import Busy, ide_lock
from suite import cli

RUNS = os.path.join(trees.BENCH, "runs")
IMAGES = os.path.join(trees.BENCH, "images")
ROUTES_FILE = os.path.join(trees.BENCH, "proxy", "routes.json")
PROXY_LOG_DIR = os.path.join(trees.BENCH, "proxy", "log")
SLOTS_FILE = trees.SLOTS_FILE
NOTES_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "notes.json")

IDE_URLS = {p: benchproducts.ide_url(p) for p in benchproducts.PRODUCTS if benchproducts.ide_url(p)}
LANGS = {p: e["lang"] for p, e in benchproducts.PRODUCTS.items()}  # the language of a product: its key in NOTES_FILE
HEALTH_URL = "http://172.17.0.1:29380/health"
READY_TIMEOUT = mcp.READY_TIMEOUT
SNAPSHOTS = os.path.join(settings.live_test_root(), "real-products", "_snapshots")
MODEL_TIMEOUT = 600
MODEL_POLL = 15
WALL_LIMIT = 30 * 60
HANDSHAKE_LIMIT = 120

ARMS = ("C", "P", "PS", "PF", "PFN", "PFR", "PFL", "PFG", "PFI", "PFS", "PFK")
PLUGIN_ARMS = ("P", "PS", "PF", "PFN", "PFR", "PFL", "PFG", "PFI", "PFS", "PFK")
PF_ARMS = ("PF", "PFN", "PFR", "PFL", "PFG", "PFI", "PFS", "PFK")   # the arms with PF_SENTENCE in the prompt
ADDITIONS_FILE = os.path.join(trees.BENCH, "additions.json")
ADDITION_TOOL = "ide_find_usages"
ADDITION_FORMS = {"PFR": "rows", "PFL": "field"}
ADDITION_FIELD = "nameOnlyMatches"
ADDITION_NOTES = {
    "rows": ("{n} rows of `usages` have `match` = `DYNAMIC` and come from the name only: each is an attribute "
             "`{name}` on a value whose type does not declare `{name}`, so the declaration that the row refers to "
             "is not known. Read the code at each of these rows before you count it."),
    "field": ("`nameOnlyMatches` holds {n} lines that are not in `usages` and come from the name only: each is an "
              "attribute `{name}` on a value whose type does not declare `{name}`, so the declaration that the "
              "line refers to is not known. Read the code at each of these lines before you count it."),
}
AIDS = ("skill", "rule")
VARIANTS = ("instructions", "no-tool-search", "guide")
# The container flags of each run. No mount, no volume, no host network, no Docker socket.
CONTAINER_FLAGS = ["--user", "1000:1000", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                   "--memory", "6g", "--cpus", "4", "--pids-limit", "1024", "--network", "bridge"]
DOCKER_ERRORS = (125, 126, 127)  # docker run: the daemon failed, the command cannot run, the command is absent
PF_SENTENCE = 'Use the IDE tools of the MCP server "{server}" for code navigation in this task.'
PFG_SENTENCE = ("A usage list of the IDE holds the references that the IDE can prove, and it can lack a line. "
                "After a usage list, search the text for the name, and check each line that the list does not "
                "hold.")
PFS_SENTENCE = ("A usage list of the IDE can be incomplete: a call on a value with no known type is absent. "
                "A text search for the name finds such calls.")
INSTRUCTIONS = ("This server gives the code analysis of a JetBrains IDE for the open project: find usages, go to "
                "definition, implementations, type and call hierarchies, symbol and file search. Its results come "
                "from the IDE index and resolve names by their meaning, not by their text.")
GUIDE_INSTRUCTIONS = "Use the tools of this server for code navigation in the open project. " + PFG_SENTENCE
LEAK_WORDS = (os.path.basename(trees.BENCH), "-plant-", "BENCH_", settings.repo_root() + "/")
RUN_FIELDS = ("id", "question", "question_sha256", "key_sha256", "arm", "aid", "variant", "no_tools",
              "stop_after_tools", "env_scrub", "login", "model", "n", "image_id", "started", "seconds",
              "plugin_version_start", "plugin_version_end", "outcome", "reason", "exit_code", "oom_killed",
              "cost_usd", "turns", "usage", "model_usage", "tools", "first_tools", "mcp_calls", "mcp_status", "answer",
              "invalid", "score", "leak_words")
# The fields of run.json after a key leak: metadata, cost and turns. Each other field is null.
KEPT_AFTER_LEAK = ("id", "question", "question_sha256", "key_sha256", "arm", "aid", "variant", "no_tools",
                   "stop_after_tools", "env_scrub", "login", "model", "n", "image_id", "started", "seconds",
                   "plugin_version_start", "plugin_version_end", "exit_code", "oom_killed", "cost_usd", "turns",
                   "leak_words")
# The status of a connected MCP server in `mcp_servers` of the init event (agent-sdk/mcp.md, "Error handling").
CONNECTED = "connected"
# Outcomes that the MCP server check does not change (the IDE check at the end does not change `api_error`).
KEEP_OUTCOME = ("stopped", "timeout", "api_error")
RESULT_TEXT = 200  # the characters of the result text in the reason of `error` and `api_error`
EXIT_CODES_RUN = """exit codes:
  0: run.json is written (also for the outcome invalid)
  1: the outcome error
  2: no run starts
  3: the API refused or failed; the run is no measurement
  9: a key leak; the files of the run are deleted"""
EXIT_CODES_BATCH = """exit codes:
  0: the runs are done
  2: a run could not start; no new run starts
  3: two API errors in one run; no new run starts
  9: a key leak; no new run starts"""
RUN_FILES = ("transcript.jsonl", "stderr.txt", "proxy.jsonl")
PLUGIN_VERSION_HELP = ("the expected serverInfo.version of the IDE (default: the version of the IDE at the start of "
                       "the run; for batch, before the first run)")


class SetupError(Exception):
    """The run cannot start (exit 2)."""


def search_key(paths, key: str) -> list[str]:
    """The paths (of `paths`) whose bytes hold the key. An absent path is no hit."""
    needle = key.encode("utf-8")
    hits = []
    for path in paths:
        try:
            with open(path, "rb") as f:
                if needle in f.read():
                    hits.append(path)
        except FileNotFoundError:
            continue
    return hits


# ---------------------------------------------------------------- outcome

def mcp_problem(arm: str, server: str, status: dict | None) -> str | None:
    """Why the MCP servers of the init event do not fit the arm, or None. No list (None) is no problem."""
    if status is None:
        return None
    if arm not in PLUGIN_ARMS:
        return f"arm {arm} has MCP servers in the init event: {status}" if status else None
    if server not in status:
        return f"the MCP server {server} is not in the init event (servers: {sorted(status)})"
    if status[server] != CONNECTED:
        return f"the MCP server {server} has the status {status[server]!r} in the init event"
    return None


def outcome_of(ended: str, exit_code: int | None, result: dict | None, readable: bool) -> str:
    """The outcome of a container run (before the IDE check and the key search)."""
    if ended in ("timeout", "stopped"):
        return ended
    if result is None:
        return "error" if exit_code in DOCKER_ERRORS else "no_answer"
    if result.get("terminal_reason") == "api_error":
        return "api_error"
    if result.get("subtype") == "error_max_structured_output_retries":
        return "no_answer"
    if result.get("is_error") is True or result.get("subtype") != "success":
        return "error"
    return "ok" if readable else "no_answer"


def result_reason(result: dict | None, exit_code: int | None) -> str:
    """The reason of the outcomes `error` and `api_error`: `<subtype> / <terminal_reason> / <api_error_status>: <the
    first RESULT_TEXT characters of the result text>`, with `-` for a missing part."""
    if result is None:
        return f"no result event; docker exit code {exit_code}"
    part = lambda value: "-" if value is None or value == "" else str(value)
    text = result.get("result")
    return (f"{part(result.get('subtype'))} / {part(result.get('terminal_reason'))} / "
            f"{part(result.get('api_error_status'))}: {text[:RESULT_TEXT] if isinstance(text, str) and text else '-'}")


# ---------------------------------------------------------------- run setup

def run_id_of(args) -> str:
    arm = "-".join([args.arm] + [p for p in (args.aid, args.variant) if p]
                   + (["no-tools"] if args.no_tools else [])
                   + ([f"stop-{args.stop_after_tools}"] if args.stop_after_tools else [])
                   + (["scrub"] if args.env_scrub else []))
    return f"{args.question}__{arm}__{args.model}__{args.n}"


def _check_args(args) -> None:
    if args.arm == "PS" and not args.aid:
        raise SetupError("arm PS needs -aid skill or -aid rule")
    if args.aid and args.arm != "PS":
        raise SetupError(f"-aid is for arm PS only, not for arm {args.arm}")
    if args.variant and args.arm not in ("P", "PS", "PF"):
        raise SetupError(f"-variant is for the arms P, PS and PF, not for arm {args.arm}")
    if args.no_tools and args.arm != "C":
        raise SetupError(f"-no-tools is for arm C only, not for arm {args.arm}")
    if args.n < 1:
        raise SetupError(f"-n {args.n}: the run number starts at 1")
    if args.stop_after_tools is not None and args.stop_after_tools < 1:
        raise SetupError(f"-stop-after-tools {args.stop_after_tools}: use 1 or more")
    if not qfiles.NAME.fullmatch(args.question):
        raise SetupError(f"-question {args.question!r}: a question name matches {qfiles.NAME.pattern}")
    for name, value in (("batch", args.batch), ("run id", run_id_of(args))):
        if not proxy.RUN_ID.fullmatch(value):
            raise SetupError(f"{name} {value!r}: use only the characters A-Z a-z 0-9 . _ - (first: a letter or digit)")


def load_image(product: str) -> dict:
    """The image record of the product. `server_name` is a text or null (absent counts as null)."""
    path = os.path.join(IMAGES, product + ".json")
    try:
        with open(path, encoding="utf-8") as f:
            image = json.load(f)
    except (OSError, ValueError) as e:
        raise SetupError(f"{path}: no image record ({type(e).__name__}: {e})") from None
    if not isinstance(image.get("id"), str):
        raise SetupError(f"{path}: the image record has no `id`")
    if not isinstance(image.get("server_name"), (str, type(None))):
        raise SetupError(f"{path}: the `server_name` of the image record is not a text or null")
    return image


def image_server(product: str, image: dict) -> str:
    """The server name of the image record of the product. SetupError for a record with no server name."""
    if image.get("server_name") is None:
        raise SetupError(f"{os.path.join(IMAGES, product + '.json')}: the image record has no server name; build the "
                         "image again")
    return image["server_name"]


def image_problem(image: dict, tree: str, slot: dict) -> str | None:
    """Why the image does not hold the slot of the tree, or None."""
    slots = image.get("slots")
    if not isinstance(slots, dict):
        return "the image record has no `slots`"
    entry = slots.get(tree)
    if not isinstance(entry, dict) or entry.get("slot") != slot["slot"] or entry.get("path") != slot["path"]:
        return f"the image slot of {tree} is {entry!r}, slots.json has {slot!r}"
    return None


def route_notes(product: str) -> dict:
    """The notes of NOTES_FILE for the language of the product: {tool name: text}."""
    try:
        with open(NOTES_FILE, encoding="utf-8") as f:
            notes = json.load(f)
    except (OSError, ValueError) as e:
        raise SetupError(f"{NOTES_FILE}: no note file ({type(e).__name__}: {e})") from None
    texts = notes.get(LANGS.get(product)) if isinstance(notes, dict) else None
    if not isinstance(texts, dict) or not texts:
        raise SetupError(f"{NOTES_FILE}: no notes for the language {LANGS.get(product)!r} of the product {product!r}")
    return texts


def _addition_problem(item) -> str | None:
    """Why the entry of a question in ADDITIONS_FILE is not usable, or None."""
    if not isinstance(item, dict):
        return "no entry object"
    if not isinstance(item.get("name"), str) or not item["name"]:
        return "`name` is no text with one or more characters"
    known, rows = item.get("known"), item.get("rows")
    if not isinstance(known, list) or not all(isinstance(p, list) and len(p) == 2 and proxy._is_site(*p)
                                              for p in known):
        return "`known` is no list of [file, line] pairs"
    if not isinstance(rows, list) or not rows or not all(
            isinstance(r, dict) and proxy._is_site(r.get("file"), r.get("line")) for r in rows):
        return "`rows` is no list of one or more objects with a text `file` and an int `line`"
    return None


def route_additions(key: dict, arm: str) -> dict | None:
    """The additions of the route of a run (module text): {ADDITION_TOOL: addition} for an arm of ADDITION_FORMS,
    None for another arm (with no read of ADDITIONS_FILE). The entry is the entry of the name of the question
    (`key["question"]`), else of the first of its `old_ids` that has an entry."""
    form = ADDITION_FORMS.get(arm)
    if form is None:
        return None
    try:
        with open(ADDITIONS_FILE, encoding="utf-8") as f:
            items = json.load(f)
    except (OSError, ValueError) as e:
        raise SetupError(f"{ADDITIONS_FILE}: no addition file ({type(e).__name__}: {e})") from None
    ids = [key["question"], *key["old_ids"]]
    item = next((items[i] for i in ids if i in items), None) if isinstance(items, dict) else None
    problem = _addition_problem(item)
    if problem:
        raise SetupError(f"{ADDITIONS_FILE}: the entry of the question {key['question']!r} is not usable: {problem}")
    rows = [{**row, "match": "DYNAMIC"} for row in item["rows"]] if form == "rows" else item["rows"]
    note = ADDITION_NOTES[form].format(n=len(rows), name=item["name"])
    return {ADDITION_TOOL: {"known": item["known"], "rows": rows, "form": form, "field": ADDITION_FIELD,
                            "note": note}}


def pf_prompt(text: str, server: str, after: str | None = None) -> str:
    """The prompt with PF_SENTENCE as its own paragraph before the answer paragraph. With `after`, the paragraph is
    PF_SENTENCE, a space and `after`."""
    head, sep, tail = text.rpartition("\n\n")
    if not sep or tail != sets.TAIL:
        raise SetupError("the last paragraph of the prompt is not the answer paragraph")
    paragraph = PF_SENTENCE.format(server=server) + (" " + after if after else "")
    return f"{head}\n\n{paragraph}\n\n{tail}"


def _sha256(path: str) -> str:
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def prepare(args) -> dict:
    """The parts of a run: the key of the question, the digests of its two files, slot, image, prompt, route token
    and the docker command."""
    _check_args(args)
    key = qfiles.load_key(args.question, qfiles.KEYS)
    question = qfiles.load_question(args.question, qfiles.QUESTIONS)
    digests = {"question_sha256": _sha256(qfiles.question_path(args.question, qfiles.QUESTIONS)),
               "key_sha256": _sha256(qfiles.key_path(args.question, qfiles.KEYS))}
    product, tree = key["product"], key["tree"]
    plugin = args.arm in PLUGIN_ARMS
    if plugin and product not in IDE_URLS:
        raise SetupError(f"no benchmark IDE for the product {product!r}; only arm C can run")
    slot = trees.load_slots(SLOTS_FILE).get(tree)
    if not slot:
        raise SetupError(f"{SLOTS_FILE}: no slot for the tree {tree!r}")
    image = load_image(product)
    server = image_server(product, image) if plugin else image.get("server_name")
    root = slot["path"]
    text = question.replace("{root}", root)
    if args.arm in PF_ARMS:
        text = pf_prompt(text, server, {"PFG": PFG_SENTENCE, "PFS": PFS_SENTENCE}.get(args.arm))
    notes = route_notes(product) if args.arm == "PFN" else None
    if args.arm == "PFI":
        notes = {ADDITION_TOOL: PFG_SENTENCE}
    additions = route_additions(key, args.arm)
    token = proxy.new_token() if plugin else None
    name = "run-" + secrets.token_hex(6)
    aid = args.aid or {"PFK": "skill"}.get(args.arm, "none")  # arm PFK: the aid skill, with no -aid
    env = ["-e", f"BENCH_SLOT={slot['slot']}", "-e", f"BENCH_AID={aid}", "-e", claude_code.secret_name()]
    if args.variant == "no-tool-search":
        env += ["-e", claude_code.NO_TOOL_SEARCH]
    if args.env_scrub:
        env += ["-e", claude_code.ENV_SCRUB]
    cmd = ["docker", "run", *CONTAINER_FLAGS, "--name", name, *env, image["id"],
           *claude_code.flags(text, args.model, sets.schema(key))]
    if plugin:
        config = claude_code.mcp_config(server, proxy.route_url(token))
        cmd += [claude_code.MCP_CONFIG_FLAG, json.dumps(config, separators=(",", ":"))]
    if args.no_tools:
        cmd += claude_code.NO_TOOLS
    run_id = run_id_of(args)
    return {"run_id": run_id, "folder": os.path.join(RUNS, args.batch, run_id), "key": key, **digests,
            "product": product, "tree": tree, "slot": slot, "root": root, "image": image, "server": server,
            "plugin": plugin, "token": token, "notes": notes, "additions": additions, "name": name, "cmd": cmd,
            "image_problem": image_problem(image, tree, slot)}


# ---------------------------------------------------------------- IDE, proxy and container

def proxy_healthy(url: str = HEALTH_URL, timeout: float = 5.0) -> bool:
    """True when `GET /health` of the proxy gives 200 with `{"ok": true}` (no HTTP proxy of the environment)."""
    parts = urllib.parse.urlsplit(url)
    conn = http.client.HTTPConnection(parts.hostname, parts.port, timeout=timeout)
    try:
        conn.request("GET", parts.path or "/")
        resp = conn.getresponse()
        body = json.loads(resp.read())
        return resp.status == 200 and isinstance(body, dict) and body.get("ok") is True
    except (OSError, ValueError, http.client.HTTPException):
        return False
    finally:
        conn.close()


def check_ide(url: str, root: str, timeout: float) -> tuple[str | None, str | None]:
    """The plugin version of the IDE, and why the IDE is not ready (None: smart mode). A direct read-only call."""
    client = mcp.McpClient(url, root)
    try:
        version = client.server_version()
    except mcp.McpError as e:
        return None, str(e)
    return version, mcp.wait_ready(client, timeout, mcp.READY_POLL)


def check_model(product: str, root: str, timeout: float) -> tuple[int, list[str], float]:
    """The canary rows of the product against its IDE for the tree at `root` (`suite.cli.canary_results`), each
    MODEL_POLL s again until each row passes or `timeout` s are over: the count of the rows, the ids of the rows that
    fail at the end, and the seconds. Direct read-only calls."""
    start = time.monotonic()
    while True:
        results = cli.canary_results(Path(SNAPSHOTS, product), IDE_URLS[product], root)
        failing = [row for row, ok in results if not ok]
        seconds = time.monotonic() - start
        if not failing or seconds >= timeout:
            return len(results), failing, seconds
        time.sleep(MODEL_POLL)


def ide_version(url: str) -> str:
    """`serverInfo.version` of the IDE at the URL (a direct read-only call). McpError when the IDE gives none."""
    return mcp.McpClient(url, "").server_version()


def _ide_problem(version: str | None, reason: str | None, when: str, expected: str | None) -> str | None:
    if version != expected:
        return f"plugin version {version!r} at the {when}, expected {expected}" + (f" ({reason})" if reason else "")
    if reason:
        return f"the IDE is not ready at the {when}: {reason}"
    return None


def _proxy_log_problem(lines: list[dict], expected: str) -> str | None:
    """An upstream failure (502) or another plugin version in the proxy log lines of the run, or None."""
    for line in lines:
        if line.get("status") == 502:
            return f"the proxy got no answer from the IDE ({line.get('method')} at {line.get('ts')})"
        if line.get("server_version") not in (None, expected):
            return f"the proxy saw the plugin version {line.get('server_version')!r}"
    return None


def _kill(name: str, proc) -> None:
    """Stop the container `name` and the docker client."""
    try:
        subprocess.run(["docker", "kill", name], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        pass
    try:
        proc.kill()
    except ProcessLookupError:
        pass


def container_oom_killed(name: str) -> bool | None:
    """`State.OOMKilled` of the container `name` (`docker inspect`), or None when docker gives no such value."""
    try:
        proc = subprocess.run(["docker", "inspect", "-f", "{{json .State}}", name], stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60)
        state = json.loads(proc.stdout) if proc.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired, ValueError):
        return None
    value = state.get("OOMKilled") if isinstance(state, dict) else None
    return value if isinstance(value, bool) else None


def remove_container(name: str) -> None:
    """Remove the container `name` (`docker rm -f`). Each failure is ignored, also for a container that never
    started."""
    try:
        subprocess.run(["docker", "rm", "-f", name], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        pass


def run_container(cmd: list[str], env: dict, name: str, transcript: str, stderr_path: str, limit: float,
                  stop_after: int | None) -> tuple[int, float, str]:
    """Run the docker command. Its stdout goes to `transcript` line by line, its stderr to `stderr_path`. Return the
    exit code, the seconds and how it ended: `exit`, `timeout` (killed after `limit` s) or `stopped` (killed after
    the `stop_after`-th tool_use block that is not a block of `StructuredOutput`)."""
    state = {"ended": None}
    lock = threading.Lock()
    start = time.monotonic()
    with open(transcript, "wb") as out, open(stderr_path, "wb") as err:
        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=err, env=env)

        def stop(why):
            with lock:
                if state["ended"] is not None:
                    return
                state["ended"] = why
            _kill(name, proc)

        timer = threading.Timer(limit, stop, ("timeout",))
        timer.daemon = True
        timer.start()
        try:
            seen = set()
            for raw in proc.stdout:
                out.write(raw)
                out.flush()
                if stop_after and state["ended"] is None:
                    seen.update(block_id or object()
                                for block_id, name in claude_code.tool_uses(claude_code.event(raw))
                                if name != claude_code.ANSWER_TOOL)
                    if len(seen) >= stop_after:
                        stop("stopped")
            proc.wait()
        finally:
            timer.cancel()
            if proc.poll() is None:
                _kill(name, proc)
                proc.wait()
    return proc.returncode, time.monotonic() - start, state["ended"] or "exit"


# ---------------------------------------------------------------- one run

def _now() -> str:
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")


def _write_json(path: str, obj: dict) -> None:
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=1, ensure_ascii=False)
        f.write("\n")
    os.replace(tmp, path)


def _read_jsonl(path: str) -> list[dict]:
    out = []
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                event = claude_code.event(line)
                if event is not None:
                    out.append(event)
    except FileNotFoundError:
        pass
    return out


def _answer(result: dict | None, root: str):
    """(sites, invalid) of the structured output of a result event of success, or None."""
    if not result or result.get("subtype") != "success" or result.get("is_error") is True:
        return None
    try:
        return score.parse_sites(result.get("structured_output"), root)
    except ValueError:
        return None


def _leak_words(path: str) -> dict:
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            text = f.read()
    except FileNotFoundError:
        text = ""
    return {word: text.count(word) for word in LEAK_WORDS}


def run_one(args) -> tuple[int, dict | None]:
    """One run (see the module text): the exit code and the record of run.json (None when no run starts)."""
    try:
        run = prepare(args)
    except (SetupError, OSError, ValueError, KeyError) as e:
        print(f"runner: {args.question}: {type(e).__name__}: {e}", file=sys.stderr)
        return 2, None
    if args.dry_run:
        if run["image_problem"]:
            print(f"runner: note: {run['image_problem']}", file=sys.stderr)
        notes = f"; route notes ({LANGS[run['product']]}): {', '.join(sorted(run['notes']))}" if run["notes"] else ""
        add = run["additions"][ADDITION_TOOL] if run["additions"] else None
        added = f"; route additions: {add['form']}, {len(add['rows'])} rows" if add else ""
        print(f"runner: dry run {run['run_id']}: arm {args.arm}{notes}{added}", file=sys.stderr)
        print(json.dumps(run["cmd"], ensure_ascii=False))
        return 0, None
    run_id, folder = run["run_id"], run["folder"]
    problem = run["image_problem"]
    if not problem and os.path.exists(os.path.join(folder, "run.json")):
        problem = f"{folder} has a run.json"
    if not problem and run["plugin"] and not proxy_healthy():
        problem = f"the proxy gives no answer at {HEALTH_URL}"
    if problem:
        print(f"runner: {run_id}: {problem}; no run starts", file=sys.stderr)
        return 2, None
    try:
        secret_name, key = claude_code.secret_env()
    except (claude_code.KeyFileError, ValueError) as e:
        print(f"runner: {run_id}: {e}; no run starts", file=sys.stderr)
        return 2, None

    os.makedirs(folder, exist_ok=True)
    files = {name: os.path.join(folder, name) for name in RUN_FILES}
    rec = dict.fromkeys(RUN_FIELDS)
    rec.update(id=run_id, question=args.question, question_sha256=run["question_sha256"],
               key_sha256=run["key_sha256"], arm=args.arm, aid=args.aid, variant=args.variant,
               no_tools=args.no_tools, stop_after_tools=args.stop_after_tools, env_scrub=args.env_scrub,
               login=settings.login(), model=args.model, n=args.n, image_id=run["image"]["id"])
    ide_url, root = IDE_URLS.get(run["product"]), run["root"]
    if run["plugin"]:  # arm C calls no IDE: its plugin versions stay null
        version, reason = check_ide(ide_url, root, READY_TIMEOUT)
        rec["plugin_version_start"] = version
        expected = args.plugin_version or version
        problem = _ide_problem(version, reason, "start", expected)
        if problem:
            rec.update(outcome="invalid", reason=problem)
            _write_json(os.path.join(folder, "run.json"), rec)
            print(f"{run_id}: invalid ({problem})", flush=True)
            return 0, rec

    route_run = f"{run_id}.{run['token'][:8]}" if run["plugin"] else None
    ended, exit_code, error = "exit", None, None
    try:
        if route_run:
            proxy.add_route(ROUTES_FILE, run["token"], {
                "run": route_run, "upstream": ide_url, "project": root,
                "instructions": {"instructions": INSTRUCTIONS, "guide": GUIDE_INSTRUCTIONS}.get(args.variant),
                "notes": run["notes"], "additions": run["additions"]})
        rec["started"] = _now()
        exit_code, seconds, ended = run_container(
            run["cmd"], {**os.environ, secret_name: key}, run["name"], files["transcript.jsonl"],
            files["stderr.txt"], WALL_LIMIT, args.stop_after_tools)
        rec["seconds"] = round(seconds, 1)
    except Exception as e:  # each failure of the runner is the outcome `error`, with the route removed
        error = f"{type(e).__name__}: {e}"
    finally:
        rec["oom_killed"] = container_oom_killed(run["name"])
        remove_container(run["name"])
        if route_run:
            proxy.remove_route(ROUTES_FILE, run["token"])
            log = os.path.join(PROXY_LOG_DIR, route_run + ".jsonl")
            if os.path.exists(log):
                shutil.move(log, files["proxy.jsonl"])
        for path in files.values():
            if not os.path.exists(path):
                open(path, "wb").close()

    rec["exit_code"] = exit_code
    with open(files["transcript.jsonl"], "rb") as f:
        parsed = claude_code.parse_transcript(f)
    answer = _answer(parsed["result"], root)
    rec.update(cost_usd=parsed["cost_usd"], turns=parsed["turns"], usage=parsed["usage"],
               model_usage=parsed["model_usage"], tools=parsed["tools"], first_tools=parsed["first_tools"])
    proxy_lines = _read_jsonl(files["proxy.jsonl"])
    rec["mcp_calls"] = sum(1 for line in proxy_lines if line.get("method") == "tools/call")
    if answer is not None:
        sites, invalid = answer
        rec.update(answer=[f"{p}:{n}" for p, n in sorted(sites)], invalid=invalid,
                   score=score.score(run["key"], sites, qfiles.tree_files(run["tree"]), invalid))
    rec["outcome"] = "error" if error else outcome_of(ended, exit_code, parsed["result"], answer is not None)
    rec["reason"] = error or (result_reason(parsed["result"], exit_code)
                              if rec["outcome"] in ("error", "api_error") else None)
    if rec["oom_killed"] and rec["outcome"] != "ok" and rec["reason"] is None:
        rec["reason"] = f"the container reached its memory limit (exit code {exit_code})"
    rec["mcp_status"] = parsed["mcp_status"]
    problem = None if rec["outcome"] in KEEP_OUTCOME else mcp_problem(args.arm, run["server"], parsed["mcp_status"])
    if problem:
        rec.update(outcome="invalid", reason=problem)

    if run["plugin"]:
        version, reason = check_ide(ide_url, root, 0)
        rec["plugin_version_end"] = version
        problem = _ide_problem(version, reason, "end", expected) or _proxy_log_problem(proxy_lines, expected)
        if problem and rec["outcome"] != "api_error":
            rec.update(outcome="invalid", reason=problem)
    rec["leak_words"] = _leak_words(files["transcript.jsonl"])

    hits = search_key(files.values(), key)
    if key in json.dumps(rec, ensure_ascii=False):
        hits.append("run.json")
    if hits:
        for path in files.values():
            if os.path.exists(path):
                os.unlink(path)
        rec = {k: (rec[k] if k in KEPT_AFTER_LEAK else None) for k in RUN_FIELDS}
        rec.update(outcome="key_leak", reason="the key string is in " + ", ".join(os.path.basename(h) for h in hits))
    _write_json(os.path.join(folder, "run.json"), rec)
    print(f"{run_id}: {rec['outcome']}" + (f" ({rec['reason']})" if rec["reason"] else ""), flush=True)
    if rec["outcome"] == "key_leak":
        print(f"runner: {run_id}: KEY LEAK; the files {', '.join(RUN_FILES)} of the run are deleted", file=sys.stderr)
        return 9, rec
    if rec["outcome"] == "api_error":
        return 3, rec
    return (1 if rec["outcome"] == "error" else 0), rec


# ---------------------------------------------------------------- batch

def plan_args(line: dict, batch: str) -> argparse.Namespace:
    """The `run` options of one plan line. SetupError for a line that is no plan line."""
    if not isinstance(line, dict) or {"batch", "dry-run", "plugin-version"} & set(line):
        raise SetupError("a plan line is a JSON object with the options of run, without batch, dry-run and "
                         f"plugin-version: {line!r}")
    argv = []
    for name, value in line.items():
        if value is True:
            argv.append(f"-{name}")
        elif value is not False and value is not None:
            argv += [f"-{name}", str(value)]
    try:
        return _parser().parse_args(["run", *argv, "-batch", batch])
    except SystemExit:
        raise SetupError(f"the plan line {line!r} has an option that run does not take") from None


def batch_order(runs: list, seed: int) -> list:
    """The runs of one question and one model as neighbours, in a random order; the groups in the order of their
    first run."""
    groups: dict[tuple, list] = {}
    for a in runs:
        groups.setdefault((a.question, a.model), []).append(a)
    rng = random.Random(seed)
    out = []
    for group in groups.values():
        group = list(group)
        rng.shuffle(group)
        out.extend(group)
    return out


def _set_aside(folder: str, part: str) -> str:
    """Move the run folder to `<folder>.<part>-<k>` (`part`: `invalid` or `api-error`)."""
    k = 1
    while os.path.exists(f"{folder}.{part}-{k}"):
        k += 1
    os.rename(folder, f"{folder}.{part}-{k}")
    return f"{folder}.{part}-{k}"


def _retry_part(code: int, rec: dict | None) -> str | None:
    """The set-aside name part of a run that the batch tries one more time, or None."""
    if code == 3:
        return "api-error"
    return "invalid" if code == 0 and rec and rec["outcome"] == "invalid" else None


def _finished(folder: str) -> bool | None:
    """True when the run folder has a `run.json`. None for a record with the outcome `api_error` (a single `run`
    leaves it): it is no finished run, and the batch sets its folder aside after the start checks and does the run
    again. Reads only."""
    try:
        with open(os.path.join(folder, "run.json"), encoding="utf-8") as f:
            rec = json.load(f)
    except FileNotFoundError:
        return False
    except (OSError, ValueError):
        return True
    if isinstance(rec, dict) and rec.get("outcome") == "api_error":
        return None
    return True


def _product_of(args) -> str | None:
    """The product of the question of a run; None when the question has no readable key (then `prepare` refuses the
    run)."""
    try:
        return qfiles.load_key(args.question, qfiles.KEYS)["product"]
    except (OSError, ValueError, KeyError, TypeError):
        return None


def _root_of(args) -> str | None:
    """The slot path of the tree of the question of a run; None when the key or the slot entry cannot be read (then
    `prepare` refuses the run)."""
    try:
        return trees.load_slots(SLOTS_FILE)[qfiles.load_key(args.question, qfiles.KEYS)["tree"]]["path"]
    except (OSError, ValueError, KeyError, TypeError):
        return None


def _batch_manifest(path: str, runs: list, plugin, products: set[str], versions: dict, model_check: str) -> None:
    """Write the recorded manifest of a batch (module text). `products` holds the products with a run to do in this
    start; each other product of the plan keeps its values of the stored record, else gets no value. `versions` holds
    the products with a run of a plugin arm to do. `model_check` is the value of this start; a stored `none` stays. It
    never stops the batch."""
    first = {a.question: a for a in runs}  # one run of each question
    try:
        with open(path, encoding="utf-8") as f:
            stored = json.load(f)
    except (OSError, ValueError):
        stored = None
    stored = stored if isinstance(stored, dict) else {}
    image_ids, claude_versions = {}, {}
    for product in sorted({p for p in map(_product_of, first.values()) if p}):
        if product not in products:  # no run of the product in this start: only a stored value
            for field, values in (("image_ids", image_ids), ("claude_versions", claude_versions)):
                if isinstance(stored.get(field), dict) and product in stored[field]:
                    values[product] = stored[field][product]
            continue
        try:
            image = load_image(product)
            image_ids[product], claude_versions[product] = image["id"], image.get("claude_version")
        except SetupError:
            image_ids[product], claude_versions[product] = None, None
    before = stored.get("plugin")
    if plugin is None or (isinstance(plugin, dict) and isinstance(before, str)):
        plugin = before  # with a stored text, _start_problems made each version of this start equal to that text
    elif isinstance(plugin, dict) and isinstance(before, dict):
        plugin = {**before, **plugin}
    elif isinstance(before, dict):  # a new text and a stored dict
        plugin = {**before, **{p: plugin for p in versions}}
    try:
        login = settings.login()
    except ValueError as e:  # the message names the variable, never its value
        login = f"unknown ({e})"
    questions = {q: {"question_sha256": manifest.file_sha256(qfiles.question_path(q, qfiles.QUESTIONS)),
                     "key_sha256": manifest.file_sha256(qfiles.key_path(q, qfiles.KEYS))} for q in sorted(first)}
    if stored.get("model_check") == "none":
        model_check = "none"
    manifest.write(path, plugin=plugin, plan_models=sorted({a.model for a in runs}), image_ids=image_ids,
                   claude_versions=claude_versions, slots_root=trees.SLOTS_ROOT, login=login, questions=questions,
                   model_check=model_check)


def _start_problems(path: str, versions: dict, products: list[str]) -> list[str]:
    """The differences of this start from the recorded manifest `path` of an earlier start: a plugin version of a
    product of `versions` ({product: plugin version}), or an image id of a product of `products` (each product with a
    run to do). No record, or one that cannot be read, gives []."""
    try:
        with open(path, encoding="utf-8") as f:
            record = json.load(f)
    except (OSError, ValueError):
        return []
    if not isinstance(record, dict):
        return []
    out = []
    plugin, images = record.get("plugin"), record.get("image_ids")
    for product, version in sorted(versions.items()):
        before = plugin if isinstance(plugin, str) else plugin.get(product) if isinstance(plugin, dict) else None
        if before is not None and before != version:
            out.append(f"the plugin version {version} of {product} is not the version {before} of an earlier start")
    for product in products:
        before = images.get(product) if isinstance(images, dict) else None
        try:
            image = load_image(product)["id"]
        except SetupError:
            image = None
        if before is not None and before != image:
            out.append(f"the image {image} of {product} is not the image {before} of an earlier start")
    return out


def run_batch(plan: str, batch: str, jobs: int = 2, seed: int = 1, plugin_version: str | None = None,
              products: list[str] | None = None, model_check: bool = True) -> int:
    """The runs of the plan (a plan name or the path of a plan file; module text) in the batch folder. With
    `products`, only the runs of these products. With `model_check` false, no canary row."""
    manifest.warn()
    try:
        spec = planfile.load(plan)
    except (OSError, ValueError) as e:
        print(f"runner: {plan}: no plan ({type(e).__name__}: {e})", file=sys.stderr)
        return 2
    found = planfile.problems(spec)
    for problem in found:
        print(f"runner: {plan}: {problem}", file=sys.stderr)
    if found:
        return 2
    try:
        runs = [plan_args(line, batch) for line in planfile.expand(spec)]
    except SetupError as e:
        print(f"runner: {plan}: {e}", file=sys.stderr)
        return 2
    ids = [run_id_of(a) for a in runs]
    if len(set(ids)) != len(ids):
        print(f"runner: {plan}: two plan lines have the same run id", file=sys.stderr)
        return 2
    for a in runs:  # also a finished run
        product = _product_of(a)
        if a.arm in PLUGIN_ARMS and product is not None and product not in IDE_URLS:
            print(f"runner: batch {batch}: the plan has a run of arm {a.arm} for {product}, which has no benchmark "
                  "IDE; no run starts", file=sys.stderr)
            return 2
    stored = os.path.join(RUNS, batch, "plan.json")
    if os.path.exists(stored):
        try:
            with open(stored, encoding="utf-8") as f:
                same = json.load(f) == spec
        except (OSError, ValueError):
            same = False
        if not same:
            print(f"runner: batch {batch}: {stored} holds another plan; use a new batch name", file=sys.stderr)
            return 2
    finished = {run_id_of(a): _finished(os.path.join(RUNS, batch, run_id_of(a))) for a in runs}
    todo = [a for a in batch_order(runs, seed) if not finished[run_id_of(a)]]
    print(f"batch {batch}: {len(runs)} runs, {len(runs) - len(todo)} finished before, {len(todo)} to run", flush=True)
    if products is not None:
        todo = [a for a in todo if _product_of(a) in products]
        print(f"batch {batch}: -products {','.join(products)}: {len(todo)} of these runs in this call", flush=True)
    todo_products = [(a, _product_of(a)) for a in todo]
    versions = {}  # product -> the version of its IDE before the first run (a product with a run of a plugin arm to do)
    for a, product in todo_products:
        if a.arm in PLUGIN_ARMS and product in IDE_URLS and product not in versions:
            try:
                versions[product] = ide_version(IDE_URLS[product])
            except mcp.McpError as e:
                print(f"runner: batch {batch}: the IDE of {product} gives no plugin version ({e}); no run starts",
                      file=sys.stderr)
                return 2
            print(f"batch {batch}: plugin version {versions[product]} of the IDE of {product}", flush=True)
            if plugin_version and versions[product] != plugin_version:
                print(f"runner: batch {batch}: the IDE of {product} has the plugin version {versions[product]}, "
                      f"not {plugin_version}; no run starts", file=sys.stderr)
                return 2
    roots = {}  # the slot path of each tree with a run of a plugin arm to do -> its product, in the order of the runs
    for a, product in todo_products:
        root = _root_of(a) if a.arm in PLUGIN_ARMS and product in IDE_URLS else None
        if root is not None:
            roots.setdefault(root, product)
    for root, product in roots.items():
        reason = check_ide(IDE_URLS[product], root, READY_TIMEOUT)[1]
        if reason is not None:
            print(f"runner: batch {batch}: the IDE of {product} is not ready for {root} ({reason}); no run starts",
                  file=sys.stderr)
            return 2
        if not model_check or root != trees.load_slots(SLOTS_FILE).get(product, {}).get("path"):
            continue  # the canary rows are rows of the tree of the product, not of a planted tree
        count, failing, seconds = check_model(product, root, MODEL_TIMEOUT)
        if not count:
            print(f"batch {batch}: {product} has no canary row; the start check does not test its project model",
                  flush=True)
        elif failing:
            print(f"runner: batch {batch}: the canary rows {', '.join(failing)} of {product} fail after "
                  f"{seconds:.0f} s: the IDE does not give the expected result (a project model that is not "
                  "right, or a plugin build that changes these rows); no run starts", file=sys.stderr)
            return 2
        else:
            print(f"batch {batch}: {count} canary rows of {product} pass after {seconds:.0f} s", flush=True)
    for a, product in todo_products:
        a.plugin_version = plugin_version or versions.get(product)
    record = os.path.join(RUNS, batch, "manifest.json")
    problems = _start_problems(record, versions, sorted({product for _, product in todo_products if product}))
    for problem in problems:
        print(f"runner: batch {batch}: {problem} ({record}); use a new batch name", file=sys.stderr)
    if problems:
        return 2
    for run_id, done in finished.items():
        if done is None:
            _set_aside(os.path.join(RUNS, batch, run_id), "api-error")
    os.makedirs(os.path.join(RUNS, batch), exist_ok=True)
    with open(os.path.join(RUNS, batch, "plan.json"), "w", encoding="utf-8") as f:
        f.write(json.dumps(spec, indent=2, ensure_ascii=False) + "\n")
    if todo:  # a start with no run to do keeps the record of the start that ran
        _batch_manifest(record, runs, (plugin_version or versions) if versions else None,
                        {product for _, product in todo_products if product}, versions,
                        "canary" if model_check else "none")
    queue, lock, stop, codes, api_reasons = iter(todo), threading.Lock(), threading.Event(), [], []

    def worker():
        while not stop.is_set():
            with lock:
                a = next(queue, None)
            if a is None:
                return
            run_id = run_id_of(a)
            code, rec = run_one(a)
            tries = {"invalid": 1, "api-error": 1}  # one more try for each kind
            part = _retry_part(code, rec)
            while part:
                if part == "invalid" and not tries[part]:
                    break  # the second invalid run stays as the record of the run
                moved = os.path.basename(_set_aside(os.path.join(RUNS, batch, run_id), part))
                if tries[part] and not stop.is_set():
                    tries[part] -= 1
                    print(f"{run_id}: {rec['outcome']}, moved to {moved}; one more run", flush=True)
                    code, rec = run_one(a)
                    part = _retry_part(code, rec)
                    continue
                print(f"{run_id}: {rec['outcome']}, moved to {moved}", flush=True)
                if part == "api-error":
                    with lock:
                        api_reasons.append(rec["reason"])
                break
            with lock:
                codes.append(code)
            if code in (2, 3, 9):
                stop.set()

    threads = [threading.Thread(target=worker) for _ in range(max(1, jobs))]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    if 9 in codes:
        print(f"batch {batch}: STOPPED after a key leak", file=sys.stderr)
        return 9
    if 3 in codes:
        print(f"batch {batch}: STOPPED after an API error ({api_reasons[0]})", file=sys.stderr)
        return 3
    if 2 in codes:
        print(f"batch {batch}: stopped, a run could not start", file=sys.stderr)
        return 2
    print(f"batch {batch}: {len(codes)} runs done", flush=True)
    return 0


# ---------------------------------------------------------------- handshake

def handshake(product: str) -> int:
    """`claude mcp add` and `claude mcp list` in a container of the product image, with no key (module text)."""
    try:
        image = load_image(product)
        server = image_server(product, image)
        slot = trees.load_slots(SLOTS_FILE).get(product)
        if not slot:
            raise SetupError(f"{SLOTS_FILE}: no slot for the tree {product!r}")
    except (SetupError, OSError, ValueError) as e:
        print(f"runner: {e}", file=sys.stderr)
        return 2
    if not proxy_healthy():
        print(f"runner: the proxy gives no answer at {HEALTH_URL}", file=sys.stderr)
        return 2
    token = proxy.new_token()
    route_run, name, url = f"handshake-{product}.{token[:8]}", "run-" + secrets.token_hex(6), proxy.route_url(token)
    cmd = ["docker", "run", "--rm", *CONTAINER_FLAGS, "--name", name, "--entrypoint", "/bin/bash", image["id"],
           "-c", claude_code.handshake_script(), "handshake", server, url]
    env = {k: v for k, v in os.environ.items() if k not in claude_code.SECRET_VARS.values()}
    proxy.add_route(ROUTES_FILE, token, {"run": route_run, "upstream": IDE_URLS[product], "project": slot["path"],
                                         "instructions": None})
    try:
        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                env=env)
        try:
            output, _ = proc.communicate(timeout=HANDSHAKE_LIMIT)
        except subprocess.TimeoutExpired:
            _kill(name, proc)
            output, _ = proc.communicate()
    except OSError as e:
        print(f"runner: docker does not start: {e}", file=sys.stderr)
        return 2
    finally:
        proxy.remove_route(ROUTES_FILE, token)
    print(f"== claude mcp add, claude mcp list in {image.get('image', '')} {image['id']} (exit {proc.returncode})")
    print(output.decode("utf-8", "replace").rstrip())
    lines = _read_jsonl(os.path.join(PROXY_LOG_DIR, route_run + ".jsonl"))
    print(f"== proxy log of the route ({len(lines)} lines)")
    for line in lines:
        print(json.dumps(line, ensure_ascii=False))
    ok = any(line.get("method") == "initialize" and line.get("status") == 200 for line in lines)
    print(f"== handshake {product}: {'PASS' if ok and proc.returncode == 0 else 'FAIL'}")
    return 0 if ok and proc.returncode == 0 else 1


# ---------------------------------------------------------------- canary

def canary(product: str) -> int:
    """One pass over the canary rows of the product against its IDE, for the tree of the product (module text)."""
    slot = trees.load_slots(SLOTS_FILE).get(product)
    if not slot:
        print(f"runner: {SLOTS_FILE}: no slot for the tree {product!r}", file=sys.stderr)
        return 1
    results = cli.canary_results(Path(SNAPSHOTS, product), IDE_URLS[product], slot["path"])
    if not results:
        print(f"{product}: no canary row")
        return 1
    for row, ok in results:
        print(f"{row} {'PASS' if ok else 'FAIL'}")
    return 0 if all(ok for _, ok in results) else 1


# ---------------------------------------------------------------- CLI

def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="python3 -m bench.runner", description=__doc__.splitlines()[0],
                                     allow_abbrev=False)
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run", help="one run", allow_abbrev=False, epilog=EXIT_CODES_RUN,
                         formatter_class=argparse.RawDescriptionHelpFormatter)
    run.add_argument("-question", required=True, help="the name of a tracked question (bench/questions/<name>.md)")
    run.add_argument("-arm", required=True, choices=ARMS)
    run.add_argument("-model", required=True)
    run.add_argument("-batch", required=True, help="the folder below RUNS")
    run.add_argument("-aid", choices=AIDS)
    run.add_argument("-variant", choices=VARIANTS)
    run.add_argument("-stop-after-tools", type=int, dest="stop_after_tools")
    run.add_argument("-no-tools", action="store_true", dest="no_tools")
    run.add_argument("-env-scrub", action="store_true", dest="env_scrub",
                     help=f"-e {claude_code.ENV_SCRUB} (no credential in the environment of Bash)")
    run.add_argument("-n", type=int, default=1, help="run number (default 1)")
    run.add_argument("-plugin-version", dest="plugin_version", help=PLUGIN_VERSION_HELP)
    run.add_argument("-dry-run", action="store_true", dest="dry_run")
    batch = sub.add_parser("batch", help="the runs of a plan", allow_abbrev=False, epilog=EXIT_CODES_BATCH,
                           formatter_class=argparse.RawDescriptionHelpFormatter)
    batch.add_argument("-plan", required=True,
                       help="a plan name (bench/plans/<name>.json) or the path of a plan file (bench.planfile)")
    batch.add_argument("-batch", required=True)
    batch.add_argument("-jobs", type=int, default=2, help="the count of runs at the same time (default %(default)s)")
    batch.add_argument("-seed", type=int, default=1)
    batch.add_argument("-plugin-version", dest="plugin_version", help=PLUGIN_VERSION_HELP)
    batch.add_argument("-products", help="<product>[,<product>...]: run only the runs of these products (default: all)")
    batch.add_argument("-no-model-check", action="store_true", dest="no_model_check",
                       help="send no canary row before the first run (the manifest records model_check none)")
    hs = sub.add_parser("handshake", help="Claude Code in the product image connects through the proxy",
                        allow_abbrev=False)
    hs.add_argument("-product", required=True, choices=sorted(IDE_URLS))
    cn = sub.add_parser("canary", help="one pass over the canary rows of the product against its IDE (no lock)",
                        allow_abbrev=False)
    cn.add_argument("-product", required=True, choices=sorted(IDE_URLS))
    return parser


def main(argv: list[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    try:
        if args.command == "run":
            if args.dry_run:
                return run_one(args)[0]
            with ide_lock(f"bench.runner run {args.batch}/{run_id_of(args)}"):
                return run_one(args)[0]
        if args.command == "batch":
            if not proxy.RUN_ID.fullmatch(args.batch):
                print(f"runner: batch {args.batch!r}: use only the characters A-Z a-z 0-9 . _ -", file=sys.stderr)
                return 2
            products = args.products.split(",") if args.products is not None else None
            for product in products or []:
                if product not in benchproducts.PRODUCTS:
                    print(f"runner: -products: unknown product {product!r}; "
                          f"known: {', '.join(sorted(benchproducts.PRODUCTS))}", file=sys.stderr)
                    return 2
            with ide_lock(f"bench.runner batch {args.batch}"):
                return run_batch(args.plan, args.batch, args.jobs, args.seed, args.plugin_version, products,
                                 not args.no_model_check)
        if args.command == "canary":
            return canary(args.product)
        with ide_lock(f"bench.runner handshake {args.product}"):
            return handshake(args.product)
    except Busy as e:
        print(f"runner: {e}; no run starts", file=sys.stderr)
        return 2


if __name__ == "__main__":
    # The main of the imported module: `planfile` imports `bench.runner`, so one copy of the module state exists.
    from bench import runner
    sys.exit(runner.main())
