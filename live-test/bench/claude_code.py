"""The code of the agent benchmark that is specific to Claude Code: its arguments, its transcript, its secret, its MCP
configuration and the shell text of the connection check. The module imports nothing from `bench.runner`.

`flags` gives the arguments of `claude` of each run. `mcp_config` gives the value of
MCP_CONFIG_FLAG for one HTTP server. `handshake_script` is the shell text of the connection check of `runner
handshake`: the server name is `$1` and the route URL is `$2`.

`secret_env` gives the variable of the secret in the container and its value, by the login kind `settings.login()`
(the variable BENCH_LOGIN; SECRET_VARS): the login `api-key` gives ANTHROPIC_API_KEY, and the login `subscription`
gives CLAUDE_CODE_OAUTH_TOKEN (the token that `claude setup-token` prints). The value is the text of the secret file
`settings.secret_file()` (the variable BENCH_SECRET_FILE) with no white space at the two ends (`read_key`). A file
that is absent, empty or has more than one line is a KeyFileError, a ValueError whose message never holds the
content, and names the file by its variable, not by its path. `secret_name` gives the variable only and reads no
file. No container run with the login `subscription` is verified yet.

The transcript parser (`parse_transcript`) reads the stream-json events of Claude Code. Claude Code writes one `result`
event at the end of each turn of the session: a run whose agent waits for a background task has more than one. The
result event of the answer (`result`) is the last result event with a `structured_output`, else the last result
event. The runner reads the outcome, its reason and the answer from this event. `total_cost_usd` and `modelUsage` are
totals of the session: `cost_usd` and `model_usage` come from the last result event. `num_turns` and `usage` are
values of one turn: `turns` is the sum of `num_turns` over the result events, and `usage` is the sum of their `usage`
(`_add_usage`: numbers add, objects add by key, and each other value comes from the later event). With one result
event, each value is the value of that event. The parser also reads the `tool_use` blocks of `message.content` of an
`assistant` event (also of a subagent), with their `id` and `name`, one time for each block id, and the `name` and
`status` of each entry of `mcp_servers` of the first `system` event with the subtype `init`. A tool name stays as the
transcript has it (an IDE tool is
`mcp__<server name>__<tool>`; `ToolSearch` and `StructuredOutput` are counted too). A line that is no JSON object and
an event of another type are skipped.

The names of the tools of Claude Code that the triage reads (`bench.triage`) are here too: ANSWER_TOOL, IDE_PREFIX,
TEXT_TOOLS, EDIT_TOOLS, SHELL_TOOL and REPO_TOOLS.
"""
import collections
import json

from common import settings

MCP_CONFIG_FLAG = "--mcp-config"
NO_TOOLS = ("--tools", "")                        # `-no-tools` (the memory probe)
NO_TOOL_SEARCH = "ENABLE_TOOL_SEARCH=false"       # `-variant no-tool-search`
ENV_SCRUB = "CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1"  # `-env-scrub`
ANSWER_TOOL = "StructuredOutput"                  # the tool of the answer (`--json-schema`)
IDE_PREFIX = "mcp__"                              # the prefix of an MCP tool: mcp__<server name>__<tool>
TEXT_TOOLS = ("Grep",)                            # plus a SHELL_TOOL call whose command has grep, rg, ag or ack
EDIT_TOOLS = ("Edit", "Write", "NotebookEdit")
SHELL_TOOL = "Bash"
REPO_TOOLS = ("Bash", "WebFetch", "WebSearch")    # the tools that can read the repository of the harness
SECRET_VARS = {"api-key": "ANTHROPIC_API_KEY", "subscription": "CLAUDE_CODE_OAUTH_TOKEN"}  # by settings.LOGINS


class KeyFileError(ValueError):
    """The key file is absent, empty or has more than one line. The message never holds the content."""


def flags(prompt: str, model: str, schema: dict) -> list[str]:
    """The arguments of `claude` of each run. The prompt comes first, before the options with
    more than one value (`--mcp-config`, `--tools`)."""
    return ["-p", prompt, "--model", model, "--effort", "medium", "--output-format", "stream-json", "--verbose",
            "--no-session-persistence", "--permission-mode", "bypassPermissions",
            "--json-schema", json.dumps(schema, separators=(",", ":")), "--strict-mcp-config"]


def mcp_config(server_name: str, url: str) -> dict:
    """The MCP configuration of a plugin arm: one HTTP server."""
    return {"mcpServers": {server_name: {"type": "http", "url": url}}}


