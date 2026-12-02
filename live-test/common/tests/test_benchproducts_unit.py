import copy
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from common import benchproducts, settings
from suite import products

TRACKED = os.path.join(settings.live_test_root(), "bench", "products.json")
NAMES = ["caddy", "beets", "vitess", "django", "spring-framework", "jitsi-videobridge", "backstage", "webpack",
         "lychee", "ruff"]
KINDS = {"goland": {"port": 29374, "server_name": "goland-idesense"},
         "pycharm": {"port": 29372, "server_name": "pycharm-idesense"},
         "intellij-idea": {"port": 29370, "server_name": "intellij-idesense"},
         "webstorm": {"port": 29373, "server_name": "webstorm-idesense"},
         "phpstorm": {"port": 29375, "server_name": "phpstorm-idesense"},
         "rustrover": {"port": 29378, "server_name": "rustrover-idesense"}}


def tracked_table():
    """The tracked file as JSON: a new object for each call."""
    with open(TRACKED, encoding="utf-8") as f:
        return json.load(f)


def tracked_folders():
    """The folders of the tracked live-test/real-products/products.json."""
    path = Path(settings.live_test_root()) / "real-products" / "products.json"
    return {p.folder for p in products.load_products(path)}


def changed(change):
    """The tracked table with one change: (path, value) sets the value at the dotted path, (path,) deletes it."""
    table = tracked_table()
    *parents, last = change[0].split(".")
    target = table
    for key in parents:
        target = target[key]
    if len(change) == 1:
        del target[last]
    else:
        target[last] = copy.deepcopy(change[1])
    return table


# (change, a word of the one problem text)
CASES = [
    (("ides.goland.port", 29174), "fleet"),
    (("ides.pycharm.port", 29374), "29374"),
    (("ides.goland.port", True), "port"),
    (("ides.goland.server_name", ""), "server_name"),
    (("products.other", tracked_table()["products"]["django"]), "other"),
    (("products.django.lang", "cobol"), "cobol"),
    (("products.django.ide", "clion"), "clion"),
    (("products.django.plants", True), "plants"),
    (("products.django.plants", 10), "plants"),
    (("products.vitess.left_out", ["/abs"]), "left_out"),
    (("products.vitess.left_out", ["../x"]), "left_out"),
    (("products.vitess.left_out", ["a//b"]), "left_out"),
    (("products.vitess.left_out", ["a\\b"]), "left_out"),
    (("products.vitess.left_out", ["*.md"]), "left_out"),
    (("products.vitess.left_out", [""]), "left_out"),
    (("products.caddy.image.versions", {"id": "x"}), "id"),
    (("products.caddy.image.check", ""), "check"),
    (("products.caddy.image.other", 1), "other"),
    (("products.caddy.image.setup", "x"), "image.setup"),
    (("products.caddy.image.setup", ["a/b"]), "image.setup"),
    (("products.caddy.image.setup", [".hidden"]), "image.setup"),
    (("products.caddy.image.setup", [""]), "image.setup"),
    (("products.caddy.image.setup", ["x", "x"]), "image.setup"),
    (("products.caddy.image.setup",), "setup"),
    (("products.django.extra", 1), "extra"),
    (("products.django.lang",), "lang"),
    (("extra", {}), "extra"),
]


