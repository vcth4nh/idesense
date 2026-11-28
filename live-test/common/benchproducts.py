"""The product table of the agent benchmark: the products and the kinds of the benchmark IDEs.

`live-test/bench/products.json` (TABLE_FILE) holds the table:

    {"ides": {"<kind>": {"port": <int>, "server_name": "<text>"}, ...},
     "products": {"<product>": {"lang": "<language>", "ide": "<kind>" or null, "plants": <int>,
                                "left_out": ["<path>", ...],
                                "image": {"versions": {"<field>": "<command>", ...},
                                          "check": "<command>" or null,
                                          "setup": ["<file name>", ...]} or null},
                  ...}}

- `ides`: the kinds of the benchmark IDEs (`bench/ide/bench-ide.sh`). `port` is the MCP port of the IDE.
  `server_name` is the `serverName` of the plugin in that IDE (`IdeProductInfo.IdeProduct`).
- `products`: the products of the benchmark, in the order of the table. Each product is a folder of
  `live-test/real-products/products.json` (PRODUCTS_FILE).
- `lang`: the language of the product, one of LANGS.
- `ide`: the kind of the benchmark IDE that opens the trees of the product, or null for no benchmark IDE. A benchmark
  IDE opens the trees of one product (`bench/build.py`), so two products never have the same kind.
- `plants`: the number of plant trees. The trees of a product are `<product>` and `<product>-plant-<n>` for n from 1
  to `plants` (`tree_names`).
- `left_out`: the paths of the checkout that no tree of the product gets. A path is relative to the root of the
  checkout. A path with `/` at the end is a folder, another path is one file.
- `image`: the recipe of the product image, or null for no image. `versions` gives the version fields of the image
  record (`BENCH/images/<product>.json`): for each field, a shell command in the image whose first output line is the
  value. `check` is null, or a shell command that the gate of the image runs in each tree. `setup` gives the names of
  the setup files of the recipe. The files are in the folder `live-test/real-products/_setup/<product>/`, and the
  build of the image must copy them into its build context.

`problems(table, folders)` gives one text for each failed rule. Each text starts with the place in the table, for
example `products.vitess.left_out[0]: ...`. The rules:
- The top object has exactly the keys `ides` and `products`, both objects. When this rule fails, it is the only
  problem.
- A kind matches `^[a-z][a-z0-9-]*$` and has exactly the keys `port` and `server_name`. `port` is an int from 1024 to
  65535, not a port of the fleet (FLEET_PORTS), and no other kind has it. `server_name` is a text with one or more
  characters.
- A product is a folder of `folders` and has exactly the keys `lang`, `ide`, `plants`, `left_out` and `image`. `lang`
  is in LANGS. `ide` is null or a kind of `ides`, and no other product has the same kind.
- `plants` is an int from 0 to 9.
- `left_out` is a list of texts. A text is not empty and has no `\\`, `*`, `?` or `[`. It does not start with `/`, and
  no part between two `/` is `..` or empty. One `/` at the end is permitted (a folder).
- `image` is null, or an object with exactly the keys `versions`, `check` and `setup`. `versions` is an object: each
  key matches `^[a-z][a-z0-9_]*$` and is not a field that the image record has already (RECORD_FIELDS); each value is
  a text with one or more characters. `check` is null or a text with one or more characters. `setup` is a list of
  texts. Each text matches `^[A-Za-z0-9][A-Za-z0-9._-]*$` (a file name, no folder), and no text is in the list more
  than one time.
- An object (a kind, a product, an `image`) with another set of keys gives one problem, and `problems` does no other
  check of its fields.
A bool is not an int for these rules.

`load()` reads the table, checks it against the folders of PRODUCTS_FILE and gives it. A file that it cannot read as
JSON is a ValueError `<path>: no product table (<error>)`. A table with problems is a ValueError
`<path>: <problem>; <problem>`. The import of this module loads the tracked table (TABLE), so a bad table stops each
command that uses it. IDES and PRODUCTS are the two parts of TABLE. `server_name(product)` and `ide_url(product)` give
the server name and the MCP URL of the IDE of the product, or None for a product with no kind.
"""
import json
import os
import re
from pathlib import Path

