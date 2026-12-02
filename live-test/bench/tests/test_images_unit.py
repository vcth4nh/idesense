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
import types
import unittest
from unittest import mock

from bench import images as image
from bench import qfiles
from common import benchproducts, manifest, trees

HERE = os.path.dirname(os.path.abspath(__file__))
ENTRY = os.path.join(HERE, "..", "image", "entry.sh")
RULE_GOLAND = ("IMPORTANT: When applicable, prefer using goland-idesense MCP tools for code navigation "
               "and refactoring.\n")
# The stand-in for `claude`: it writes its folder, its arguments and the names of its environment.
FAKE_CLAUDE = """#!/usr/bin/env python3
import json, os, sys
with open(os.environ["FAKE_CLAUDE_LOG"], "w", encoding="utf-8") as f:
    json.dump({"cwd": os.getcwd(), "argv": sys.argv[1:], "env": sorted(os.environ)}, f)
"""
SLOTS = ("a1b2", "c3d4", "e5f6")


def write(root, rel, text, mode=0o644):
    path = os.path.join(root, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    os.chmod(path, mode)


def files_below(root):
    found = []
    for dirpath, _, names in os.walk(root):
        for name in names:
            found.append(os.path.relpath(os.path.join(dirpath, name), root))
    return sorted(found)


def git(repo, *args):
    return subprocess.run(["git", "-C", repo, *args], check=True, capture_output=True, text=True).stdout


def main_with_output(argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = image.main(argv)
    return code, out.getvalue(), err.getvalue()


def main_with_stderr(argv):
    code, _, err = main_with_output(argv)
    return code, err


class TmpTestCase(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = tmp.name


class ContextTest(TmpTestCase):
    def test_context_leaves_out_instruction_files(self):
        tree = os.path.join(self.tmp, "tree")
        left_out = ["CLAUDE.md", "docs/AGENTS.md", "GEMINI.md", "pkg/sub/CLAUDE.md", ".claude/x",
                    ".claude/skills/s/SKILL.md", ".idea/y", ".venv/z", ".cursor/rules/r.mdc", ".cursorrules",
                    ".github/copilot-instructions.md", "sub/.claude/settings.json"]
        kept = ["main.go", "docs/guide.md", ".github/workflows/ci.yml", ".gitignore"]
        for rel in left_out + kept:
            write(tree, rel, f"text of {rel}\n")
        manifest = os.path.join(self.tmp, "tree.manifest")
        trees.write_manifest(tree, left_out + kept, manifest)
        dst = os.path.join(self.tmp, "ctx", "tree")

        copied = image.copy_context_tree(tree, manifest, dst)

        self.assertEqual(sorted(kept), sorted(copied))
        self.assertEqual(sorted(kept), files_below(dst))
        for rel in left_out:
            self.assertTrue(image.left_out(rel), rel)
        for rel in kept:
            self.assertFalse(image.left_out(rel), rel)

    def test_context_uses_manifest_files_only(self):
        tree = os.path.join(self.tmp, "tree")
        write(tree, "a.txt", "alpha\n")
        write(tree, "run.sh", "#!/bin/sh\n", 0o755)
        write(tree, "sub/م.txt", "beta\n")
        write(tree, "extra.txt", "not in the manifest\n")
        write(tree, "build/out.bin", "made after the manifest\n")
        manifest = os.path.join(self.tmp, "tree.manifest")
        trees.write_manifest(tree, ["a.txt", "run.sh", "sub/م.txt"], manifest)
        dst = os.path.join(self.tmp, "ctx", "tree")

        copied = image.copy_context_tree(tree, manifest, dst)

        self.assertEqual(["a.txt", "run.sh", "sub/م.txt"], sorted(copied))
        self.assertEqual(["a.txt", "run.sh", "sub/م.txt"], files_below(dst))
        self.assertEqual(0o755, stat.S_IMODE(os.stat(os.path.join(dst, "run.sh")).st_mode))
        with open(os.path.join(dst, "sub/م.txt"), encoding="utf-8") as f:
            self.assertEqual("beta\n", f.read())

    def test_context_refuses_file_that_differs_from_manifest(self):
        tree = os.path.join(self.tmp, "tree")
        write(tree, "a.txt", "alpha\n")
        manifest = os.path.join(self.tmp, "tree.manifest")
        trees.write_manifest(tree, ["a.txt"], manifest)
        write(tree, "a.txt", "alpha, changed\n")

        with self.assertRaises(RuntimeError):
            image.copy_context_tree(tree, manifest, os.path.join(self.tmp, "ctx", "tree"))

    def test_context_puts_each_tree_at_its_slot_path(self):
        masters = os.path.join(self.tmp, "masters")
        slots = {}
        for n, tree in enumerate(image.tree_names("caddy")):
            write(masters, f"{tree}/main.go", f"package main // {tree}\n")
            write(masters, f"{tree}/AGENTS.md", "instructions\n")
            trees.write_manifest(os.path.join(masters, tree), ["main.go", "AGENTS.md"],
                                 os.path.join(masters, tree + ".manifest"))
            slots[tree] = {"slot": f"{n}0aa", "path": f"{trees.SLOTS_ROOT}/{n}0aa/caddy", "product": "caddy"}
        ctx = os.path.join(self.tmp, "ctx")

        image.make_context("caddy", ctx, masters, slots)

        self.assertEqual(["00aa", "10aa", "20aa", "30aa"], sorted(os.listdir(os.path.join(ctx, "ws"))))
        for n, tree in enumerate(image.tree_names("caddy")):
            self.assertEqual(["main.go"], files_below(os.path.join(ctx, "ws", f"{n}0aa", "caddy")), tree)
        self.assertEqual(["Dockerfile", "aids", "entry.sh", "setup", "ws"], sorted(os.listdir(ctx)))
        self.assertEqual(["warm.sh"], os.listdir(os.path.join(ctx, "setup")))
        self.assertEqual({tree: {"slot": e["slot"], "path": e["path"]} for tree, e in slots.items()},
                         image.image_slots("caddy", slots))

    def test_context_copies_the_setup_files_of_the_recipe(self):
        setup = os.path.join(self.tmp, "setup")
        write(setup, "django/constraints.txt", "a==1\n")
        write(setup, "django/bootstrap.sh", "#!/bin/sh\n", 0o755)
        masters = os.path.join(self.tmp, "masters")
        write(masters, "django/main.py", "print('django')\n")
        trees.write_manifest(os.path.join(masters, "django"), ["main.py"], os.path.join(masters, "django.manifest"))
        slots = {"django": {"slot": "7e2b", "path": f"{trees.SLOTS_ROOT}/7e2b/django", "product": "django"}}
        ctx, ctx2 = os.path.join(self.tmp, "ctx"), os.path.join(self.tmp, "ctx2")

        def django(names):
            return {"django": dict(benchproducts.PRODUCTS["django"],
                                   image={"versions": {}, "check": "true", "setup": names})}

        with mock.patch.object(image, "SETUP_SRC", setup):
            with mock.patch.dict(benchproducts.PRODUCTS, django(["constraints.txt"])):
                image.make_context("django", ctx, masters, slots)
            self.assertEqual(["constraints.txt", "warm.sh"], sorted(os.listdir(os.path.join(ctx, "setup"))))
            with open(os.path.join(ctx, "setup", "constraints.txt"), encoding="utf-8") as f:
                self.assertEqual("a==1\n", f.read())

            text = ("bench/products.json: the setup file live-test/real-products/_setup/django/absent.txt of the "
                    "product django is absent")
            with mock.patch.dict(benchproducts.PRODUCTS, django(["absent.txt"])):
                with self.assertRaisesRegex(image.RecipeError, "^" + re.escape(text) + "$"):
                    image.make_context("django", ctx2, masters, slots)
                self.assertFalse(os.path.lexists(ctx2), "no write before the check of the setup files")

                # `build` prints one line and exits 2, with no docker call.
                calls = []
                with mock.patch.object(image, "CTX_ROOT", os.path.join(self.tmp, "ctx-root")), \
                        mock.patch.object(image, "image_slots", lambda product: slots), \
                        mock.patch.object(image.subprocess, "run", lambda cmd, **kw: calls.append(cmd)):
                    self.assertEqual((2, text + "\n"), main_with_stderr(["build", "django"]))
                self.assertEqual([], calls)

    def test_the_context_of_a_product_holds_no_warm_script_and_no_setup_file_of_another_product(self):
        def read(path):
            with open(path, "rb") as f:
                return f.read()

        recipes = [p for p, e in benchproducts.PRODUCTS.items() if e["image"] is not None]
        for product in recipes:
            with self.subTest(product):
                masters, slots = os.path.join(self.tmp, product, "masters"), {}
                for n, tree in enumerate(image.tree_names(product)):
                    write(masters, f"{tree}/main.txt", f"text of {tree}\n")
                    trees.write_manifest(os.path.join(masters, tree), ["main.txt"],
                                         os.path.join(masters, tree + ".manifest"))
                    slots[tree] = {"slot": f"{n}0aa", "path": f"{trees.SLOTS_ROOT}/{n}0aa/{product}",
                                   "product": product}
                ctx = os.path.join(self.tmp, product, "ctx")

                image.make_context(product, ctx, masters, slots)

                names = benchproducts.PRODUCTS[product]["image"]["setup"]
                self.assertEqual(sorted(names + ["warm.sh"]), sorted(os.listdir(os.path.join(ctx, "setup"))))
                self.assertEqual(read(os.path.join(image.WARM_SRC, product + ".sh")),
                                 read(os.path.join(ctx, "setup", "warm.sh")))
                others = {read(os.path.join(image.WARM_SRC, p + ".sh")) for p in recipes if p != product}
                others |= {read(os.path.join(image.SETUP_SRC, p, name)) for p in recipes if p != product
                           for name in benchproducts.PRODUCTS[p]["image"]["setup"]}
                self.assertEqual([], [rel for rel in files_below(ctx) if read(os.path.join(ctx, rel)) in others])

    def test_context_holds_no_tracked_question_and_no_tracked_key(self):
        key_files = set(os.listdir(qfiles.KEYS))
        self.assertTrue(key_files, "the tracked keys exist")
        for product in [p for p, e in benchproducts.PRODUCTS.items() if e["image"] is not None]:
            masters, slots = os.path.join(self.tmp, product, "masters"), {}
            for n, tree in enumerate(image.tree_names(product)):
                write(masters, f"{tree}/main.go", f"package main // {tree}\n")
                trees.write_manifest(os.path.join(masters, tree), ["main.go"],
                                     os.path.join(masters, tree + ".manifest"))
                slots[tree] = {"slot": f"{n}0aa", "path": f"{trees.SLOTS_ROOT}/{n}0aa/{product}", "product": product}
            ctx = os.path.join(self.tmp, product, "ctx")
            image.make_context(product, ctx, masters, slots)
            paths = [os.path.relpath(os.path.join(d, name), ctx)
                     for d, dirs, files in os.walk(ctx) for name in dirs + files]
            self.assertTrue(paths, product)
            self.assertEqual([], [rel for rel in paths if "bench/keys" in rel or "bench/questions" in rel
                                  or os.path.basename(rel) in key_files], product)

    def test_a_product_with_no_server_gets_no_rule(self):
        dst, dst2 = os.path.join(self.tmp, "aids"), os.path.join(self.tmp, "aids2")
        image.write_aids(dst, None)
        self.assertEqual(["skill"], sorted(os.listdir(dst)))
        image.write_aids(dst2, "goland-idesense")
        with open(os.path.join(dst2, "rule.txt"), encoding="utf-8") as f:
            self.assertEqual(RULE_GOLAND, f.read())

        masters = os.path.join(self.tmp, "masters")
        write(masters, "vitess/main.go", "package main\n")
        trees.write_manifest(os.path.join(masters, "vitess"), ["main.go"], os.path.join(masters, "vitess.manifest"))
        slots = {"vitess": {"slot": "6d51", "path": f"{trees.SLOTS_ROOT}/6d51/vitess", "product": "vitess"}}
        ctx = os.path.join(self.tmp, "ctx")

        image.make_context("vitess", ctx, masters, slots)

        self.assertEqual(["6d51"], os.listdir(os.path.join(ctx, "ws")))
        self.assertEqual(["main.go"], files_below(os.path.join(ctx, "ws", "6d51", "vitess")))
        self.assertEqual(["rule.txt", "skill"], sorted(os.listdir(os.path.join(ctx, "aids"))))
        with open(os.path.join(ctx, "aids", "rule.txt"), encoding="utf-8") as f:
            self.assertEqual(RULE_GOLAND, f.read())

    def test_image_files_are_the_checkout_files_minus_the_left_out_files(self):
        repo = os.path.join(self.tmp, "checkout")
        for rel in ("main.go", "CLAUDE.md", ".claude/settings.json", ".agents/s.md", "docs/a.md", ".idea/x.xml"):
            write(repo, rel, f"text of {rel}\n")
        git(repo, "init", "-q")
        git(repo, "add", "-A", "-f")
        # django leaves out no path of its own; vitess leaves out the folder .agents/.
        self.assertEqual([".agents/s.md", "docs/a.md", "main.go"], sorted(image.image_files("django", repo)))
        self.assertEqual(["docs/a.md", "main.go"], sorted(image.image_files("vitess", repo)))
        with mock.patch.object(trees, "pinned_checkout", lambda product: repo):
            self.assertEqual((0, "docs/a.md\nmain.go\n", ""), main_with_output(["files", "vitess"]))

        wt = os.path.join(self.tmp, "wt")
        real = os.path.join(wt, "live-test", "real-products")
        os.makedirs(real)  # as in a worktree: no checkout of vitess
        with mock.patch.object(trees, "WT", wt), mock.patch.object(trees, "REAL_PRODUCTS", real):
            with self.assertRaisesRegex(ValueError, "live-test/real-products/vitess: missing"):
                image.image_files("vitess")
            code, out, err = main_with_output(["files", "vitess"])
        self.assertEqual((2, ""), (code, out))
        self.assertTrue(err.startswith("images: live-test/real-products/vitess: missing;"), err)


def dockerfile_code():
    with open(os.path.join(image.IMAGE_SRC, "Dockerfile"), encoding="utf-8") as f:
        return [line for line in f.read().splitlines() if not line.startswith("#")]


def stage_text(product):
    """The tools stage of the product: from its `FROM` line to the line before the next `FROM` line."""
    code = dockerfile_code()
    start = next(i for i, line in enumerate(code) if line.startswith("FROM ") and line.endswith(f" AS {product}-tools"))
    end = next(i for i in range(start + 1, len(code)) if code[i].startswith("FROM "))
    return "\n".join(code[start:end])


def warm_text(product):
    """The code of the warm script of the product (image/warm/<product>.sh), with no comment line."""
    with open(os.path.join(image.WARM_SRC, product + ".sh"), encoding="utf-8") as f:
        return "\n".join(line for line in f.read().splitlines() if not line.startswith("#"))


def warm_step():
    """The lines of the warm step of the Dockerfile: from its `RUN --mount=` line to the end of its heredoc."""
    code = dockerfile_code()
    at = code.index("RUN --mount=type=bind,source=setup,target=/tmp/setup <<'EOF'")
    return code[at:code.index("EOF", at)]


# The warm step removes each file that the warm script of a tree left in /tmp. The step runs as `ubuntu`, and the
# files of the base stage in /tmp belong to root.
TMP_REMOVAL = "  find /tmp -mindepth 1 -maxdepth 1 -user ubuntu -exec rm -rf {} +"


class BuildTest(unittest.TestCase):
    def build_command(self):
        calls = []

        def run(cmd, **kwargs):
            calls.append(cmd)
            raise RuntimeError("the test stops after the build command")

        with mock.patch.object(trees, "SLOTS_ROOT", "/srv/ws"), \
                mock.patch.object(image, "image_slots", lambda product: {}), \
                mock.patch.object(image, "make_context", lambda product, slots: "/ctx"), \
                mock.patch.object(image.subprocess, "run", run):
            with self.assertRaisesRegex(RuntimeError, "the test stops"):
                image.build("caddy")
        self.assertEqual(1, len(calls))
        return calls[0]

    def test_build_gives_the_slots_root_and_the_pins_of_the_manifest_to_the_image(self):
        pins = manifest.load()
        tools = pins["image"]
        args = ["PRODUCT=caddy", "SLOTS_ROOT=/srv/ws", f"BASE_IMAGE={tools['base']}",
                f"NODE_VERSION={tools['node']['version']}", f"NODE_SHA256={tools['node']['sha256']}",
                f"CLAUDE_CODE_VERSION={pins['agent']['version']}",
                f"GO_VERSION={tools['go']['version']}", f"GO_SHA256={tools['go']['sha256']}",
                f"UV_VERSION={tools['uv']['version']}", f"UV_SHA256={tools['uv']['sha256']}",
                f"JDK17_VERSION={tools['jdk17']['version']}", f"JDK17_SHA256={tools['jdk17']['sha256']}",
                f"MAVEN_VERSION={tools['maven']['version']}", f"MAVEN_SHA512={tools['maven']['sha512']}",
                f"PHP_VERSION={tools['php']['version']}", f"PHP_SHA256={tools['php']['sha256']}",
                f"COMPOSER_VERSION={tools['composer']['version']}", f"COMPOSER_SHA256={tools['composer']['sha256']}",
                f"IMAGICK_VERSION={tools['imagick']['version']}", f"IMAGICK_SHA256={tools['imagick']['sha256']}",
                f"VITESS_GO_VERSION={tools['vitess_go']['version']}", f"VITESS_GO_SHA256={tools['vitess_go']['sha256']}",
                f"RUST_VERSION={tools['rust']['version']}", f"RUSTC_SHA256={tools['rust']['rustc_sha256']}",
                f"CARGO_SHA256={tools['rust']['cargo_sha256']}", f"RUST_STD_SHA256={tools['rust']['std_sha256']}",
                f"RUST_SRC_SHA256={tools['rust']['src_sha256']}", f"RUSTFMT_SHA256={tools['rust']['rustfmt_sha256']}",
                f"CLIPPY_SHA256={tools['rust']['clippy_sha256']}",
                f"JDK25_VERSION={tools['jdk25']['version']}", f"JDK25_SHA256={tools['jdk25']['sha256']}",
                f"GRADLE_VERSION={tools['gradle']['version']}", f"GRADLE_SHA256={tools['gradle']['sha256']}",
                f"GRADLE_DIST={tools['gradle']['dist_folder']}"]
        # No provenance attestation: it holds the time of the build, so it would give a new image id at each build.
        self.assertEqual(["docker", "build", "--progress=plain", "--provenance=false"]
                         + [part for arg in args for part in ("--build-arg", arg)]
                         + ["-t", "idesense-bench-caddy:p2", "/ctx"], self.build_command())
        self.assertIn("--build-arg CLAUDE_CODE_VERSION=2.1.326", " ".join(self.build_command()))

    def test_dockerfile_has_no_version_default_and_declares_each_build_argument(self):
        code = dockerfile_code()
        args = [line.split()[1] for line in code if line.startswith("ARG ")]
        self.assertEqual(["DEBIAN_FRONTEND"], [arg.split("=", 1)[0] for arg in args if "=" in arg],
                         "no version has a default")
        command = self.build_command()
        passed = {command[i + 1].split("=", 1)[0] for i, part in enumerate(command) if part == "--build-arg"}
        self.assertEqual(set(), passed - {arg.split("=", 1)[0] for arg in args}, "each build argument has an ARG")
        self.assertEqual(set(), {arg for arg in args if "=" not in arg} - passed, "each ARG with no default is passed")
        first = next(i for i, line in enumerate(code) if line.startswith("FROM "))
        self.assertIn("ARG BASE_IMAGE", code[:first])
        self.assertEqual("FROM ${BASE_IMAGE} AS base", code[first])

    def fake_build(self, product, stdout, stderr=""):
        """image.build(product) with fake docker calls; each version container exits 0 with stdout and stderr.
        Return the record (or raise the error of build) and the (entrypoint, args) of each container. self.images is
        the folder of the image records."""
        self.images = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.images)
        containers = []

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, "sha256:feed\n" if cmd[:3] == ["docker", "image", "inspect"]
                                               else "", "")

        def run_container(name, args, env=None, entrypoint=None, *rest, **kwargs):
            containers.append((entrypoint, args))
            return subprocess.CompletedProcess([], 0, stdout, stderr)

        with mock.patch.object(image, "image_slots", lambda product: {}), \
                mock.patch.object(image, "make_context", lambda product, slots: "/ctx"), \
                mock.patch.object(image.subprocess, "run", run), \
                mock.patch.object(image, "run_container", run_container), \
                mock.patch.object(image, "IMAGES", self.images):
            return image.build(product), containers

    def test_the_image_record_takes_the_agent_version_of_the_manifest(self):
        record, containers = self.fake_build("caddy", "1.26.3\n")
        self.assertEqual((manifest.load()["agent"]["version"], "1.26.3", "sha256:feed", "goland-idesense"),
                         (record["claude_version"], record["go_version"], record["id"], record["server_name"]))
        self.assertEqual(["/bin/bash"], [entrypoint for entrypoint, _ in containers],
                         "one container for the Go version, none for the agent version")
        self.assertEqual([["-c", benchproducts.PRODUCTS["caddy"]["image"]["versions"]["go_version"]]],
                         [args for _, args in containers])
        self.assertEqual(["image", "id", "built", "claude_version", "go_version", "server_name", "trees", "slots"],
                         list(record))
        self.assertFalse(hasattr(image, "CLAUDE_CODE_VERSION"))

    def test_a_version_command_with_no_output_line_stops_the_build(self):
        # A version command is a pipeline: a tool that fails gives exit 0 and no output.
        command = benchproducts.PRODUCTS["caddy"]["image"]["versions"]["go_version"]
        for stdout in ("", " \n\t\n"):
            with self.subTest(repr(stdout)):
                with self.assertRaises(RuntimeError) as caught:
                    self.fake_build("caddy", stdout, "bash: line 1: go: command not found\n")
                text = str(caught.exception)
                for part in ("caddy", "go_version", command, "go: command not found"):
                    self.assertIn(part, text)
                self.assertEqual([], os.listdir(self.images), "no image record")

    def test_build_of_a_product_with_no_image_recipe_stops_before_the_context(self):
        def stop(*args, **kwargs):
            raise AssertionError("a call before the check of the recipe")

        text = "bench/products.json: the product vitess has no image recipe (image is null)"
        vitess = dict(benchproducts.PRODUCTS["vitess"], image=None)
        with mock.patch.dict(benchproducts.PRODUCTS, {"vitess": vitess}), \
                mock.patch.object(image.subprocess, "run", stop), mock.patch.object(image, "make_context", stop), \
                mock.patch.object(image, "build_pins", stop), mock.patch.object(image, "image_slots", stop):
            with self.assertRaisesRegex(image.RecipeError, "vitess has no image recipe"):
                image.build("vitess")
            self.assertEqual((2, text + "\n"), main_with_stderr(["build", "vitess"]))
            self.assertEqual((2, text + "\n"), main_with_stderr(["gate", "vitess"]))

    def test_each_image_recipe_has_a_tools_stage_and_a_warm_script(self):
        code = dockerfile_code()
        recipes = [product for product, entry in benchproducts.PRODUCTS.items() if entry["image"] is not None]
        for product in recipes:
            with self.subTest(product):
                self.assertTrue(any(line.startswith("FROM ") and line.endswith(f" AS {product}-tools")
                                    for line in code))
                self.assertTrue(os.path.isfile(os.path.join(image.WARM_SRC, product + ".sh")), product)
                self.assertTrue(product in image.TEST_COMMANDS or benchproducts.PRODUCTS[product]["image"]["check"])
        self.assertEqual(sorted(p + ".sh" for p in recipes), sorted(os.listdir(image.WARM_SRC)),
                         "each warm script is the script of a product with a recipe")

    def test_the_dockerfile_commits_each_file_of_a_tree(self):
        code = dockerfile_code()
        self.assertIn('  git -C "$t" add -A -f', code)
        self.assertNotIn('  git -C "$t" add -A', code)

    def git_env(self, home):
        return {**os.environ, "HOME": home, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}

    def test_the_git_step_packs_the_repository_and_leaves_no_gc_file(self):
        # For a large tree, a commit starts `git gc --auto` in the background, and the end of the RUN step stops it.
        code = dockerfile_code()
        # The git step is the first heredoc of the product stage: a tools stage can have a heredoc too.
        at = code.index("RUN <<'EOF'", code.index("FROM ${PRODUCT}-tools AS product"))
        step = "\n".join(code[at + 1:code.index("EOF", at)])
        self.assertIn('  git -C "$t" -c gc.auto=0 commit -q -m "Initial commit"', step.splitlines())
        root = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, root)
        tree = os.path.join(root, "0aaa", "demo")
        for rel in ("main.go", "sub/a.txt", "build/out.bin"):
            write(tree, rel, f"text of {rel}\n")
        write(tree, ".gitignore", "build/\n")
        env = self.git_env(root)

        subprocess.run(["sh", "-c", step], cwd=root, env=env, check=True, capture_output=True)

        r = subprocess.run(["bash", "-c", image.git_packed_script(tree)], env=env, capture_output=True, text=True)
        self.assertEqual((True, "exit 0, loose objects 0, branch ref refs/heads/master is a file, gc files none"),
                         image.git_packed_result(r.stdout, r.returncode))
        self.assertFalse(os.path.exists(os.path.join(tree, ".git", "packed-refs")))
        self.assertFalse(os.path.exists(os.path.join(tree, ".git", "info", "refs")), "no file for a dumb server")
        counts = dict(line.split(": ") for line in git(tree, "count-objects", "-v").splitlines())
        self.assertEqual(("8", "1"), (counts["in-pack"], counts["packs"]), "4 files, 3 trees and 1 commit in one pack")

    def test_the_git_packed_check_finds_the_files_of_a_stopped_gc(self):
        repo = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, repo)
        write(repo, "a.txt", "alpha\n")
        env = self.git_env(repo)
        for args in (["init", "-q"], ["add", "a.txt"], ["-c", "user.name=x", "-c", "user.email=x@x", "-c", "gc.auto=0",
                                                         "commit", "-q", "-m", "m"], ["pack-refs", "--all"]):
            subprocess.run(["git", "-C", repo, *args], env=env, check=True, capture_output=True)
        write(repo, ".git/gc.pid", "1 host\n")
        write(repo, ".git/gc.log.lock", "")

        r = subprocess.run(["bash", "-c", image.git_packed_script(repo)], env=env, capture_output=True, text=True)

        self.assertEqual((False, "exit 0, loose objects 3, branch ref refs/heads/master is no file, "
                                 "gc files ['.git/gc.pid', '.git/gc.log.lock']"),
                         image.git_packed_result(r.stdout, r.returncode))
        self.assertEqual((False, "exit 1, loose objects unknown, branch ref unknown is no file, gc files none"),
                         image.git_packed_result("", 1))

    def test_the_warm_step_mounts_the_setup_folder_and_checks_each_tree(self):
        code = dockerfile_code()
        warm = warm_step()
        self.assertEqual(1, sum(line.startswith("RUN --mount=") for line in code))
        self.assertEqual([], [line for line in code if line.startswith(("COPY", "ADD")) and "setup" in line])
        # The warm script of the product comes through the mount; then the shared checks of each tree.
        at = warm.index('  . /tmp/setup/warm.sh')
        self.assertEqual([TMP_REMOVAL, '  s="$(git -C "$t" status --porcelain)"',
                          '  if [ -n "$s" ]; then printf \'%s\\n\' "$s" >&2; exit 1; fi',
                          '  o="$(find /home/ubuntu "$t" ! -user ubuntu -print -quit)"',
                          '  if [ -n "$o" ]; then echo "not owned by ubuntu: $o" >&2; exit 1; fi', "done"],
                         warm[at + 1:])
        self.assertEqual(["set -eu"], [line for line in warm if line.startswith("set ")])

    def test_the_warm_step_names_no_product(self):
        # The text of a RUN is a part of its cache key: a text with no product keeps the key of each other product
        # when the warm script of one product changes.
        warm = "\n".join(warm_step())
        self.assertNotIn("PRODUCT", warm)
        for product in benchproducts.PRODUCTS:
            self.assertNotIn(product, warm)
        product_stage = "\n".join(dockerfile_code()).split("FROM ${PRODUCT}-tools AS product\n", 1)[1]
        self.assertNotIn("ARG PRODUCT", product_stage)

    def test_the_warm_step_removes_the_instruction_files_of_a_dependency_folder(self):
        line = next(l.strip() for l in dockerfile_code() if l.strip().startswith("remove_instruction_files() {"))
        self.assertEqual(set(image.INSTRUCTION_NAMES), set(re.findall(r"-name (\S+)", line)))
        tree = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tree)
        for rel in ("node_modules/a/CLAUDE.md", "node_modules/b/.claude/settings.json", "node_modules/c/.idea/x.xml",
                    "node_modules/d/AGENTS.md", "node_modules/d/GEMINI.md", "node_modules/e/.cursorrules",
                    "node_modules/e/.cursor/r.mdc", "node_modules/f/README.md", "lib/.idea/keep.xml", "lib/CLAUDE.md"):
            write(tree, rel, f"text of {rel}\n")
        # A link back to the tree: `find` does not follow it, so the files of lib/ stay.
        os.symlink("..", os.path.join(tree, "node_modules", "webpack"))

        subprocess.run(["sh", "-c", line + '\nremove_instruction_files "$1"', "sh", os.path.join(tree, "node_modules")],
                       check=True)

        self.assertEqual(["lib/.idea/keep.xml", "lib/CLAUDE.md", "node_modules/f/README.md"], files_below(tree))
        self.assertTrue(os.path.islink(os.path.join(tree, "node_modules", "webpack")))

    def test_the_removal_of_the_instruction_files_refuses_a_call_with_no_folder(self):
        # With no folder, `find` searches the current folder.
        line = next(l.strip() for l in dockerfile_code() if l.strip().startswith("remove_instruction_files() {"))
        tree = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tree)
        write(tree, "CLAUDE.md", "text of CLAUDE.md\n")

        r = subprocess.run(["sh", "-c", line + "\nremove_instruction_files"], cwd=tree)

        self.assertNotEqual(0, r.returncode)
        self.assertEqual(["CLAUDE.md"], files_below(tree))

    def test_the_usage_takes_the_products_of_the_table(self):
        code, err = main_with_stderr(["gate", "other"])
        self.assertEqual(2, code)
        self.assertIn("build <product> | gate <product> | files <product>", err)
        self.assertIn("spring-framework", err)

    def test_a_pin_that_is_absent_or_empty_stops_the_build_with_one_line_before_the_context(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        path = os.path.join(tmp, "manifest.json")
        tracked = manifest.load()
        cases = (("image.uv.sha256", lambda m: m["image"]["uv"].pop("sha256")),
                 ("agent.version", lambda m: m["agent"].update(version="")),
                 ("image.base", lambda m: m["image"].update(base=None)),
                 ("image.go.version", lambda m: m["image"].update(go="1.26.3")),
                 ("agent.version", lambda m: m.pop("agent")))
        for field, change in cases:
            with self.subTest(field):
                pins = json.loads(json.dumps(tracked))
                change(pins)
                with open(path, "w", encoding="utf-8") as f:
                    json.dump(pins, f)
                calls = []
                err = io.StringIO()
                with mock.patch.object(manifest, "PATH", path), \
                        mock.patch.object(image, "image_slots", lambda product: calls.append("slots") or {}), \
                        mock.patch.object(image, "make_context", lambda product, slots: calls.append("ctx")), \
                        mock.patch.object(image.subprocess, "run", lambda cmd, **kw: calls.append(cmd)), \
                        contextlib.redirect_stderr(err):
                    code = image.main(["build", "caddy"])
                self.assertEqual((2, f"live-test/manifest.json: {field} is absent or empty\n", []),
                                 (code, err.getvalue(), calls))

    def test_an_absent_or_bad_manifest_stops_the_build_with_one_line_before_the_context(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        path = os.path.join(tmp, "manifest.json")
        for what, text in (("absent", None), ("no JSON", "{not json"), ("no object", "[1]")):
            with self.subTest(what):
                if text is not None:
                    with open(path, "w", encoding="utf-8") as f:
                        f.write(text)
                calls = []
                err = io.StringIO()
                with mock.patch.object(manifest, "PATH", path), \
                        mock.patch.object(image, "image_slots", lambda product: calls.append("slots") or {}), \
                        mock.patch.object(image, "make_context", lambda product, slots: calls.append("ctx")), \
                        mock.patch.object(image.subprocess, "run", lambda cmd, **kw: calls.append(cmd)), \
                        contextlib.redirect_stderr(err):
                    code = image.main(["build", "caddy"])
                self.assertEqual((2, 1, []), (code, len(err.getvalue().splitlines()), calls), err.getvalue())
                self.assertTrue(err.getvalue().startswith("live-test/manifest.json: no manifest ("), err.getvalue())

    def test_an_empty_agent_version_fails_the_dockerfile(self):
        run = next(part for part in "\n".join(dockerfile_code()).split("\nRUN ") if "claude-code@" in part)
        self.assertTrue(run.startswith('test -n "${CLAUDE_CODE_VERSION}" \\\n && npm install -g '), run)

    def test_dockerfile_takes_the_slots_root_from_the_build_argument(self):
        code = dockerfile_code()
        self.assertEqual([], [line for line in code if "/dev/ws" in line])
        self.assertIn("ARG SLOTS_ROOT", code)
        self.assertIn("ENV BENCH_SLOTS_ROOT=${SLOTS_ROOT}", code)
        # A stage sees a global ARG only when it declares the ARG again.
        stages = "\n".join(code).split("\nFROM ")[1:]
        users = [stage for stage in stages if "${SLOTS_ROOT}" in stage]
        self.assertEqual(2, len(users))
        for stage in users:
            self.assertIn("\nARG SLOTS_ROOT\n", stage, stage.splitlines()[0])


LYCHEE_CHECK = ("composer check-platform-reqs && php -r '"
                r'$map = require "vendor/composer/autoload_classmap.php"; require "vendor/autoload.php"; $n = 0; '
                r'foreach ($map as $class => $file) { if (str_starts_with($file, getcwd() . "/app/")) { '
                r'class_exists($class) || interface_exists($class) || trait_exists($class) || enum_exists($class) '
                r'|| exit(1); $n++; } } echo "$n classes of app/ load\n"; $n > 0 || exit(1);' "'"
                " && vendor/bin/phpunit --no-coverage tests/Unit/Rules/StringRuleTest.php")
# The PHP code has no single quote; in products.json the value is this text (JSON writes "\n" as "\\n").
# One small test of each module of jitsi-videobridge: rtp, jitsi-media-transform, jvb.
JITSI_TESTS = "ByteBufferUtilsKtTest,RtpExtensionTypeTest,JvbLastNKtTest"
SPRING_TEST = ":spring-core-test:test --tests org.springframework.core.test.tools.TestCompilerTests"
# A test class of spring-core: its compile needs the test fixtures of spring-core and their dependencies.
SPRING_CORE_TEST = ":spring-core:test --tests org.springframework.util.StringUtilsTests"
SPRING_GRADLE = ("./gradlew --offline --no-daemon --no-configuration-cache --no-scan --max-workers=4 "
                 f"-Pkotlin.compiler.execution.strategy=out-of-process classes {SPRING_TEST} --rerun "
                 f"{SPRING_CORE_TEST} --rerun")
# Each module of the lock of the setup must be in the Gradle home.
SPRING_LOCK_CHECK = (
    'missing="$(while IFS=: read -r g m v; do [ -d "/home/ubuntu/.gradle/caches/modules-2/files-2.1/$g/$m/$v" ] '
    '|| echo "$g:$m:$v"; done < /tmp/setup/dependencies.lock)"\n'
    'if [ -n "$missing" ]; then echo "modules of dependencies.lock that are not in the Gradle home:" >&2; '
    'echo "$missing" >&2; exit 1; fi')
BACKSTAGE_TEST = ("CI=1 YARN_ENABLE_NETWORK=0 COREPACK_ENABLE_NETWORK=0 "
                  "yarn test packages/cli-common/src/isChildPath.test.ts")
# A test of the SQLite test databases (the addon of better-sqlite3). With CI, the test databases are also MySQL and
# PostgreSQL, and the image has no database server; with no CI, `--watchAll=false` stops the watch mode of jest.
BACKSTAGE_DB_TEST = ("YARN_ENABLE_NETWORK=0 COREPACK_ENABLE_NETWORK=0 "
                     "yarn test plugins/catalog-backend/src/database/DefaultCatalogDatabase.test.ts --watchAll=false")
BACKSTAGE_CHECK = ("echo '{\"extends\": \"./tsconfig.json\", \"include\": [\"packages/backend/src\"], "
                   "\"compilerOptions\": {\"noEmit\": true, \"emitDeclarationOnly\": false, \"incremental\": false}}' "
                   "> tsconfig.backend-check.json && "
                   "node --max-old-space-size=4096 node_modules/typescript/bin/tsc -p tsconfig.backend-check.json && "
                   f"{BACKSTAGE_TEST} && {BACKSTAGE_DB_TEST}")
# The environment of each yarn call of the warm script: husky sets no git hooks path, @scarf/scarf sends no report,
# node-gyp takes the headers of the Node of the image.
BACKSTAGE_YARN_ENV = ('yarn_env="HUSKY=0 SCARF_ANALYTICS=false npm_config_nodedir=/opt/node YARN_ENABLE_TELEMETRY=0 '
                      'YARN_ENABLE_PROGRESS_BARS=false YARN_TASK_POOL_CONCURRENCY=4"')
# Each path that find prints is one argument of the function, also a path with a space.
BACKSTAGE_REMOVAL = ('find "$t" -name .git -prune -o -type d -name node_modules -prune -print '
                     '| while IFS= read -r d; do remove_instruction_files "$d"; done')


# The checksum check of each tool archive, by stage: a check that fails stops the build.
ARCHIVE_CHECKS = {
    "base": [' && echo "${NODE_SHA256}  /tmp/node.tar.gz" | sha256sum -c - \\'],
    "caddy": [' && echo "${GO_SHA256}  /tmp/go.tar.gz" | sha256sum -c - \\'],
    "beets": [' && echo "${UV_SHA256}  /tmp/uv.tar.gz" | sha256sum -c - \\'],
    "jitsi-videobridge": [' && echo "${JDK17_SHA256}  /tmp/jdk.tar.gz" | sha256sum -c - \\',
                          ' && echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c - \\'],
    "lychee": [' && echo "${PHP_SHA256}  /tmp/php.tar.gz" | sha256sum -c - \\',
               ' && echo "${IMAGICK_SHA256}  /tmp/imagick.tgz" | sha256sum -c - \\',
               ' && echo "${COMPOSER_SHA256}  /usr/local/bin/composer" | sha256sum -c - \\'],
    "vitess": [' && echo "${VITESS_GO_SHA256}  /tmp/go.tar.gz" | sha256sum -c - \\'],
    "ruff": ['  echo "$2  /tmp/rust/$1.tar.gz" | sha256sum -c -',
             'install_component "rustc-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUSTC_SHA256}"',
             'install_component "cargo-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${CARGO_SHA256}"',
             'install_component "rust-std-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUST_STD_SHA256}"',
             'install_component "rust-src-${RUST_VERSION}" "${RUST_SRC_SHA256}"',
             'install_component "rustfmt-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUSTFMT_SHA256}"',
             'install_component "clippy-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${CLIPPY_SHA256}"'],
    "spring-framework": [' && echo "${JDK25_SHA256}  /tmp/jdk.tar.gz" | sha256sum -c - \\',
                         ' && echo "${GRADLE_SHA256}  ${dist}/gradle-${GRADLE_VERSION}-bin.zip" | sha256sum -c - \\'],
}


class RecipeTest(unittest.TestCase):
    def test_each_tool_archive_is_checked_against_its_pin(self):
        code = dockerfile_code()
        at = code.index("FROM ${BASE_IMAGE} AS base")
        base = code[at:next(i for i in range(at + 1, len(code)) if code[i].startswith("FROM "))]
        for stage, lines in ARCHIVE_CHECKS.items():
            text = base if stage == "base" else stage_text(stage).splitlines()
            for line in lines:
                self.assertIn(line, text, stage)
        # Each checksum pin has its check line.
        named = set(re.findall(r"\$\{([A-Z0-9_]+_SHA(?:256|512))\}", "\n".join(sum(ARCHIVE_CHECKS.values(), []))))
        self.assertEqual({arg for arg in image.PIN_ARGS if arg.endswith(("_SHA256", "_SHA512"))}, named)

    def test_the_caddy_and_beets_warm_scripts(self):
        # The build runs 4 jobs, as vitess; the test baseline keeps one package at a time.
        caddy = warm_text("caddy")
        self.assertIn("(cd \"$t\" && go mod download && go build -p 4 ./...)", caddy)
        self.assertIn("go test -count=1 -p 1 ./... > /tmp/warm.log 2>&1", caddy)
        self.assertEqual(image.TEST_COMMANDS["caddy"], f"{image.XDG} go test -count=1 -p 1 ./...")
        # The environment is a dependency folder in the tree, as for django.
        self.assertEqual(['(cd "$t" && UV_PYTHON_DOWNLOADS=never uv sync --locked --python 3.12)',
                          'remove_instruction_files "$t/.venv"'], warm_text("beets").splitlines())

    def test_the_django_recipe(self):
        self.assertEqual({"versions": {"python_version": "python3 --version | cut -d' ' -f2",
                                       "uv_version": "uv --version | cut -d' ' -f2"},
                          "check": "UV_OFFLINE=1 uv pip check --python .venv/bin/python && cd tests && "
                                   "../.venv/bin/python runtests.py --parallel 1 check_framework",
                          "setup": ["constraints.txt"]}, benchproducts.PRODUCTS["django"]["image"])
        self.assertEqual("FROM beets-tools AS django-tools", stage_text("django").splitlines()[0])
        warm = warm_text("django")
        for part in ("UV_PYTHON_DOWNLOADS=never uv venv --python 3.12 .venv",
                     "uv pip sync --python .venv/bin/python --only-binary :all: /tmp/setup/constraints.txt",
                     "uv pip install --python .venv/bin/python --no-deps -e .",
                     'remove_instruction_files "$t/.venv"'):
            self.assertIn(part, warm)

    def test_the_webpack_recipe(self):
        self.assertEqual({"versions": {"node_version": "node --version | sed 's/^v//'"},
                          "check": "node --max-old-space-size=4096 node_modules/typescript/bin/tsc -p tsconfig.json",
                          "setup": []}, benchproducts.PRODUCTS["webpack"]["image"])
        stage = stage_text("webpack")
        self.assertEqual("FROM base AS webpack-tools", stage.splitlines()[0])
        self.assertIn("RUN corepack enable", stage)
        self.assertIn("ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0 COREPACK_ENABLE_AUTO_PIN=0 YARN_DISABLE_SELF_UPDATE_CHECK=true",
                      stage)
        warm = warm_text("webpack")
        for part in ("yarn install --frozen-lockfile --ignore-scripts --non-interactive --no-progress",
                     "ln -s .. node_modules/webpack",
                     'test -z "$(git -C "$t" config --get core.hooksPath)"',
                     'remove_instruction_files "$t/node_modules"'):
            self.assertIn(part, warm)

    def test_the_jitsi_videobridge_recipe(self):
        self.assertEqual({"versions": {"java_version": "java -XshowSettings:properties -version 2>&1 "
                                                       "| sed -n 's/^ *java.version = //p'",
                                       "maven_version": "mvn -B -v | head -1 | cut -d' ' -f3"},
                          "check": f"mvn -B -ntp -o test -Dtest={JITSI_TESTS}", "setup": []},
                         benchproducts.PRODUCTS["jitsi-videobridge"]["image"])
        stage = stage_text("jitsi-videobridge")
        self.assertEqual("FROM base AS jitsi-videobridge-tools", stage.splitlines()[0])
        for part in ('sha256sum -c', 'sha512sum -c', "ENV JAVA_HOME=/opt/jdk", "MAVEN_OPTS=-Xmx3g",
                     "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/"):
            self.assertIn(part, stage)
        warm = warm_text("jitsi-videobridge")
        # Surefire gets its test provider only when a test runs: one small test of each module.
        self.assertIn("mvn -B -ntp dependency:go-offline && mvn -B -ntp compile \\\n"
                      f"  && mvn -B -ntp test -Dtest={JITSI_TESTS})", warm)
        self.assertNotIn("failIfNoSpecifiedTests", warm + benchproducts.PRODUCTS["jitsi-videobridge"]["image"]["check"])
        # The logs of the Kotlin daemon (/tmp/kotlin-daemon.*) and the JVM files (/tmp/hsperfdata_ubuntu): the warm
        # step removes each file that the script leaves in /tmp.
        self.assertIn(TMP_REMOVAL, warm_step())

    def test_the_lychee_recipe(self):
        self.assertEqual({"versions": {"php_version": "php -r 'echo PHP_VERSION, PHP_EOL;'",
                                       "composer_version": "composer --no-ansi --version | head -1 | cut -d' ' -f3",
                                       "node_version": "node --version | sed 's/^v//'"},
                          "check": LYCHEE_CHECK, "setup": []}, benchproducts.PRODUCTS["lychee"]["image"])
        stage = stage_text("lychee")
        self.assertEqual("FROM base AS lychee-tools", stage.splitlines()[0])
        for flag in ("--enable-option-checking=fatal", "--disable-cgi",
                     "--with-libdir=lib/x86_64-linux-gnu", "--enable-bcmath", "--enable-exif", "--enable-gd",
                     "--with-jpeg", "--with-webp", "--with-freetype", "--enable-mbstring", "--with-openssl",
                     "--with-curl", "--with-zlib", "--with-ldap", "--with-sodium", "--with-zip", "--enable-intl",
                     "--enable-pcntl", "--with-pdo-mysql", "--with-pdo-pgsql", "--with-pgsql", " libicu-dev ",
                     " libpq-dev ", "make -j4", "https://www.php.net/distributions/php-${PHP_VERSION}.tar.gz",
                     "https://getcomposer.org/download/${COMPOSER_VERSION}/composer.phar",
                     "--with-config-file-scan-dir=/usr/local/etc/php/conf.d"):
            self.assertIn(flag, stage)
        # imagick: the PECL archive of the pinned release, its SHA-256 checked, built with phpize; one file of the
        # scan folder loads it.
        for part in (" autoconf ", " libmagickwand-dev ", "ARG IMAGICK_VERSION", "ARG IMAGICK_SHA256",
                     'curl -fsSLo /tmp/imagick.tgz "https://pecl.php.net/get/imagick-${IMAGICK_VERSION}.tgz"',
                     'echo "${IMAGICK_SHA256}  /tmp/imagick.tgz" | sha256sum -c -', " && phpize \\\n",
                     'echo "extension=imagick" > /usr/local/etc/php/conf.d/imagick.ini'):
            self.assertIn(part, stage)
        # The image keeps phpdbg, the debugger of PHP.
        self.assertNotIn("--disable-phpdbg", stage)
        warm = warm_text("lychee")
        # composer checks each platform requirement of the lock, imagick too.
        self.assertIn("composer install --no-scripts --no-plugins --no-interaction --no-progress \\\n", warm)
        self.assertNotIn("--ignore-platform-req", warm)
        self.assertIn("npm ci --ignore-scripts --no-audit --no-fund", warm)
        self.assertIn('remove_instruction_files "$t/vendor" "$t/node_modules"', warm)

    def test_the_vitess_recipe(self):
        # The tests of one small package (go/sqlescape; its tests import testify) run with no network.
        self.assertEqual({"versions": {"go_version": "go env GOVERSION | sed 's/^go//'"},
                          "check": "go build ./... && go test -count=1 ./go/sqlescape/", "setup": []},
                         benchproducts.PRODUCTS["vitess"]["image"])
        stage = stage_text("vitess")
        self.assertEqual("FROM base AS vitess-tools", stage.splitlines()[0])
        self.assertIn('https://go.dev/dl/go${VITESS_GO_VERSION}.linux-amd64.tar.gz', stage)
        self.assertIn("ENV PATH=/usr/local/go/bin:/home/ubuntu/go/bin:$PATH", stage)
        self.assertIn("go mod download && go build -p 4 ./...", warm_text("vitess"))

    def test_the_ruff_recipe(self):
        self.assertEqual({"versions": {"rust_version": "rustc --version | cut -d' ' -f2"},
                          "check": "cargo check --workspace --frozen && "
                                   "cargo test -p ruff_python_trivia_integration_tests --frozen",
                          "setup": []},
                         benchproducts.PRODUCTS["ruff"]["image"])
        stage = stage_text("ruff")
        self.assertEqual("FROM base AS ruff-tools", stage.splitlines()[0])
        for part in ("rustc-${RUST_VERSION}-x86_64-unknown-linux-gnu", "cargo-${RUST_VERSION}-x86_64-unknown-linux-gnu",
                     "rust-std-${RUST_VERSION}-x86_64-unknown-linux-gnu", "rust-src-${RUST_VERSION}",
                     "rustfmt-${RUST_VERSION}-x86_64-unknown-linux-gnu",
                     "clippy-${RUST_VERSION}-x86_64-unknown-linux-gnu", "sha256sum -c",
                     "https://static.rust-lang.org/dist/", "--prefix=/usr/local --disable-ldconfig"):
            self.assertIn(part, stage)
        self.assertNotIn("rustup", "\n".join(dockerfile_code()))
        self.assertNotIn("rust-analyzer", stage)
        warm = warm_text("ruff")
        self.assertIn("cargo fetch --locked && cargo check --workspace --locked -j 4", warm)
        self.assertIn("cargo test -p ruff_python_trivia_integration_tests --locked -j 4 --no-run", warm)

    def test_the_spring_framework_recipe(self):
        self.assertEqual({"versions": {"java_version": "java -XshowSettings:properties -version 2>&1 "
                                                       "| sed -n 's/^ *java.version = //p'",
                                       "gradle_version": "ls /home/ubuntu/.gradle/wrapper/dists "
                                                         r"| sed -n 's/^gradle-\(.*\)-bin$/\1/p'"},
                          "check": SPRING_GRADLE, "setup": ["resolve-dependencies.init.gradle", "dependencies.lock"]},
                         benchproducts.PRODUCTS["spring-framework"]["image"])
        stage = stage_text("spring-framework")
        self.assertEqual("FROM base AS spring-framework-tools", stage.splitlines()[0])
        for part in ("/home/ubuntu/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin/${GRADLE_DIST}",
                     "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip",
                     "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-${JDK25_VERSION}/",
                     "sha256sum -c", "chown -R ubuntu:ubuntu /home/ubuntu/.gradle",
                     "ENV JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:$PATH"):
            self.assertIn(part, stage)
        warm = warm_text("spring-framework")
        # The init script of the setup resolves the compile and runtime classpaths of each source set of each module,
        # main and test; xjc generates the JAXB classes of the tests of spring-oxm with its own tool classpath.
        self.assertIn("./gradlew --no-daemon --no-configuration-cache --no-build-cache --no-scan --max-workers=4 "
                      "-Pkotlin.compiler.execution.strategy=out-of-process \\\n"
                      "  -I /tmp/setup/resolve-dependencies.init.gradle resolveDependenciesForIde classes :spring-oxm:xjc "
                      f"\\\n  {SPRING_TEST} \\\n  {SPRING_CORE_TEST})", warm)
        self.assertNotIn("in-process", warm)
        # The test code of spring-core only: no testClasses of each module.
        self.assertNotIn("testClasses", warm)
        self.assertIn(SPRING_LOCK_CHECK, warm)
        self.assertIn(TMP_REMOVAL, warm_step(), "the warm step removes /tmp/hsperfdata_ubuntu")
        self.assertIn("test \"$(find /home/ubuntu/.gradle/wrapper/dists -mindepth 2 -maxdepth 2 -type d | wc -l)\" -eq 1",
                      warm)
        # The files of the build in the Gradle home that are no cache: the stored build scan, the logs of the daemon,
        # the Kotlin build statistics and the temporary files.
        self.assertTrue(warm.endswith(
            "\nrm -rf /home/ubuntu/.gradle/build-scan-data /home/ubuntu/.gradle/kotlin-profile /home/ubuntu/.gradle/.tmp"
            "\nrm -f /home/ubuntu/.gradle/daemon/*/daemon-*.out.log"), warm)

    def test_the_spring_framework_lock_check_stops_at_a_module_of_the_lock_that_is_absent(self):
        # The test runs the text of the check (a loop of `test -d`) on a temporary folder, not the warm script.
        self.assertIn(SPRING_LOCK_CHECK, warm_text("spring-framework"))
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        files = os.path.join(tmp, "files-2.1")
        write(tmp, "dependencies.lock", "org.a:core:1.0\ntools.b.c:d-e:2.1.3\n")
        os.makedirs(os.path.join(files, "org.a", "core", "1.0", "abc123"))
        check = (SPRING_LOCK_CHECK.replace("/home/ubuntu/.gradle/caches/modules-2/files-2.1", files)
                 .replace("/tmp/setup/dependencies.lock", os.path.join(tmp, "dependencies.lock")))
        self.assertNotEqual(SPRING_LOCK_CHECK, check)

        def run():
            r = subprocess.run(["sh", "-c", "set -eu\n" + check], capture_output=True, text=True, timeout=30)
            return r.returncode, r.stdout, r.stderr

        self.assertEqual((1, "", "modules of dependencies.lock that are not in the Gradle home:\ntools.b.c:d-e:2.1.3\n"),
                         run())
        os.makedirs(os.path.join(files, "tools.b.c", "d-e", "2.1.3"))
        self.assertEqual((0, "", ""), run())

    def test_the_gradle_folder_is_the_wrapper_folder_of_the_pinned_distribution(self):
        gradle = manifest.load()["image"]["gradle"]
        url = f"https://services.gradle.org/distributions/gradle-{gradle['version']}-bin.zip"
        n, digits, folder = int(hashlib.md5(url.encode()).hexdigest(), 16), "0123456789abcdefghijklmnopqrstuvwxyz", ""
        while n:
            n, r = divmod(n, 36)
            folder = digits[r] + folder
        self.assertEqual(folder, gradle["dist_folder"])
        self.assertEqual("d4tj7w02tcgubx9zk9hbippn6", folder)

    def test_the_gradle_version_comes_from_the_folder_of_the_distribution(self):
        # Gradle writes CACHEDIR.TAG into wrapper/dists, and the record takes the first output line.
        command = benchproducts.PRODUCTS["spring-framework"]["image"]["versions"]["gradle_version"]
        with tempfile.TemporaryDirectory() as tmp:
            os.makedirs(os.path.join(tmp, "gradle-9.7.0-bin", "d4tj7w02tcgubx9zk9hbippn6"))
            open(os.path.join(tmp, "CACHEDIR.TAG"), "w").close()
            r = subprocess.run(["bash", "-c", command.replace("/home/ubuntu/.gradle/wrapper/dists", tmp)],
                               capture_output=True, text=True)
        self.assertEqual((0, "9.7.0\n"), (r.returncode, r.stdout))

    def test_the_backstage_recipe(self):
        self.assertEqual({"versions": {"node_version": "node --version | sed 's/^v//'"}, "check": BACKSTAGE_CHECK,
                          "setup": []}, benchproducts.PRODUCTS["backstage"]["image"])
        stage = stage_text("backstage")
        self.assertEqual("FROM base AS backstage-tools", stage.splitlines()[0])
        self.assertIn("RUN corepack enable", stage)
        self.assertIn("ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0 COREPACK_ENABLE_AUTO_PIN=0", stage)
        # yarn 4 stops at each YARN_ variable that it does not know, such as YARN_DISABLE_SELF_UPDATE_CHECK of yarn 1.
        self.assertNotIn("YARN_", stage)
        warm = warm_text("backstage").splitlines()
        # The install of a developer, with the build scripts of the packages. The other form is one line:
        # `mode=--mode=skip-build` (no build script; the addon of better-sqlite3 is built from its source).
        self.assertEqual(["mode=", BACKSTAGE_YARN_ENV,
                          '(cd "$t" && env $yarn_env yarn install --immutable $mode)',
                          'if [ -n "$mode" ]; then (cd "$t" && env $yarn_env npm_config_build_from_source=true '
                          'yarn rebuild better-sqlite3); fi',
                          'cmp /home/ubuntu/.cache/node/corepack/v1/yarn/4.8.1/yarn.js "$t/.yarn/releases/yarn-4.8.1.cjs"',
                          BACKSTAGE_REMOVAL,
                          # With no network of yarn and corepack, the install of an agent in the image must pass.
                          '(cd "$t" && env $yarn_env YARN_ENABLE_NETWORK=0 COREPACK_ENABLE_NETWORK=0 '
                          'yarn install --immutable $mode)',
                          'test -z "$(git -C "$t" config --get core.hooksPath)"', 'test ! -e "$t/.husky/_"'], warm)
        self.assertNotIn("YARN_ENABLE_SCRIPTS", "\n".join(warm))
        self.assertNotIn("skip-build", "\n".join(warm))

    def test_the_backstage_removal_takes_each_dependency_folder_as_one_argument(self):
        function = next(l.strip() for l in dockerfile_code() if l.strip().startswith("remove_instruction_files() {"))
        self.assertEqual([BACKSTAGE_REMOVAL],
                         [l.strip() for l in warm_text("backstage").splitlines() if "remove_instruction_files" in l])
        tree = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tree)
        for rel in ("node_modules/a/CLAUDE.md", "node_modules/a/node_modules/b/.idea/x.xml",
                    "plugins/with space/node_modules/c/AGENTS.md", "plugins/with space/src/CLAUDE.md",
                    "node_modules/d/README.md", ".git/node_modules/e/CLAUDE.md"):
            write(tree, rel, f"text of {rel}\n")
        # The link of a workspace: `find` does not follow it, so the files of the workspace source stay.
        os.makedirs(os.path.join(tree, "node_modules", "@backstage"))
        os.symlink("../../plugins/with space", os.path.join(tree, "node_modules", "@backstage", "p"))

        subprocess.run(["sh", "-c", f'set -eu\n{function}\nt="$1"\n{BACKSTAGE_REMOVAL}', "sh", tree], check=True)

        self.assertEqual([".git/node_modules/e/CLAUDE.md", "node_modules/d/README.md",
                          "plugins/with space/src/CLAUDE.md"], files_below(tree))
        self.assertTrue(os.path.islink(os.path.join(tree, "node_modules", "@backstage", "p")))


class GateTest(TmpTestCase):
    def run_gate(self, path=f"{trees.SLOTS_ROOT}/6d51/vitess", left_out=(".agents/",), check_rc=0):
        """The gate of vitess with the check `go vet ./...`, on a fake image where each other check passes. The check
        exits with check_rc. Return the exit code of the gate, its output, the bash calls and the entry calls."""
        bash_calls, after_entry_calls = [], []

        def done(rc=0, out=""):
            return subprocess.CompletedProcess([], rc, out, "")

        def bash(name, script, env=None, timeout=120, network="bridge"):
            bash_calls.append(types.SimpleNamespace(script=script, timeout=timeout, network=network))
            if script == f"cd {path} && go vet ./...":
                return done(check_rc)
            if script == "id -u":
                return done(0, "1000\n")
            if script.startswith(f"ls -d {trees.BENCH} "):
                return done(0, "6d51\n")
            if script.startswith(f"cd {path} && git rev-list "):
                return done(0, f"1\n{image.COMMIT}\n")
            if script == image.git_packed_script(path):
                return done(0, "ref refs/heads/master file\nloose 0\n")
            return done()

        def after_entry(name, slot, aid):
            after_entry_calls.append((name, slot, aid))
            files = {"none": [], "skill": image._skill_listing(".claude/skills/idesense")}[aid]
            return 0, {"env": [], "config": [], "pwd": [path], "slots": [slot], "init": [], "names": [],
                       "aid": files, "status": []}

        vitess = dict(benchproducts.PRODUCTS["vitess"], ide=None, left_out=list(left_out),
                      image={"versions": {}, "check": "go vet ./...", "setup": []})
        out = io.StringIO()
        with mock.patch.dict(benchproducts.PRODUCTS, {"vitess": vitess}), \
                mock.patch.object(image, "image_slots", lambda product: {"vitess": {"slot": "6d51", "path": path}}), \
                mock.patch.object(image, "GATE_LOGS", os.path.join(self.tmp, "image-gate")), \
                mock.patch.object(manifest, "load", lambda *args: {"agent": {"version": "2.1.326"}}), \
                mock.patch.object(image, "run_container", lambda *args, **kwargs: done(0, "2.1.326 (Claude Code)\n")), \
                mock.patch.object(image, "bash", bash), \
                mock.patch.object(image, "_after_entry", after_entry), \
                contextlib.redirect_stdout(out):
            code = image.gate("vitess")
        return code, out.getvalue(), bash_calls, after_entry_calls

    def test_the_gate_check_runs_with_no_network_and_the_bound(self):
        path = f"{trees.SLOTS_ROOT}/6d51/vitess"
        code, out, bash_calls, after_entry_calls = self.run_gate(path)

        first = bash_calls[0]
        self.assertEqual((f"cd {path} && go vet ./...", 300, "none"), (first.script, first.timeout, first.network))
        self.assertIn("PASS  check vitess  exit 0 (bound 300 s, no network)", out)
        self.assertTrue(os.path.isfile(os.path.join(self.tmp, "image-gate", "vitess", "vitess-check.log")))
        self.assertTrue(any(f"{path}/.agents" in c.script for c in bash_calls), "the left-out path of the product")
        # The check looks in the tree only (not in a package cache of the home folder), and its name says so.
        self.assertIn("PASS  no instruction file in the tree vitess  found: none", out)
        self.assertIn("PASS  git packed vitess  exit 0, loose objects 0, branch ref refs/heads/master is a file, "
                      "gc files none", out)
        self.assertEqual(["none", "skill"], sorted({aid for _, _, aid in after_entry_calls}))
        self.assertEqual(0, code, out)

        # The network of a container: the flags of a run, with the given network in place of the bridge.
        cmds = []
        with mock.patch.object(image.subprocess, "run",
                               lambda cmd, **kwargs: cmds.append(cmd) or subprocess.CompletedProcess(cmd, 0, "", "")):
            image.bash("img", "true", network="none")
            image.bash("img", "true")
        flags = [cmd[4:4 + len(image.CONTAINER_FLAGS)] for cmd in cmds]
        self.assertEqual(["--rm", "--user", "1000:1000", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                          "--memory", "6g", "--cpus", "4", "--pids-limit", "1024", "--network", "none"], flags[0])
        self.assertEqual(image.CONTAINER_FLAGS, flags[1])
        self.assertEqual(["--network", "bridge"], image.CONTAINER_FLAGS[-2:])

    def test_a_check_that_fails_fails_the_gate(self):
        # 124: the exit code of run_container when the bound ends the container.
        for rc in (0, 1, 124):
            with self.subTest(rc):
                code, out, _, _ = self.run_gate(check_rc=rc)
                failed = 0 if rc == 0 else 1
                self.assertIn(f"{'FAIL' if failed else 'PASS'}  check vitess  exit {rc} (bound 300 s, no network)",
                              out)
                self.assertTrue(out.splitlines()[-1].endswith(f" checks, {failed} FAIL"), out)
                self.assertEqual(failed, code)

    def test_the_check_of_the_instruction_files_quotes_a_left_out_path(self):
        path = os.path.join(self.tmp, "6d51", "vitess")
        write(path, "my notes/a.md", "a\n")
        _, _, bash_calls, _ = self.run_gate(path, left_out=[".agents/", "my notes/"])
        script = next(c.script for c in bash_calls if c.script.startswith(f"find {path} "))
        self.assertIn(f"[ -e '{path}/my notes' ]", script)
        # The script in a shell of this machine finds the folder with the space, and only that.
        result = subprocess.run(["bash", "-c", script], capture_output=True, text=True, timeout=30)
        self.assertEqual((0, f"{path}/my notes\n", ""), (result.returncode, result.stdout, result.stderr))

    def test_the_gate_looks_for_the_language_servers_of_each_language(self):
        self.assertEqual(("gopls", "pyright", "pylsp", "jedi-language-server", "rust-analyzer", "jdtls",
                          "kotlin-language-server", "kotlin-lsp", "typescript-language-server", "tsserver", "vtsls",
                          "vue-language-server", "intelephense", "phpactor", "psalm-language-server"),
                         image.LANGUAGE_SERVERS)

    def test_the_names_check_skips_the_package_caches(self):
        self.assertEqual((image.GO_MODULE_CACHE, "/home/ubuntu/.cache/uv", "/home/ubuntu/.cargo", "/home/ubuntu/.m2",
                          "/home/ubuntu/.gradle", "/home/ubuntu/.cache/yarn", "/home/ubuntu/.yarn", "/home/ubuntu/.npm",
                          "/home/ubuntu/.composer/cache", "/home/ubuntu/.cache/node"), image.CACHE_DIRS)
        names = image.STAND_IN.split("== names")[1].split("== aid")[0]
        self.assertIn('find /home /opt /tmp \\( -path "$(pwd -P)" -o -path ', names)
        for path in image.CACHE_DIRS:
            self.assertIn(f"-o -path {path} ", names)


class EntryTest(TmpTestCase):
    def setUp(self):
        super().setUp()
        self.init = os.path.join(self.tmp, "home", ".init")
        os.makedirs(self.init)
        self.entry = os.path.join(self.init, "entry.sh")
        shutil.copy2(ENTRY, self.entry)
        image.write_aids(os.path.join(self.init, "aids"), "goland-idesense")
        self.ws = os.path.join(self.tmp, "ws")
        for slot in SLOTS:
            write(self.ws, f"{slot}/caddy/main.go", f"package main // {slot}\n")
        self.tree = os.path.join(self.ws, SLOTS[0], "caddy")
        bin_dir = os.path.join(self.tmp, "bin")
        write(bin_dir, "claude", FAKE_CLAUDE, 0o755)
        self.path = f"{bin_dir}:/usr/bin:/bin"
        self.log = os.path.join(self.tmp, "claude.json")

    def run_entry(self, env, args=(), entry=None):
        full = {"PATH": self.path, "BENCH_SLOTS_ROOT": self.ws, "BENCH_INIT": self.init,
                "FAKE_CLAUDE_LOG": self.log, **env}
        return subprocess.run([entry or self.entry, *args], env=full, capture_output=True, text=True, timeout=30)

    def claude_call(self):
        with open(self.log, encoding="utf-8") as f:
            return json.load(f)

    def assert_nothing_removed(self, label):
        self.assertFalse(os.path.exists(self.log), label)
        self.assertEqual(sorted(SLOTS), sorted(os.listdir(self.ws)), label)
        self.assertTrue(os.path.exists(self.entry), label)

    def assert_started_in_slot(self, args):
        call = self.claude_call()
        self.assertEqual(self.tree, call["cwd"])
        self.assertEqual(list(args), call["argv"])
        self.assertEqual([], [name for name in call["env"] if name.startswith("BENCH")])
        self.assertEqual([SLOTS[0]], os.listdir(self.ws))
        self.assertFalse(os.path.lexists(self.init))

    def test_entry_refuses_unknown_slot(self):
        os.makedirs(os.path.join(self.ws, "0000"))
        for slot in ("nope", "", ".", "..", "zzzz", "A1B2", "a1b2/caddy", "../ws/a1b2", "a1b", "0000"):
            result = self.run_entry({"BENCH_SLOT": slot})
            self.assertEqual(2, result.returncode, slot)
            self.assertFalse(os.path.exists(self.log), slot)
            self.assertTrue(os.path.exists(self.entry), slot)
            self.assertEqual(sorted(SLOTS + ("0000",)), sorted(os.listdir(self.ws)), slot)
        os.rmdir(os.path.join(self.ws, "0000"))
        result = self.run_entry({})
        self.assertEqual(2, result.returncode)
        self.assert_nothing_removed("no BENCH_SLOT")

    def test_entry_refuses_an_absent_slots_root(self):
        result = self.run_entry({"BENCH_SLOT": SLOTS[0], "BENCH_SLOTS_ROOT": ""})
        self.assertEqual(2, result.returncode)
        self.assertIn("entry: BENCH_SLOTS_ROOT is not set", result.stderr)
        self.assert_nothing_removed("no slots root")

    def test_entry_refuses_unknown_aid(self):
        result = self.run_entry({"BENCH_SLOT": SLOTS[0], "BENCH_AID": "skills"})
        self.assertEqual(2, result.returncode)
        self.assert_nothing_removed("unknown aid")
        self.assertEqual(["main.go"], files_below(self.tree))

    def test_entry_refuses_to_run_outside_its_init_folder(self):
        result = self.run_entry({"BENCH_SLOT": SLOTS[0]}, entry=ENTRY)
        self.assertEqual(2, result.returncode)
        self.assert_nothing_removed("the script of the repository")

    def test_entry_installs_skill(self):
        args = ["-p", "two words", "--json-schema", '{"type": "object"}', ""]
        result = self.run_entry({"BENCH_SLOT": SLOTS[0], "BENCH_AID": "skill"}, args)

        self.assertEqual(0, result.returncode, result.stderr)
        self.assert_started_in_slot(args)
        skill = os.path.join(self.tree, ".claude", "skills", "idesense")
        self.assertEqual(files_below(image.SKILL_SRC), files_below(skill))
        for rel in files_below(image.SKILL_SRC):
            with open(os.path.join(image.SKILL_SRC, rel), "rb") as a, open(os.path.join(skill, rel), "rb") as b:
                self.assertEqual(a.read(), b.read(), rel)
        self.assertFalse(os.path.exists(os.path.join(self.tree, "CLAUDE.md")))

    def test_entry_writes_rule(self):
        result = self.run_entry({"BENCH_SLOT": SLOTS[0], "BENCH_AID": "rule"}, ["--version"])

        self.assertEqual(0, result.returncode, result.stderr)
        self.assert_started_in_slot(["--version"])
        with open(os.path.join(self.tree, "CLAUDE.md"), encoding="utf-8") as f:
            self.assertEqual(RULE_GOLAND, f.read())
        self.assertFalse(os.path.exists(os.path.join(self.tree, ".claude")))

    def test_entry_default_aid_is_none(self):
        result = self.run_entry({"BENCH_SLOT": SLOTS[0], "BENCH_OTHER": "x"}, ["mcp", "list"])

        self.assertEqual(0, result.returncode, result.stderr)
        self.assert_started_in_slot(["mcp", "list"])
        self.assertEqual(["main.go"], files_below(self.tree))


class ParseTest(unittest.TestCase):
    GO_OUT = ("ok  \texample.com/a\t1.2s\n"
              "?   \texample.com/b\t[no test files]\n"
              "--- FAIL: TestX (0.00s)\n"
              "    --- FAIL: TestX/sub (0.00s)\n"
              "--- FAIL: TestY (0.01s)\n"
              "FAIL\n"
              "FAIL\texample.com/c\t0.3s\n"
              "ok  \texample.com/d\t(cached)\n"
              "--- FAIL: TestZ (0.00s)\n"
              "FAIL\n"
              "FAIL\texample.com/e\t0.1s\n")

    def test_go_test_counts(self):
        self.assertEqual({"ok": 2, "FAIL": 2}, image.go_test_counts(self.GO_OUT))

    def test_go_failed_packages(self):
        self.assertEqual([("example.com/c", ["TestX", "TestY"]), ("example.com/e", ["TestZ"])],
                         image.go_failed_packages(self.GO_OUT))

    def test_split_caddy_run(self):
        out = (self.GO_OUT + "@@gate rc 1\n"
               "@@gate rerun example.com/c\nok  \texample.com/c\t0.2s\n@@gate rerun-rc 0\n"
               "@@gate rerun example.com/e\n--- FAIL: TestZ (0.00s)\n")
        first, rc, reruns = image.split_caddy_run(out)
        self.assertEqual(self.GO_OUT, first)
        self.assertEqual(1, rc)
        self.assertEqual([("example.com/c", "ok  \texample.com/c\t0.2s\n", 0),
                          ("example.com/e", "--- FAIL: TestZ (0.00s)\n", 1)], reruns)
        self.assertEqual(("cut off", 1, []), image.split_caddy_run("cut off"))

    def test_caddy_flake_passes_and_two_failures_fail(self):
        expected = {"ok": 4, "FAIL": 0}
        out = (self.GO_OUT + "@@gate rc 1\n"
               "@@gate rerun example.com/c\nok  \texample.com/c\t0.2s\n@@gate rerun-rc 0\n"
               "@@gate rerun example.com/e\nok  \texample.com/e\t0.1s\n@@gate rerun-rc 0\n")
        ok, detail = image.caddy_tests_result(out, 0, expected)
        self.assertTrue(ok, detail)
        self.assertIn("4 ok, 0 FAIL", detail)
        self.assertIn("(flake: example.com/c, TestX, TestY) (flake: example.com/e, TestZ)", detail)

        out = (self.GO_OUT + "@@gate rc 1\n"
               "@@gate rerun example.com/c\nok  \texample.com/c\t0.2s\n@@gate rerun-rc 0\n"
               "@@gate rerun example.com/e\n--- FAIL: TestZ (0.00s)\nFAIL\texample.com/e\t0.1s\n@@gate rerun-rc 1\n")
        ok, detail = image.caddy_tests_result(out, 0, expected)
        self.assertFalse(ok, detail)
        self.assertIn("(failed two times: example.com/e, TestZ)", detail)

        clean = "ok  \texample.com/a\t1s\n@@gate rc 0\n"
        self.assertTrue(image.caddy_tests_result(clean, 0, {"ok": 1, "FAIL": 0})[0])
        self.assertFalse(image.caddy_tests_result(clean, 124, {"ok": 1, "FAIL": 0})[0])

    def test_pytest_counts(self):
        out = ("....F..s\n"
               "FAILED test/ui/commands/test_completion.py::CompletionTest::test_completion - AssertionError\n"
               "1 failed, 2680 passed, 164 skipped, 123 warnings, 8 subtests passed in 45.64s\n")
        self.assertEqual({"passed": 2680, "failed": 1, "skipped": 164, "errors": 0},
                         image.pytest_counts(out))
        self.assertEqual(["test/ui/commands/test_completion.py::CompletionTest::test_completion"],
                         image.pytest_failed(out))
        self.assertIsNone(image.pytest_counts("no summary line\n"))


if __name__ == "__main__":
    unittest.main()