class TrackedTableTest(unittest.TestCase):
    def test_the_tracked_table_has_the_ten_products_in_order(self):
        self.assertEqual(NAMES, list(benchproducts.PRODUCTS))
        self.assertEqual(["go", "python", "go", "python", "java", "kotlin", "typescript", "javascript", "php", "rust"],
                         [e["lang"] for e in benchproducts.PRODUCTS.values()])
        self.assertEqual(["goland", "pycharm", "goland", "pycharm", "intellij-idea", "intellij-idea", "webstorm",
                          "webstorm", "phpstorm", "rustrover"], [e["ide"] for e in benchproducts.PRODUCTS.values()])
        self.assertEqual([3, 3] + [0] * 8, [e["plants"] for e in benchproducts.PRODUCTS.values()])
        self.assertEqual({"vitess": [".agents/"], "ruff": [".agents/"]},
                         {p: e["left_out"] for p, e in benchproducts.PRODUCTS.items() if e["left_out"]})
        self.assertEqual(NAMES, [p for p, e in benchproducts.PRODUCTS.items() if e["image"]])

    def test_the_ides_and_the_derived_values(self):
        self.assertEqual(KINDS, benchproducts.IDES)
        self.assertEqual(list(KINDS), list(benchproducts.IDES), "the order of the kinds")
        self.assertEqual(["caddy", "caddy-plant-1", "caddy-plant-2", "caddy-plant-3"],
                         benchproducts.tree_names("caddy"))
        self.assertEqual(["spring-framework"], benchproducts.tree_names("spring-framework"))
        self.assertEqual(("pycharm-idesense", "rustrover-idesense"),
                         (benchproducts.server_name("beets"), benchproducts.server_name("ruff")))
        self.assertEqual(("http://127.0.0.1:29374/mcp/streamable-http", "http://127.0.0.1:29372/mcp/streamable-http",
                          "http://127.0.0.1:29370/mcp/streamable-http"),
                         (benchproducts.ide_url("caddy"), benchproducts.ide_url("django"),
                          benchproducts.ide_url("jitsi-videobridge")))

    def test_a_product_with_no_kind_has_no_server_name_and_no_url(self):
        entry = dict(benchproducts.PRODUCTS["django"], ide=None)
        with mock.patch.dict(benchproducts.PRODUCTS, {"django": entry}):
            self.assertEqual((None, None), (benchproducts.server_name("django"), benchproducts.ide_url("django")))

    def test_the_tracked_table_has_no_problem(self):
        self.assertEqual([], benchproducts.problems(tracked_table(), tracked_folders()))


class ProblemsTest(unittest.TestCase):
    def test_each_bad_part_of_a_table_gives_one_problem(self):
        for change, word in CASES:
            with self.subTest(change=change):
                found = benchproducts.problems(changed(change), tracked_folders())
                self.assertEqual(1, len(found), found)
                self.assertIn(word, found[0])

    def test_two_products_of_one_kind_give_no_problem(self):
        table = tracked_table()
        table["products"]["lychee"]["ide"] = "goland"  # a third product of goland
        self.assertEqual([], benchproducts.problems(table, tracked_folders()))

    def test_an_image_names_its_setup_files(self):
        self.assertEqual({"caddy": [], "beets": [], "vitess": [], "django": ["constraints.txt"],
                          "spring-framework": ["resolve-dependencies.init.gradle", "dependencies.lock"],
                          "jitsi-videobridge": [], "backstage": [], "webpack": [], "lychee": [], "ruff": []},
                         {p: e["image"]["setup"] for p, e in benchproducts.PRODUCTS.items() if e["image"]})
        table = changed(("products.caddy.image.setup", ["constraints.txt", "a-b_c.1"]))
        self.assertEqual([], benchproducts.problems(table, tracked_folders()))


class LoadTest(unittest.TestCase):
    def test_load_names_the_file_and_each_problem(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "products.json")
            table = changed(("products.django.lang", "cobol"))
            table["products"]["ruff"]["plants"] = 10
            with open(path, "w", encoding="utf-8") as f:
                json.dump(table, f)
            found = benchproducts.problems(table, tracked_folders())
            self.assertEqual(2, len(found), found)
            with self.assertRaises(ValueError) as caught:
                benchproducts.load(path)
            self.assertIn(path, str(caught.exception))
            for problem in found:
                self.assertIn(problem, str(caught.exception))

            absent = os.path.join(tmp, "absent.json")
            with self.assertRaises(ValueError) as caught:
                benchproducts.load(absent)
            self.assertIn(absent, str(caught.exception))
        self.assertEqual(benchproducts.TABLE, benchproducts.load())


if __name__ == "__main__":
    unittest.main()
