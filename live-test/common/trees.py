"""Pinned benchmark trees: a copy of a product, a manifest and a repository with one commit.

    python3 -m common.trees make <product>      (run from live-test)
    python3 -m common.trees verify <product>

`make` takes a product of the product table (`common.benchproducts`). It refuses the checkout
WT/live-test/real-products/<product> when `suite.products.checkout_state` does not give `ok`: a
missing checkout, another commit or a changed tracked file. It copies the files that
`git ls-files` lists in the checkout to BENCH/trees/<product>, with no gitlink and no path of the
`left_out` of the product, and writes BENCH/trees/<product>.manifest: one line `<sha256>  <path>`
for each file, sorted by path (the hash of a symbolic link is the hash of its target text).
Then it makes a new repository there with one commit of these files (`git add -A -f`, so a
tracked file that `.gitignore` names stays in the commit; author `bench <bench@localhost>`), and
prepares the product for its IDE (PREPARATIONS). The files of the preparation (`.idea`, `.venv`)
come after the commit, and `.git/info/exclude` names them, so `git status` in the tree is clean.
A product with no entry in PREPARATIONS gets no `.idea` and no dependency. `make` refuses an
existing tree.
A failed `make` leaves its tree: remove the tree and its manifest before the next `make`.

`verify` prints each path of BENCH/trees/<product>.manifest that is absent or has a different
hash, and exits 0 when there is none.

    python3 -m common.trees slot <tree>         (a tree of BENCH/trees, for example caddy-plant-2)

`slot` makes a copy of the master tree BENCH/trees/<tree> at a neutral path, the slot path
SLOTS_ROOT/<slot id>/<product>: the path has no tree name. It copies only the files of the master
manifest, makes a new repository with one commit (author `dev <dev@localhost>`), prepares the
product as `make` does, checks the slot against the master manifest, and adds the entry of the
tree to SLOTS_FILE. It exits 2 when the slot folder SLOTS_ROOT/<slot id> exists or another tree
of SLOTS_FILE has the slot id. A failed `slot` leaves its slot folder: remove it before the next
`slot`. The master tree and its manifest stay as they are.

    python3 -m common.trees prepare <tree>      (a tree of SLOTS_FILE)

`prepare` prepares a slot that exists, in its folder, with the entry of its product in BOOTSTRAPS, else in
PREPARATIONS. It adds each line of the entry that `.git/info/exclude` does not have yet, runs the preparation, and
checks that `git status` is clean: `.git/info/exclude` or the `.gitignore` of the product must name each file of the
preparation. It prints `<tree>: prepared <slot path>` and exits 0. It exits 1 for a tree with no slot, a slot folder
that does not exist, a product with no preparation, a slot folder that is not the top of a git work tree (before a
write), a preparation command with an exit code other than 0, and a `git status` that is not clean.

BOOTSTRAPS prepares each product other than caddy and beets with the bootstrap of the product:
`live-test/real-products/_setup/<product>/bootstrap.sh <slot folder>`. Only `prepare` runs a bootstrap: `make` and
`slot` do not prepare these products. The slot folder must be the top of a git work tree; else the preparation stops
before the bootstrap starts.

    python3 -m common.trees digests

`digests` prints one line `<tree>: ok|different|absent` for each tree of WT/live-test/keygen/trees.json: `ok` when
BENCH/trees/<tree>.manifest has the tracked SHA-256, `different` when it has another, `absent` when there is no
manifest. It exits 1 when one tree is `different`. keygen/trees.json holds, for each tree, its product, the SHA-256
of its manifest and its plant: null, or the arguments `-lang`, `-names` and `-shared` of `keygen.plant make` with
the tree of the product as the source.
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

from common import benchproducts, settings
from suite.products import checkout_state

WT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
REAL_PRODUCTS = os.path.join(WT, "live-test", "real-products")
SETUP = os.path.join(REAL_PRODUCTS, "_setup")
BENCH = settings.data_root()
TREES = os.path.join(BENCH, "trees")
GIT_AUTHOR = ["-c", "user.name=bench", "-c", "user.email=bench@localhost"]
SLOTS_ROOT = settings.slots_root()
SLOTS_FILE = BENCH + "/trees/slots.json"
SLOT_AUTHOR = ["-c", "user.name=dev", "-c", "user.email=dev@localhost"]
RECIPES_FILE = os.path.join(WT, "live-test", "keygen", "trees.json")

# The .idea files of live-test/real-products/_setup/<product>/bootstrap.sh, with the same text.
CADDY_WORKSPACE = """<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="GOROOT" url="file://{goroot}" />
</project>
"""
CADDY_IDEA = {
    "modules.xml": """<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ProjectModuleManager">
    <modules>
      <module fileurl="file://$PROJECT_DIR$/.idea/caddy.iml" filepath="$PROJECT_DIR$/.idea/caddy.iml" />
    </modules>
  </component>