from common import mcp, settings
from suite.products import load_products

TABLE_FILE = os.path.join(settings.live_test_root(), "bench", "products.json")
PRODUCTS_FILE = os.path.join(settings.live_test_root(), "real-products", "products.json")
LANGS = ("go", "python", "java", "kotlin", "typescript", "javascript", "php", "rust")
# The fields that `bench.images build` writes into each image record.
RECORD_FIELDS = ("image", "id", "built", "claude_version", "server_name", "trees", "slots")
FLEET_PORTS = mcp.FLEET_PORTS
KIND_NAME = re.compile(r"[a-z][a-z0-9-]*")
VERSION_FIELD = re.compile(r"[a-z][a-z0-9_]*")
SETUP_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*")
PRODUCT_KEYS = ("lang", "ide", "plants", "left_out", "image")


def _is_int(value, low: int, high: int) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and low <= value <= high


def _is_text(value) -> bool:
    return isinstance(value, str) and value != ""


def _key_problem(place: str, value, keys: tuple[str, ...]) -> str | None:
    """The problem of a value that is not an object with exactly `keys`; None for a good object."""
    if not isinstance(value, dict):
        return f"{place}: not an object"
    texts = [f"no key {k}" for k in keys if k not in value] + [f"an unknown key {k!r}" for k in value if k not in keys]
    return f"{place}: " + ", ".join(texts) if texts else None


def _kind_problems(ides: dict) -> list[str]:
    found, ports = [], {}
    for kind, entry in ides.items():
        place = f"ides.{kind}"
        if not KIND_NAME.fullmatch(kind):
            found.append(f"{place}: the name of a kind must match ^{KIND_NAME.pattern}$")
        problem = _key_problem(place, entry, ("port", "server_name"))
        if problem:
            found.append(problem)
            continue
        port = entry["port"]
        if not _is_int(port, 1024, 65535):
            found.append(f"{place}.port: {port!r} is not an int from 1024 to 65535")
        elif port in FLEET_PORTS:
            found.append(f"{place}.port: {port} is a port of the fleet ({FLEET_PORTS[0]} to {FLEET_PORTS[-1]})")
        elif port in ports:
            found.append(f"{place}.port: the kind {ports[port]} has the port {port} too")
        else:
            ports[port] = kind
        if not _is_text(entry["server_name"]):
            found.append(f"{place}.server_name: not a text with one or more characters")
    return found


def _path_ok(path) -> bool:
    if not _is_text(path) or path.startswith("/") or any(c in path for c in "\\*?["):
        return False
    parts = (path[:-1] if path.endswith("/") else path).split("/")
    return all(part not in ("", "..") for part in parts)


def _left_out_problems(place: str, paths) -> list[str]:
    if not isinstance(paths, list):
        return [f"{place}: not a list"]
    return [f"{place}[{i}]: {path!r} is not a relative path with no \\, *, ?, [ and no empty or .. part"
            for i, path in enumerate(paths) if not _path_ok(path)]


def _setup_problems(place: str, names) -> list[str]:
    if not isinstance(names, list):
        return [f"{place}: not a list"]
    found, seen = [], set()
    for i, name in enumerate(names):
        if not isinstance(name, str) or not SETUP_NAME.fullmatch(name):
            found.append(f"{place}[{i}]: {name!r} is not a file name that matches ^{SETUP_NAME.pattern}$")
        elif name in seen:
            found.append(f"{place}[{i}]: {name!r} is in the list more than one time")
        else:
            seen.add(name)
    return found


