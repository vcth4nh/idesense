import contextlib
import hashlib
import io
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
import unittest
from unittest import mock

from common import settings, trees

TREE_NAMES = ["caddy", "caddy-plant-1", "caddy-plant-2", "caddy-plant-3",
              "beets", "beets-plant-1", "beets-plant-2", "beets-plant-3",
              "vitess", "django", "spring-framework", "jitsi-videobridge", "backstage", "webpack", "lychee", "ruff"]
GITLINK = "160000," + "1" * 40 + ",third/sub"
WIDE = ["vitess", "django", "spring-framework", "jitsi-videobridge", "backstage", "webpack", "lychee", "ruff"]


def write(root, rel, text, mode=0o644):
    path = os.path.join(root, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    os.chmod(path, mode)


class TreeTestCase(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = tmp.name


class ManifestTest(TreeTestCase):
    def make_tree(self):
        root = os.path.join(self.tmp, "tree")
        write(root, "a.txt", "alpha\n")
        write(root, "sub/b.txt", "beta\n")
        write(root, "sub/م.txt", "gamma\n")
        manifest = os.path.join(self.tmp, "tree.manifest")
        trees.write_manifest(root, ["sub/b.txt", "sub/م.txt", "a.txt"], manifest)
        return root, manifest

    def test_manifest_detects_changed_file(self):
        root, manifest = self.make_tree()
        with open(manifest, encoding="utf-8") as f:
            paths = [line.rstrip("\n").split("  ", 1)[1] for line in f]
        self.assertEqual(["a.txt", "sub/b.txt", "sub/م.txt"], paths)
        self.assertEqual([], trees.verify_manifest(root, manifest))
        write(root, "sub/b.txt", "beta, changed\n")
        self.assertEqual(["sub/b.txt"], trees.verify_manifest(root, manifest))

    def test_manifest_detects_absent_file(self):
        root, manifest = self.make_tree()
        os.remove(os.path.join(root, "a.txt"))
        write(root, "extra.txt", "not in the manifest\n")
        self.assertEqual(["a.txt"], trees.verify_manifest(root, manifest))


class CopyTest(TreeTestCase):
    def test_copy_keeps_modes_and_symlinks(self):
        src = os.path.join(self.tmp, "src")
        dst = os.path.join(self.tmp, "dst")
        write(src, "run.sh", "#!/bin/sh\n", 0o755)
        write(src, "data.txt", "data\n", 0o644)
        write(src, "sub/deep.txt", "deep\n", 0o600)
        write(src, "untracked.txt", "not in the list\n")
        os.symlink("data.txt", os.path.join(src, "link"))
        os.symlink("../run.sh", os.path.join(src, "sub", "up"))
        files = ["run.sh", "data.txt", "sub/deep.txt", "link", "sub/up"]

        trees.copy_tree(src, dst, files)

        for rel in ("run.sh", "data.txt", "sub/deep.txt"):
            s, d = os.path.join(src, rel), os.path.join(dst, rel)
            self.assertFalse(os.path.islink(d), rel)
            self.assertEqual(stat.S_IMODE(os.stat(s).st_mode), stat.S_IMODE(os.stat(d).st_mode), rel)
            with open(s, "rb") as fs, open(d, "rb") as fd:
                self.assertEqual(fs.read(), fd.read(), rel)
        self.assertEqual("data.txt", os.readlink(os.path.join(dst, "link")))
        self.assertEqual("../run.sh", os.readlink(os.path.join(dst, "sub", "up")))
        self.assertFalse(os.path.lexists(os.path.join(dst, "untracked.txt")))


class MakeTest(TreeTestCase):
    def test_make_refuses_existing_target(self):
        checkout = os.path.join(self.tmp, "checkout")
        write(checkout, "main.go", "package main\n")
        trees_dir = os.path.join(self.tmp, "trees")
        write(trees_dir, "caddy/marker", "keep\n")

        with self.assertRaises(FileExistsError):
            trees.make("caddy", checkout, trees_dir)

        self.assertEqual(["marker"], os.listdir(os.path.join(trees_dir, "caddy")))
        self.assertFalse(os.path.lexists(os.path.join(trees_dir, "caddy.manifest")))

    def checkout(self, files, forced=()):
        """A git repository with no commit: the files in its index (`forced` with `git add -f`) and the gitlink
        third/sub."""
        repo = os.path.join(self.tmp, "checkout")
        for rel, text in files.items():
            write(repo, rel, text)
        git_out(repo, "init", "-q")
        git_out(repo, "add", "-A")
        if forced:
            git_out(repo, "add", "-f", *forced)
        git_out(repo, "update-index", "--add", "--cacheinfo", GITLINK)
        return repo

    def test_checkout_files_skip_gitlinks_and_the_left_out_paths(self):
        repo = self.checkout({"go/a.go": "package a\n", "docs/x.md": "x\n", ".agents/skills/s.md": "s\n",
                              ".agentsx/b.txt": "b\n"})
        # vitess leaves out the folder .agents/; the folder .agentsx/ stays. django leaves out nothing.
        self.assertEqual([".agentsx/b.txt", "docs/x.md", "go/a.go"], sorted(trees.checkout_files("vitess", repo)))
        self.assertEqual([".agents/skills/s.md", ".agentsx/b.txt", "docs/x.md", "go/a.go"],
                         sorted(trees.checkout_files("django", repo)))

    def test_make_commits_a_tracked_file_that_gitignore_names(self):
        repo = self.checkout({".gitignore": "*.log\n", "a.py": "a = 1\n", "keep.log": "keep\n"}, forced=["keep.log"])
        trees_dir = os.path.join(self.tmp, "trees")

        tree = trees.make("django", repo, trees_dir)  # django: no preparation

        expected = [".gitignore", "a.py", "keep.log"]
        self.assertEqual(expected, sorted(git_out(tree, "ls-files").split()))
        with open(tree + ".manifest", encoding="utf-8") as f:
            self.assertEqual(expected, sorted(line.rstrip("\n").split("  ", 1)[1] for line in f))
        self.assertEqual("", git_out(tree, "status", "--porcelain"))

    def test_the_cli_make_needs_the_checkout_at_its_pin(self):
        wt = os.path.join(self.tmp, "wt")
        real, trees_dir = os.path.join(wt, "live-test", "real-products"), os.path.join(self.tmp, "trees")
        os.makedirs(real)  # as in a worktree: no checkout of vitess
        err = io.StringIO()
        with mock.patch.object(trees, "WT", wt), mock.patch.object(trees, "REAL_PRODUCTS", real), \
                mock.patch.object(trees, "TREES", trees_dir), contextlib.redirect_stderr(err):
            code = trees.main(["make", "vitess"])
        self.assertEqual(1, code)
        self.assertIn("live-test/real-products/vitess: missing", err.getvalue())
        self.assertFalse(os.path.exists(os.path.join(trees_dir, "vitess")))

    def test_the_cli_make_refuses_an_unknown_name_before_the_pin_check(self):
        err = io.StringIO()
        with mock.patch.object(trees, "pinned_checkout", side_effect=AssertionError("the pin check ran")), \
                mock.patch.object(trees, "TREES", os.path.join(self.tmp, "trees")), contextlib.redirect_stderr(err):
            code = trees.main(["make", "vitesse"])
        self.assertEqual(1, code)
        self.assertIn(f"trees: unknown product 'vitesse'; known: {', '.join(sorted(trees.PRODUCTS))}",
                      err.getvalue())

    def test_make_and_slot_of_the_wide_set_run_no_bootstrap_and_only_prepare_runs_it(self):
        repo = self.checkout({"go/a.go": "package a\n"})
        trees_dir, root = os.path.join(self.tmp, "trees"), os.path.join(self.tmp, "ws")
        slots_file = os.path.join(trees_dir, "slots.json")
        real_run, ran = subprocess.run, []

        def run(cmd, *args, **kwargs):  # git runs; each other command is recorded and does not run
            if cmd[0] == "git":
                return real_run(cmd, *args, **kwargs)
            ran.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, b"", b"")

        def excluded(folder):
            with open(os.path.join(folder, ".git", "info", "exclude"), encoding="utf-8") as f:
                return [line for line in f.read().splitlines() if line and not line.startswith("#")]
        for product in WIDE:
            ran.clear()
            with self.subTest(product=product), mock.patch.object(trees.subprocess, "run", run):
                tree = trees.make(product, repo, trees_dir)
                path = trees.make_slot(product, trees_dir, root, slots_file)["path"]
                self.assertEqual(([], [], []), (ran, excluded(tree), excluded(path)), "make and slot")
                self.assertEqual(path, trees.prepare_slot(product, slots_file))
                self.assertEqual([["bash", os.path.join(trees.SETUP, product, "bootstrap.sh"), path]], ran)
                self.assertEqual(trees.BOOTSTRAPS[product][1], excluded(path))


def git_out(repo, *args):
    return subprocess.run(["git", "-C", repo, *args], check=True, capture_output=True, text=True).stdout


def fake_prepare(tree):
    # As a preparation: a file that the exclude lines must hide from `git status`.
    write(tree, ".idea/modules.xml", "<project />\n")


class SlotIdTest(unittest.TestCase):
    def test_slot_id_is_stable_and_4_hex(self):
        ids = {}
        for tree in TREE_NAMES:
            sid = trees.slot_id(tree)
            self.assertRegex(sid, r"\A[0-9a-f]{4}\Z", tree)
            self.assertEqual(sid, trees.slot_id(tree), tree)
            self.assertEqual(hashlib.sha256(("slot:" + tree).encode("utf-8")).hexdigest()[:4], sid, tree)
            ids[tree] = sid
        self.assertEqual(len(TREE_NAMES), len(set(ids.values())), ids)
        # A pinned value: the id of a tree must not change with the code.
        self.assertEqual("3e9c", trees.slot_id("caddy-plant-2"))
        self.assertEqual("370f", trees.slot_id("spring-framework"))

    def test_slot_path_has_product_leaf_and_no_tree_name(self):
        self.assertEqual(settings.slots_root(), trees.SLOTS_ROOT)
        self.assertEqual(os.path.join(settings.data_root(), "trees", "slots.json"), trees.SLOTS_FILE)
        self.assertEqual(os.path.join(trees.SLOTS_ROOT, "3e9c", "caddy"), trees.slot_path("caddy-plant-2"))
        for tree in TREE_NAMES:
            product = re.sub(r"-plant-[0-9]+\Z", "", tree)
            self.assertEqual(product, trees.product_of(tree), tree)
            path = trees.slot_path(tree, root="/srv/ws")
            self.assertEqual(os.path.join("/srv/ws", trees.slot_id(tree), product), path)
            for word in ("plant", "bench", "idesense"):
                self.assertNotIn(word, path, tree)
        self.assertEqual("/r/3e9c/caddy", trees.slot_path("caddy-plant-2", root="/r"))
        for bad in ("", "other", "caddy-plant", "caddy-2", "caddy-plant-x", "caddy/plant-1", "../caddy"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                trees.product_of(bad)

    def test_product_of_takes_the_names_of_the_table(self):
        for tree, product in (("spring-framework", "spring-framework"), ("jitsi-videobridge", "jitsi-videobridge"),
                              ("caddy-plant-3", "caddy"), ("ruff", "ruff")):
            self.assertEqual(product, trees.product_of(tree))
        self.assertEqual("/r/370f/spring-framework", trees.slot_path("spring-framework", root="/r"))
        for bad in ("vitess-plant-1", "caddy-plant-4", "caddy-plant-0", "spring", "framework", "Spring-framework"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                trees.product_of(bad)


class SlotTest(TreeTestCase):
    """The products get a fake preparation: no `go` or `uv` call."""

    def setUp(self):
        super().setUp()
        self.trees_dir = os.path.join(self.tmp, "trees")
        self.root = os.path.join(self.tmp, "ws")
        self.slots_file = os.path.join(self.trees_dir, "slots.json")
        fake = {"caddy": (fake_prepare, ["/.idea/"]), "beets": (fake_prepare, ["/.idea/", "/.venv/"])}
        patcher = mock.patch.dict(trees.PRODUCTS, fake)
        patcher.start()
        self.addCleanup(patcher.stop)

    def master(self, name, files):
        """A master tree with its manifest, and files that are not in the manifest (as .idea, .venv, .git)."""
        tree = os.path.join(self.trees_dir, name)
        for rel, text in files.items():
            write(tree, rel, text)
        write(tree, ".idea/workspace.xml", "<master />\n")
        write(tree, ".venv/bin/python", "#!/bin/sh\n", 0o755)
        write(tree, ".git/marker", "master\n")
        write(tree, "untracked.txt", "not in the manifest\n")
        trees.write_manifest(tree, list(files), tree + ".manifest")
        return tree

    def slot(self, name):
        return trees.make_slot(name, self.trees_dir, self.root, self.slots_file)

    def main(self, *argv):
        with mock.patch.object(trees, "TREES", self.trees_dir), \
                mock.patch.object(trees, "SLOTS_ROOT", self.root), \
                mock.patch.object(trees, "SLOTS_FILE", self.slots_file):
            return trees.main(list(argv))

    def test_slot_copies_manifest_files_and_verifies(self):
        files = {"main.go": "package main\n", "sub/a.go": "package sub\n", "sub/b.txt": "b\n"}
        master = self.master("caddy-plant-2", files)
        self.assertEqual({}, trees.load_slots(self.slots_file))

        self.assertEqual(0, self.main("slot", "caddy-plant-2"))

        sid = trees.slot_id("caddy-plant-2")
        path = os.path.join(self.root, sid, "caddy")
        entry = {"slot": sid, "path": path, "product": "caddy"}
        self.assertEqual({"caddy-plant-2": entry}, trees.load_slots(self.slots_file))
        # The manifest files, the own .git and the .idea of the preparation; nothing else of the master.
        self.assertEqual([sid], os.listdir(self.root))
        self.assertEqual([".git", ".idea", "main.go", "sub"], sorted(os.listdir(path)))
        self.assertEqual(["modules.xml"], os.listdir(os.path.join(path, ".idea")))
        self.assertFalse(os.path.lexists(os.path.join(path, ".git", "marker")))
        self.assertEqual([], trees.verify_manifest(path, master + ".manifest"))
        self.assertEqual(sorted(files), git_out(path, "ls-files").split())
        self.assertEqual("", git_out(path, "status", "--porcelain"))

        # A second slot adds its entry; the atomic write leaves no other file.
        self.master("beets", {"beets/__init__.py": "\n"})
        entry2 = self.slot("beets")
        self.assertEqual({"slot": trees.slot_id("beets"), "product": "beets",
                          "path": os.path.join(self.root, trees.slot_id("beets"), "beets")}, entry2)
        with open(self.slots_file, encoding="utf-8") as f:
            self.assertEqual({"caddy-plant-2": entry, "beets": entry2}, json.load(f))
        self.assertEqual(sorted(["beets", "beets.manifest", "caddy-plant-2", "caddy-plant-2.manifest", "slots.json"]),
                         sorted(os.listdir(self.trees_dir)))

        # A master file that differs from the master manifest: the check of the slot fails, no entry.
        drift = self.master("caddy-plant-1", {"main.go": "package main\n"})
        write(drift, "main.go", "package main // changed\n")
        self.assertEqual(1, self.main("slot", "caddy-plant-1"))
        self.assertNotIn("caddy-plant-1", trees.load_slots(self.slots_file))

    def test_slot_refuses_existing_path(self):
        self.master("caddy", {"main.go": "package main\n"})
        path = trees.slot_path("caddy", self.root)
        write(path, "marker", "keep\n")
        self.assertEqual(2, self.main("slot", "caddy"))
        self.assertEqual(["marker"], os.listdir(path))
        self.assertFalse(os.path.lexists(self.slots_file))

        # The slot folder exists, with another product in it.
        shutil.rmtree(os.path.dirname(path))
        write(os.path.join(os.path.dirname(path), "beets"), "marker", "keep\n")
        self.assertEqual(2, self.main("slot", "caddy"))
        self.assertFalse(os.path.lexists(path))
        shutil.rmtree(os.path.dirname(path))

        # The slot id of the tree is the slot id of another tree in slots.json.
        other = {"other": {"slot": trees.slot_id("caddy"), "path": "/x/y/caddy", "product": "caddy"}}
        write(self.trees_dir, "slots.json", json.dumps(other))
        self.assertEqual(2, self.main("slot", "caddy"))
        self.assertFalse(os.path.lexists(os.path.dirname(path)))
        self.assertEqual(other, trees.load_slots(self.slots_file))

    def test_slot_commit_author_is_dev(self):
        self.master("beets-plant-1", {"beets/__init__.py": "\n", "test/t.py": "\n"})
        entry = self.slot("beets-plant-1")
        self.assertEqual("dev <dev@localhost>|dev <dev@localhost>|Initial commit\n",
                         git_out(entry["path"], "log", "--format=%an <%ae>|%cn <%ce>|%s"))
        self.assertEqual("", git_out(entry["path"], "status", "--porcelain"))
        # `make` keeps its author: commit_and_prepare with no author.
        other = os.path.join(self.tmp, "other")
        write(other, "a.txt", "a\n")
        trees.commit_and_prepare(other, ["a.txt"], None)
        self.assertEqual("bench <bench@localhost>|bench <bench@localhost>|Initial commit\n",
                         git_out(other, "log", "--format=%an <%ae>|%cn <%ce>|%s"))

    def test_prepare_a_second_time_adds_no_exclude_line_and_an_untracked_file_stops_it(self):
        self.master("caddy", {"main.go": "package main\n"})
        path = self.slot("caddy")["path"]
        cache = lambda tree: write(tree, ".cache/c", "c\n")
        with mock.patch.dict(trees.PRODUCTS, {"caddy": (cache, ["/.idea/", "/.cache/"])}):
            self.assertEqual(0, self.main("prepare", "caddy"))
            self.assertEqual(0, self.main("prepare", "caddy"))
        with open(os.path.join(path, ".git", "info", "exclude"), encoding="utf-8") as f:
            lines = [line for line in f.read().splitlines() if line and not line.startswith("#")]
        self.assertEqual(["/.idea/", "/.cache/"], lines)
        self.assertEqual("", git_out(path, "status", "--porcelain"))
        stray = lambda tree: write(tree, "stray.txt", "x\n")
        err = io.StringIO()
        with mock.patch.dict(trees.PRODUCTS, {"caddy": (stray, ["/.idea/"])}), contextlib.redirect_stderr(err):
            self.assertEqual(1, self.main("prepare", "caddy"))
        self.assertIn("stray.txt", err.getvalue())

    def test_prepare_refuses_a_tree_with_no_slot(self):
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            self.assertEqual(1, self.main("prepare", "vitess"))
        self.assertIn("no slot for the tree 'vitess'", err.getvalue())

    def test_prepare_refuses_a_slot_whose_folder_is_absent(self):
        absent = os.path.join(self.root, "0000", "caddy")
        write(self.trees_dir, "slots.json", json.dumps({"caddy": {"slot": "0000", "path": absent, "product": "caddy"}}))
        with self.assertRaises(ValueError) as e:
            trees.prepare_slot("caddy", self.slots_file)
        self.assertEqual(f"the slot folder {absent} of {self.slots_file} does not exist", str(e.exception))
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            self.assertEqual(1, self.main("prepare", "caddy"))
        self.assertIn(f"trees: the slot folder {absent} of {self.slots_file} does not exist", err.getvalue())
        self.assertFalse(os.path.lexists(absent))

    def test_prepare_refuses_a_slot_folder_that_is_not_the_top_of_a_work_tree(self):
        outer = os.path.join(self.root, "outer")
        bare, inner = os.path.join(self.root, "0000", "vitess"), os.path.join(outer, "caddy")
        write(bare, "main.go", "package main\n")
        write(inner, "main.go", "package main\n")
        git_out(outer, "init", "-q")
        write(self.trees_dir, "slots.json", json.dumps({"vitess": {"slot": "0000", "path": bare, "product": "vitess"},
                                                        "caddy": {"slot": "0001", "path": inner, "product": "caddy"}}))
        real_run = trees.subprocess.run
        for tree, folder in (("vitess", bare), ("caddy", inner)):
            with self.subTest(tree):
                err = io.StringIO()
                with mock.patch.object(trees.subprocess, "run", wraps=real_run) as run, \
                        contextlib.redirect_stderr(err):  # the git call still runs
                    self.assertEqual(1, self.main("prepare", tree))
                self.assertIn(f"trees: {folder}: not the top of a git work tree", err.getvalue())
                self.assertEqual(["main.go"], os.listdir(folder), "the check comes before a write")
                self.assertEqual([], [c for c in run.call_args_list if c.args[0][0] == "bash"])

    def test_each_product_of_the_wide_set_prepares_with_its_bootstrap(self):
        self.assertEqual((["caddy", "beets"], WIDE), (list(trees.PREPARATIONS), list(trees.BOOTSTRAPS)))
        for product in WIDE:
            with self.subTest(product=product):
                prepare, exclude = trees.BOOTSTRAPS[product]
                with mock.patch.object(trees, "_work_tree_top", lambda tree: tree), \
                        mock.patch.object(trees.subprocess, "run") as run:  # the folder does not exist
                    prepare("/x/ws/0000/" + product)
                run.assert_called_once_with(
                    ["bash", os.path.join(trees.REAL_PRODUCTS, "_setup", product, "bootstrap.sh"),
                     "/x/ws/0000/" + product], check=True)
                self.assertEqual(["/.idea/", "/.venv/"] if product == "django" else ["/.idea/"], exclude)

    def test_a_bootstrap_refuses_a_folder_that_is_not_the_top_of_a_work_tree(self):
        outer = os.path.join(self.tmp, "outer")
        inner = os.path.join(outer, "sub")
        bare = os.path.join(self.tmp, "bare")
        os.makedirs(inner)
        os.makedirs(bare)
        git_out(outer, "init", "-q")
        real_run = trees.subprocess.run
        for name, folder in (("no .git", bare), ("a folder of another work tree", inner)):
            with self.subTest(name):
                with mock.patch.object(trees.subprocess, "run", wraps=real_run) as run:  # the git call still runs
                    with self.assertRaises(ValueError) as e:
                        trees.BOOTSTRAPS["vitess"][0](folder)
                self.assertIn(f"{folder}: not the top of a git work tree; the bootstrap of vitess needs one",
                              str(e.exception))
                self.assertEqual([], [c for c in run.call_args_list if c.args[0][0] == "bash"])
        top = os.path.join(self.tmp, "top")
        os.makedirs(top)
        git_out(top, "init", "-q")
        self.assertEqual(os.path.realpath(top), os.path.realpath(trees._work_tree_top(top)))

    def test_each_bootstrap_of_the_wide_set_takes_the_product_folder_as_its_first_argument(self):
        for product in WIDE:
            with open(os.path.join(trees.REAL_PRODUCTS, "_setup", product, "bootstrap.sh"), encoding="utf-8") as f:
                lines = f.read().splitlines()
            self.assertEqual(f'product=$(cd "${{1:-$here/../../{product}}}" && pwd)', lines[4], product)


class DigestTest(TreeTestCase):
    def test_manifest_digest_is_sha256_of_the_bytes(self):
        data = "0123  a.txt\n".encode("utf-8") + bytes(range(256)) + "1234  sub/م.txt\n".encode("utf-8")
        path = os.path.join(self.tmp, "tree.manifest")
        with open(path, "wb") as f:
            f.write(data)
        self.assertEqual(hashlib.sha256(data).hexdigest(), trees.manifest_digest(path))

    def digests(self, trees_dir, recipes):
        recipes_file = os.path.join(self.tmp, "trees.json")
        with open(recipes_file, "w", encoding="utf-8") as f:
            json.dump(recipes, f)
        out = io.StringIO()
        with mock.patch.object(trees, "TREES", trees_dir), \
                mock.patch.object(trees, "RECIPES_FILE", recipes_file), contextlib.redirect_stdout(out):
            code = trees.main(["digests"])
        return code, out.getvalue()

    def test_digests_reports_ok_different_and_absent(self):
        # A temp data root with three trees: a manifest with the tracked digest, one with another, none.
        trees_dir = os.path.join(self.tmp, "trees")
        write(trees_dir, "caddy.manifest", "0123  main.go\n")
        write(trees_dir, "caddy-plant-1.manifest", "4567  main.go\n")
        plant = {"lang": "go", "names": ["A", "B", "C", "D"], "shared": "E"}
        recipes = {
            "caddy": {"product": "caddy", "manifest_sha256": hashlib.sha256(b"0123  main.go\n").hexdigest(),
                      "plant": None},
            "caddy-plant-1": {"product": "caddy", "manifest_sha256": "0" * 64, "plant": plant},
            "beets": {"product": "beets", "manifest_sha256": "1" * 64, "plant": None},
        }

        self.assertEqual((1, "caddy: ok\ncaddy-plant-1: different\nbeets: absent\n"),
                         self.digests(trees_dir, recipes))

        # An absent tree is no error: a machine can have no trees yet.
        del recipes["caddy-plant-1"]
        self.assertEqual((0, "caddy: ok\nbeets: absent\n"), self.digests(trees_dir, recipes))


class RecipeFileTest(unittest.TestCase):
    """The tracked keygen/trees.json itself."""

    def test_tracked_recipes(self):
        with open(trees.RECIPES_FILE, encoding="utf-8") as f:
            recipes = json.load(f)
        self.assertEqual(sorted(TREE_NAMES), sorted(recipes))
        for tree, recipe in recipes.items():
            with self.subTest(tree=tree):
                self.assertEqual(["manifest_sha256", "plant", "product"], sorted(recipe))
                self.assertIn(recipe["product"], trees.PRODUCTS)
                self.assertEqual(trees.product_of(tree), recipe["product"])
                self.assertRegex(recipe["manifest_sha256"], r"\A[0-9a-f]{64}\Z")
                plant = recipe["plant"]
                if "-plant-" not in tree:
                    self.assertIsNone(plant)
                    continue
                self.assertEqual(["lang", "names", "shared"], sorted(plant))
                self.assertIn(plant["lang"], ("go", "python"))
                self.assertEqual(4, len(plant["names"]))
                self.assertEqual(4, len(set(plant["names"])))
                self.assertNotIn(plant["shared"], plant["names"])


if __name__ == "__main__":
    unittest.main()