</project>
""",
    "caddy.iml": """<?xml version="1.0" encoding="UTF-8"?>
<module type="WEB_MODULE" version="4">
  <component name="Go" enabled="true" />
  <component name="GoModuleSettings" enabled="true" />
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$" />
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
  </component>
</module>
""",
}
BEETS_IDEA = {
    "modules.xml": """<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ProjectModuleManager">
    <modules>
      <module fileurl="file://$PROJECT_DIR$/.idea/beets.iml" filepath="$PROJECT_DIR$/.idea/beets.iml" />
    </modules>
  </component>
</project>
""",
    "beets.iml": """<?xml version="1.0" encoding="UTF-8"?>
<module external.system.id="pyproject.toml" type="PYTHON_MODULE" version="4">
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$">
      <sourceFolder url="file://$MODULE_DIR$" isTestSource="false" />
      <sourceFolder url="file://$MODULE_DIR$/test" isTestSource="true" />
      <excludeFolder url="file://$MODULE_DIR$/.venv" />
    </content>
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
  </component>
</module>
""",
}


def _write_idea(tree: str, files: dict[str, str]) -> None:
    idea = os.path.join(tree, ".idea")
    os.makedirs(idea, exist_ok=True)
    for name, text in files.items():
        with open(os.path.join(idea, name), "w", encoding="utf-8") as f:
            f.write(text)


def _prepare_caddy(tree: str) -> None:
    subprocess.run(["go", "mod", "download"], cwd=tree, check=True)
    goroot = subprocess.run(["go", "env", "GOROOT"], cwd=tree, check=True,
                            capture_output=True, text=True).stdout.strip()
    _write_idea(tree, {"workspace.xml": CADDY_WORKSPACE.format(goroot=goroot), **CADDY_IDEA})


def _prepare_beets(tree: str) -> None:
    subprocess.run(["uv", "sync", "--locked", "--python", "3.12", "--quiet"], cwd=tree, check=True)
    _write_idea(tree, BEETS_IDEA)


def _work_tree_top(tree: str) -> str | None:
    """The text of `git rev-parse --show-toplevel` in tree; None when git fails."""
    try:
        return os.fsdecode(_git(tree, "rev-parse", "--show-toplevel")).strip()
    except subprocess.CalledProcessError:
        return None


def _bootstrap(product: str):
    """The preparation that runs SETUP/<product>/bootstrap.sh with the tree folder as its first argument."""
    def prepare(tree: str) -> None:
        # With no .git, most bootstraps end with exit 0 and prepare nothing. Inside another work tree, git answers
        # for the outer one. Thus the check comes before the bootstrap.
        top = _work_tree_top(tree)
        if top is None or os.path.realpath(top) != os.path.realpath(tree):
            raise ValueError(f"{tree}: not the top of a git work tree; the bootstrap of {product} needs one")
        subprocess.run(["bash", os.path.join(SETUP, product, "bootstrap.sh"), tree], check=True)
    return prepare


# product -> (preparation, the lines for .git/info/exclude)
PREPARATIONS = {
    "caddy": (_prepare_caddy, ["/.idea/"]),
    "beets": (_prepare_beets, ["/.idea/", "/.venv/", "__pycache__/"]),
}
# Each product of the table, in the order of the table: its entry of PREPARATIONS, else no preparation.
PRODUCTS = {p: PREPARATIONS.get(p, (None, [])) for p in benchproducts.PRODUCTS}
# product -> (preparation, the lines for .git/info/exclude); only `prepare` runs these preparations
BOOTSTRAPS = {
    "vitess": (_bootstrap("vitess"), ["/.idea/"]),
    "django": (_bootstrap("django"), ["/.idea/", "/.venv/"]),
    "spring-framework": (_bootstrap("spring-framework"), ["/.idea/"]),
    "jitsi-videobridge": (_bootstrap("jitsi-videobridge"), ["/.idea/"]),
    "backstage": (_bootstrap("backstage"), ["/.idea/"]),
    "webpack": (_bootstrap("webpack"), ["/.idea/"]),
    "lychee": (_bootstrap("lychee"), ["/.idea/"]),
    "ruff": (_bootstrap("ruff"), ["/.idea/"]),
}


def _git(repo: str, *args: str) -> bytes:
    return subprocess.run(["git", "-C", repo, *args], check=True, capture_output=True).stdout


def checkout_files(product: str, checkout: str) -> list[str]:
    """The paths of `git ls-files -s` in checkout, in the order of git: no gitlink (mode 160000) and no path of the
    `left_out` of the product (a text with `/` at the end is a folder, another text is one file)."""
    left_out = benchproducts.PRODUCTS[product]["left_out"]
    files = []
    for entry in _git(checkout, "ls-files", "-s", "-z").split(b"\0"):
        if not entry:
            continue
        meta, path = entry.split(b"\t", 1)
        rel = os.fsdecode(path)
        gitlink = meta.startswith(b"160000 ")
        if not gitlink and not any(rel.startswith(t) if t.endswith("/") else rel == t for t in left_out):
            files.append(rel)
    return files


def pinned_checkout(product: str) -> str:
    """The checkout REAL_PRODUCTS/<product>. ValueError when it is not at its pin or has a changed tracked file."""
    state = checkout_state(Path(WT), f"live-test/real-products/{product}")
    if state != "ok":
        raise ValueError(f"live-test/real-products/{product}: {state}; a tree needs the checkout at its pin")
    return os.path.join(REAL_PRODUCTS, product)


def copy_tree(src: str, dst: str, files: list[str]) -> None:
    """Copy the files (paths relative to src) to dst, with their modes; a symbolic link stays a link."""
    os.makedirs(dst, exist_ok=True)
    for rel in files:
        s, d = os.path.join(src, rel), os.path.join(dst, rel)
        os.makedirs(os.path.dirname(d), exist_ok=True)
        if os.path.islink(s):
            os.symlink(os.readlink(s), d)
        else:
            shutil.copy2(s, d)


def _digest(path: str) -> str:
    h = hashlib.sha256()
    if os.path.islink(path):
        h.update(os.fsencode(os.readlink(path)))
    else:
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                h.update(chunk)
    return h.hexdigest()


def manifest_digest(manifest_path: str) -> str:
    """The SHA-256 of the bytes of the manifest file, hex."""
    with open(manifest_path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def write_manifest(root: str, files: list[str], path: str) -> None:
    with open(path, "w", encoding="utf-8", errors="surrogateescape", newline="\n") as f:
        for rel in sorted(files):
            f.write(f"{_digest(os.path.join(root, rel))}  {rel}\n")


def verify_manifest(root: str, path: str) -> list[str]:
    """Return the paths of the manifest that are absent below root or have a different hash."""
    differ = []
    with open(path, encoding="utf-8", errors="surrogateescape", newline="\n") as f:
        for line in f:
            sha, rel = line.rstrip("\n").split("  ", 1)
            try:
                same = _digest(os.path.join(root, rel)) == sha
            except OSError:
                same = False
            if not same:
                differ.append(rel)
    return differ


def _known(product: str) -> None:
    """ValueError `unknown product ...` for a name that is no product of PRODUCTS."""
    if product not in PRODUCTS:
        raise ValueError(f"unknown product {product!r}; known: {', '.join(sorted(PRODUCTS))}")


def make(product: str, checkout: str, trees: str) -> str:
    """Make the pinned tree trees/<product> from the files of checkout (`checkout_files`); return its path."""
    _known(product)
    tree = os.path.join(trees, product)
    if os.path.lexists(tree):
        raise FileExistsError(f"{tree} exists")
    files = checkout_files(product, checkout)
    copy_tree(checkout, tree, files)
    write_manifest(tree, files, tree + ".manifest")
    commit_and_prepare(tree, files, product)
    return tree


def commit_and_prepare(tree: str, files: list[str], product: str | None, author: list[str] = GIT_AUTHOR) -> None:
    """Make a new repository in tree with one commit of the files (`git add -A -f`; author and committer from the git
    options `author`, by default `bench <bench@localhost>`; message `Initial commit`). With a product of PRODUCTS:
    then add its lines to `.git/info/exclude`, run its preparation when it has one, and check that `git status` is
    clean."""
    _git(tree, "init", "-q")
    _git(tree, "add", "-A", "-f")
    _git(tree, *author, "commit", "-q", "-m", "Initial commit")
    committed = [os.fsdecode(p) for p in _git(tree, "ls-files", "-z").split(b"\0") if p]
    if set(committed) != set(files):
        raise RuntimeError(f"the commit has {len(committed)} files, the checkout {len(files)}")
    if product is None:
        return
    _prepare(tree, *PRODUCTS[product])


def _prepare(tree: str, prepare, exclude: list[str]) -> None:
    """Add each line of exclude that `.git/info/exclude` does not have yet, run the preparation when there is one, and
    check that `git status` is clean."""
    path = os.path.join(tree, ".git", "info", "exclude")
    with open(path, encoding="utf-8") as f:
        have = f.read().splitlines()
    with open(path, "a", encoding="utf-8") as f:
        f.write("".join(line + "\n" for line in exclude if line not in have))
    if prepare is not None:
        prepare(tree)
    status = _git(tree, "status", "--porcelain").decode("utf-8", "replace")
    if status:
        raise RuntimeError(f"git status in {tree} is not clean after the preparation:\n{status}")


class SlotConflict(Exception):
    """The slot folder exists, or another tree has the slot id."""


def product_of(tree: str) -> str:
    """The product whose `tree_names` holds the tree: `caddy` for `caddy` and for `caddy-plant-2`."""
    for product in PRODUCTS:
        if tree in benchproducts.tree_names(product):
            return product
    raise ValueError(f"tree {tree!r} is not <product> or <product>-plant-<n> of the products "
                     f"{', '.join(sorted(PRODUCTS))}")


def slot_id(tree: str) -> str:
    return hashlib.sha256(("slot:" + tree).encode("utf-8")).hexdigest()[:4]


def slot_path(tree: str, root: str = SLOTS_ROOT) -> str:
    return os.path.join(root, slot_id(tree), product_of(tree))


def load_slots(path: str = SLOTS_FILE) -> dict:
    """{"<tree>": {"slot": "<id>", "path": "<slot path>", "product": "<product>"}}; {} when there is no file."""
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def _manifest_files(manifest: str) -> list[str]:
    with open(manifest, encoding="utf-8", errors="surrogateescape", newline="\n") as f:
        return [line.rstrip("\n").split("  ", 1)[1] for line in f if line.strip()]


def make_slot(tree: str, trees: str = TREES, root: str = SLOTS_ROOT, slots_file: str = SLOTS_FILE) -> dict:
    """Make the slot of the master tree trees/<tree> (see the module text); return its entry of slots_file."""
    product = product_of(tree)
    master = os.path.join(trees, tree)
    manifest = master + ".manifest"
    if not os.path.isdir(master) or not os.path.isfile(manifest):
        raise FileNotFoundError(f"no master tree {master} with its manifest")
    sid, path = slot_id(tree), slot_path(tree, root)
    slots = load_slots(slots_file)
    others = sorted(t for t, e in slots.items() if t != tree and e.get("slot") == sid)
    if others:
        raise SlotConflict(f"the slot id {sid} of {tree} is the slot id of {', '.join(others)} in {slots_file}")
    if os.path.lexists(os.path.dirname(path)):
        raise SlotConflict(f"the slot folder {os.path.dirname(path)} exists")
    files = _manifest_files(manifest)
    copy_tree(master, path, files)
    commit_and_prepare(path, files, product, SLOT_AUTHOR)
    differ = verify_manifest(path, manifest)
    if differ:
        raise RuntimeError(f"{len(differ)} files of {path} differ from {manifest}, the first: {differ[0]}")
    entry = {"slot": sid, "path": path, "product": product}
    slots[tree] = entry
    tmp = slots_file + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(slots, f, indent=2, sort_keys=True)
        f.write("\n")
    os.replace(tmp, slots_file)
    return entry


def prepare_slot(tree: str, slots_file: str = SLOTS_FILE) -> str:
    """Prepare the slot of the tree in slots_file again (`_prepare` with the entry of the product in BOOTSTRAPS, else
    in PRODUCTS); return its slot path."""
    entry = load_slots(slots_file).get(tree)
    if entry is None:
        raise ValueError(f"{slots_file}: no slot for the tree {tree!r}")
    product = entry["product"]
    prepare, exclude = BOOTSTRAPS.get(product, PRODUCTS[product])
    if prepare is None:
        raise ValueError(f"the product {product} has no preparation")
    if not os.path.isdir(entry["path"]):
        raise ValueError(f"the slot folder {entry['path']} of {slots_file} does not exist")
    top = _work_tree_top(entry["path"])  # before `_prepare` writes into .git/info/exclude
    if top is None or os.path.realpath(top) != os.path.realpath(entry["path"]):
        raise ValueError(f"{entry['path']}: not the top of a git work tree; the preparation of {product} needs one")
    _prepare(entry["path"], prepare, exclude)
    return entry["path"]


def main(argv: list[str]) -> int:
    if argv == ["digests"]:
        with open(RECIPES_FILE, encoding="utf-8") as f:
            recipes = json.load(f)
        different = False
        for tree, recipe in recipes.items():
            manifest = os.path.join(TREES, tree + ".manifest")
            if not os.path.isfile(manifest):
                state = "absent"
            elif manifest_digest(manifest) == recipe["manifest_sha256"]:
                state = "ok"
            else:
                state, different = "different", True
            print(f"{tree}: {state}")
        return 1 if different else 0
    if len(argv) != 2 or argv[0] not in ("make", "verify", "slot", "prepare"):
        print("usage: python3 -m common.trees make <product> | verify <product> | slot <tree> | prepare <tree>"
              " | digests", file=sys.stderr)
        return 2
    command, name = argv
    if command == "prepare":
        try:
            path = prepare_slot(name, SLOTS_FILE)
        except (ValueError, RuntimeError, subprocess.CalledProcessError) as e:
            print(f"trees: {e}", file=sys.stderr)
            return 1
        print(f"{name}: prepared {path}")
        return 0
    if command == "slot":
        try:
            entry = make_slot(name, TREES, SLOTS_ROOT, SLOTS_FILE)
        except SlotConflict as e:
            print(f"trees: {e}", file=sys.stderr)
            return 2
        except (ValueError, FileNotFoundError, RuntimeError) as e:
            print(f"trees: {e}", file=sys.stderr)
            return 1
        print(f"{name}: slot {entry['slot']} at {entry['path']}")
        return 0
    if command == "make":
        try:
            _known(name)  # before the pin check: a typing error does not look like a missing checkout
            tree = make(name, pinned_checkout(name), TREES)
        except (ValueError, FileExistsError) as e:
            print(f"trees: {e}", file=sys.stderr)
            return 1
        print(f"{name}: ready {tree}")
        return 0
    differ = verify_manifest(os.path.join(TREES, name), os.path.join(TREES, name + ".manifest"))
    for rel in differ:
        print(rel)
    return 1 if differ else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
