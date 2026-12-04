#!/usr/bin/env python3
"""Self-test for the Python parser sidecar's extract() — stdlib unittest, no deps."""
import json
import os
import unittest

from parser_server import build_symbols, extract, extract_imports, parse_result


def _conformance_dir():
    return os.path.join(os.path.dirname(__file__), "..", "conformance")


class ExtractTest(unittest.TestCase):

    def test_top_level_function(self):
        syms = extract("def greet(name):\n    return 'hi ' + name\n")
        fn = next(s for s in syms if s["name"] == "greet")
        self.assertEqual(fn["kind"], "METHOD")
        self.assertEqual(fn["symbolPath"], "greet")
        self.assertEqual(fn["signature"], "def greet(name)")
        self.assertEqual(fn["startLine"], 1)

    def test_class_and_method_paths(self):
        src = (
            "class Greeter:\n"
            "    \"\"\"Greets people.\"\"\"\n"
            "    def hello(self, name):\n"
            "        print(name)\n"
        )
        syms = extract(src)
        cls = next(s for s in syms if s["kind"] == "CLASS")
        self.assertEqual(cls["name"], "Greeter")
        self.assertEqual(cls["docFirstLine"], "Greets people.")
        method = next(s for s in syms if s["name"] == "hello")
        self.assertEqual(method["symbolPath"], "Greeter#hello")
        self.assertIn("print", method["callTargets"])

    def test_async_and_varargs_signature(self):
        syms = extract("async def run(*args, **kw):\n    pass\n")
        fn = syms[0]
        self.assertEqual(fn["signature"], "async def run(*args, **kw)")

    def test_syntax_error_returns_none(self):
        self.assertIsNone(extract("def broken(:\n"))

    def test_empty_source_has_no_symbols(self):
        self.assertEqual(extract(""), [])


class ConformanceTest(unittest.TestCase):
    """The shared contract fixture: extract() must emit the expected neutral symbols."""

    def setUp(self):
        d = _conformance_dir()
        with open(os.path.join(d, "sample.py")) as f:
            self.source = f.read()
        with open(os.path.join(d, "sample.py.expected.json")) as f:
            self.expected = json.load(f)

    def test_matches_expected_symbols(self):
        got = {s["symbolPath"]: s for s in extract(self.source)}
        for exp in self.expected["symbols"]:
            path = exp["symbolPath"]
            self.assertIn(path, got, f"missing symbol {path}")
            actual = got[path]
            for field, value in exp.items():
                self.assertEqual(actual.get(field), value,
                                 f"{path}.{field}: expected {value!r} got {actual.get(field)!r}")

    def test_module_imports(self):
        self.assertEqual(extract_imports(self.source), self.expected["moduleImports"])

    def test_module_exports(self):
        from parser_server import module_exports
        self.assertEqual(module_exports(self.source), self.expected["moduleExports"])

    def test_init_is_constructor(self):
        kinds = {s["symbolPath"]: s["kind"] for s in extract(self.source)}
        self.assertEqual(kinds.get("Greeter#__init__"), "CONSTRUCTOR")
        self.assertEqual(kinds.get("Greeter#hello"), "METHOD")


class ParseVisibilityTest(unittest.TestCase):
    """A syntax failure is distinguishable from a genuinely empty-but-valid file."""

    def test_syntax_error_is_reported_not_silently_empty(self):
        symbols, ok, err = parse_result("def broken(:\n", "bad.py")
        self.assertFalse(ok)
        self.assertEqual(symbols, [])
        self.assertIn("SyntaxError", err)

    def test_valid_empty_file_parses_ok_with_module_only(self):
        symbols, ok, err = parse_result("# just a comment\n", "empty.py")
        self.assertTrue(ok)
        self.assertIsNone(err)
        self.assertEqual([s["kind"] for s in symbols], ["MODULE"])

    def test_valid_file_parses_ok_with_members(self):
        symbols, ok, err = parse_result("def f():\n    pass\n", "f.py")
        self.assertTrue(ok)
        self.assertTrue(any(s["kind"] == "METHOD" for s in symbols))


    def test_type_references_s5_28(self):
        src = ("from typing import Optional, List\n"
               "class Repo:\n"
               "    store: Store\n"
               "    def save(self, o: Order, n: int, cache: 'Cache') -> Optional[Receipt]:\n"
               "        items: List[Item] = []\n"
               "        return None\n")
        syms = extract(src)
        save = next(s for s in syms if s["name"] == "save")
        for want in ("^*.Order", "^*.Receipt", "^*.Cache", "^*.Item"):
            self.assertIn(want, save["callTargets"])
        for not_ref in ("^*.int", "^*.Optional", "^*.List", "^*.Repo"):
            self.assertNotIn(not_ref, save["callTargets"])
        store = next(s for s in syms if s["name"] == "store")
        self.assertIn("^*.Store", store["callTargets"])


    def test_relationships_s5_28_part3(self):
        src = (
            "from app.models import Order\n"
            "from typing import override\n"
            "import os.path\n"
            "class Base:\n"
            "    def run(self): pass\n"
            "class Job(Base):\n"
            "    @override\n"
            "    def run(self): pass\n"
            "@app.route('/orders', methods=['GET', 'POST'])\n"
            "def orders(): pass\n"
            "@router.delete('/orders/{id}')\n"
            "def drop(id): pass\n"
        )
        syms = {s["symbolPath"]: s for s in build_symbols(src, "app/jobs.py")}
        mod = syms["<module>"]["callTargets"]
        self.assertIn("@import:app.models.Order", mod)
        self.assertIn("@import:os.path", mod)
        self.assertIn("<:*.Base", syms["Job"]["callTargets"])
        self.assertIn("@overrides:run", syms["Job#run"]["callTargets"])
        self.assertNotIn("@overrides:run", syms["Base#run"]["callTargets"])
        self.assertEqual([t for t in syms["orders"]["callTargets"] if t.startswith("@")],
                         ["@endpoint:GET /orders", "@endpoint:POST /orders"])
        self.assertIn("@endpoint:DELETE /orders/{id}", syms["drop"]["callTargets"])

    def test_tests_target_their_subject_only_in_test_files(self):
        src = "def test_save(): pass\nclass TestOrder:\n    def test_total(self): pass\n"
        syms = {s["symbolPath"]: s for s in build_symbols(src, "tests/test_order.py")}
        self.assertIn("@tests:*.save", syms["test_save"]["callTargets"])
        self.assertIn("@tests:*.Order", syms["TestOrder"]["callTargets"])
        plain = {s["symbolPath"]: s for s in build_symbols(src, "app/order.py")}
        self.assertFalse([t for t in plain["test_save"]["callTargets"] if t.startswith("@tests:")])

if __name__ == "__main__":
    unittest.main()