def handshake_script() -> str:
    """The shell text of the connection check: `claude mcp add` of the server `$1` at the URL `$2`, then
    `claude mcp list`."""
    return 'claude mcp add --transport http "$1" "$2" && claude mcp list'


def read_key(path: str | None = None) -> str:
    """The secret (an API key or a token): the text of the key file (default: `settings.secret_file()`) without white
    space at the two ends. A message names the default file by its variable, not by its path."""
    label = path or "the file of BENCH_SECRET_FILE"
    path = path or settings.secret_file()
    try:
        with open(path, encoding="utf-8") as f:
            text = f.read().strip()
    except FileNotFoundError:
        raise KeyFileError(f"{label}: the key file is absent") from None
    except (OSError, UnicodeDecodeError) as e:
        raise KeyFileError(f"{label}: the key file cannot be read ({type(e).__name__})") from None
    if not text:
        raise KeyFileError(f"{label}: the key file is empty")
    if len(text.splitlines()) > 1:
        raise KeyFileError(f"{label}: the key file has more than one line")
    return text


def secret_name() -> str:
    """The variable of the secret in the container, by `settings.login()`. Reads no file."""
    return SECRET_VARS[settings.login()]


def secret_env() -> tuple[str, str]:
    """(the variable, the value) of the secret, by `settings.login()` (module text)."""
    return secret_name(), read_key()


# ---------------------------------------------------------------- transcript parser (stream-json of Claude Code)

def event(raw) -> dict | None:
    try:
        event = json.loads(raw)
    except ValueError:
        return None
    return event if isinstance(event, dict) else None


def tool_uses(event: dict | None) -> list[tuple[str | None, str]]:
    """The (id, name) of each `tool_use` block of an `assistant` event."""
    if not event or event.get("type") != "assistant":
        return []
    message = event.get("message")
    content = message.get("content") if isinstance(message, dict) else None
    if not isinstance(content, list):
        return []
    return [(b.get("id"), b["name"]) for b in content
            if isinstance(b, dict) and b.get("type") == "tool_use" and isinstance(b.get("name"), str)]


def _mcp_status(event: dict) -> dict | None:
    """{server name: status} of `mcp_servers` of an init event; None when the field is no list."""
    servers = event.get("mcp_servers")
    if not isinstance(servers, list):
        return None
    return {s["name"]: s.get("status") for s in servers if isinstance(s, dict) and isinstance(s.get("name"), str)}


def _add_usage(a, b):
    """`b` added to `a`, two `usage` values: numbers add, objects add by key, and each other value is `b`."""
    if isinstance(a, dict) and isinstance(b, dict):
        return {**a, **{k: _add_usage(a.get(k), v) for k, v in b.items()}}
    if isinstance(a, (int, float)) and isinstance(b, (int, float)):
        return a + b
    return b


def parse_transcript(lines) -> dict:
    """`result` (the result event of the answer, or None), `cost_usd`, `turns`, `usage` and `model_usage` (of the
    result events), `tools` ({name: count}), `first_tools` (the first 5 names in order) and `mcp_status` (of the first
    init event; None with no init event or no `mcp_servers` list) of the stream-json lines (str or bytes). See the
    module text."""
    results, names, seen, mcp_status, init = [], [], set(), None, False
    for raw in lines:
        ev = event(raw)
        if ev is None:
            continue
        if ev.get("type") == "system" and ev.get("subtype") == "init" and not init:
            init, mcp_status = True, _mcp_status(ev)
        if ev.get("type") == "result":
            results.append(ev)
        for block_id, name in tool_uses(ev):
            if block_id is not None:
                if block_id in seen:
                    continue
                seen.add(block_id)
            names.append(name)
    answers = [ev for ev in results if ev.get("structured_output") is not None]
    last = results[-1] if results else {}
    turns = [ev["num_turns"] for ev in results if isinstance(ev.get("num_turns"), int)]
    usage = None
    for ev in results:
        if ev.get("usage") is not None:
            usage = _add_usage(usage, ev["usage"])
    return {"result": (answers or results or [None])[-1], "cost_usd": last.get("total_cost_usd"),
            "turns": sum(turns) if turns else None, "usage": usage, "model_usage": last.get("modelUsage"),
            "tools": dict(collections.Counter(names)), "first_tools": names[:5], "mcp_status": mcp_status}