def _image_problems(place: str, image) -> list[str]:
    if image is None:
        return []
    if not isinstance(image, dict):
        return [f"{place}: not null or an object"]
    problem = _key_problem(place, image, ("versions", "check", "setup"))
    if problem:
        return [problem]
    found = []
    versions = image["versions"]
    if not isinstance(versions, dict):
        found.append(f"{place}.versions: not an object")
    else:
        for field, command in versions.items():
            if not VERSION_FIELD.fullmatch(field):
                found.append(f"{place}.versions.{field}: the name of a field must match ^{VERSION_FIELD.pattern}$")
            elif field in RECORD_FIELDS:
                found.append(f"{place}.versions.{field}: the image record has the field {field} already")
            if not _is_text(command):
                found.append(f"{place}.versions.{field}: not a text with one or more characters")
    if image["check"] is not None and not _is_text(image["check"]):
        found.append(f"{place}.check: not null or a text with one or more characters")
    return found + _setup_problems(f"{place}.setup", image["setup"])


def _product_problems(products: dict, ides: dict, folders: set[str]) -> list[str]:
    found, owners = [], {}
    for product, entry in products.items():
        place = f"products.{product}"
        if product not in folders:
            found.append(f"{place}: not a folder of live-test/real-products/products.json")
        problem = _key_problem(place, entry, PRODUCT_KEYS)
        if problem:
            found.append(problem)
            continue
        if entry["lang"] not in LANGS:
            found.append(f"{place}.lang: {entry['lang']!r} is not one of {', '.join(LANGS)}")
        kind = entry["ide"]
        if kind is not None:
            if not isinstance(kind, str) or kind not in ides:
                found.append(f"{place}.ide: {kind!r} is not null or a kind of ides")
            elif kind in owners:
                found.append(f"{place}.ide: the product {owners[kind]} has the kind {kind} too")
            else:
                owners[kind] = product
        if not _is_int(entry["plants"], 0, 9):
            found.append(f"{place}.plants: {entry['plants']!r} is not an int from 0 to 9")
        found += _left_out_problems(f"{place}.left_out", entry["left_out"])
        found += _image_problems(f"{place}.image", entry["image"])
    return found


def problems(table, folders: set[str]) -> list[str]:
    """One text for each failed rule of the table (see the module text); [] for a good table."""
    problem = _key_problem("the top object", table, ("ides", "products"))
    if problem:
        return [problem]
    found = [f"{key}: not an object" for key in ("ides", "products") if not isinstance(table[key], dict)]
    if found:
        return found
    return _kind_problems(table["ides"]) + _product_problems(table["products"], table["ides"], folders)


def load(path: str = TABLE_FILE, products_file: str = PRODUCTS_FILE) -> dict:
    """The table at `path`, checked against the folders of `products_file`. ValueError: the path, then each
    problem."""
    try:
        with open(path, encoding="utf-8") as f:
            table = json.load(f)
    except (OSError, ValueError) as e:
        raise ValueError(f"{path}: no product table ({type(e).__name__}: {e})") from e
    found = problems(table, {p.folder for p in load_products(Path(products_file))})
    if found:
        raise ValueError(f"{path}: " + "; ".join(found))
    return table


TABLE = load()
IDES = TABLE["ides"]
PRODUCTS = TABLE["products"]


def tree_names(product: str) -> list[str]:
    """`<product>`, then `<product>-plant-<n>` for n from 1 to the `plants` of the product."""
    return [product] + [f"{product}-plant-{n}" for n in range(1, PRODUCTS[product]["plants"] + 1)]


def server_name(product: str) -> str | None:
    """The `server_name` of the kind of the product; None for a product with no kind."""
    kind = PRODUCTS[product]["ide"]
    return IDES[kind]["server_name"] if kind else None


def ide_url(product: str) -> str | None:
    """The MCP URL of the benchmark IDE of the product; None for a product with no kind."""
    kind = PRODUCTS[product]["ide"]
    return f"http://127.0.0.1:{IDES[kind]['port']}/mcp/streamable-http" if kind else None
