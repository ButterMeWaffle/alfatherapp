import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPT = pathlib.Path(__file__).with_name("check_strings.py").resolve()


class GermanStringsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = pathlib.Path(self.tmp.name)
        for module in ("app", "wear"):
            res = self.root / module / "src/main/res"
            for locale in ("values", "values-es", "values-de"):
                (res / locale).mkdir(parents=True)
            (res / "values/strings.xml").write_text(
                '<resources><string name="greeting">Hello %1$s</string>'
                '<string name="other">Other</string></resources>', encoding="utf-8"
            )
            (res / "values-es/strings.xml").write_text(
                '<resources><string name="greeting">Hola %1$s</string>'
                '<string name="other">Otro</string></resources>', encoding="utf-8"
            )
            (res / "values-de/strings.xml").write_text(
                '<resources><string name="greeting">Hallo %1$s</string></resources>', encoding="utf-8"
            )

    def check_strings(self):
        return subprocess.run(
            [sys.executable, str(SCRIPT)], cwd=self.root, capture_output=True, text=True, check=False
        )

    def test_partial_german_resources_are_allowed(self):
        result = self.check_strings()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_unknown_german_key_is_reported(self):
        (self.root / "app/src/main/res/values-de/strings.xml").write_text(
            '<resources><string name="unknown">Hallo</string></resources>', encoding="utf-8"
        )
        result = self.check_strings()
        self.assertEqual(result.returncode, 1)
        self.assertIn("app: only in values-de: unknown", result.stdout)

    def test_mismatched_german_placeholder_is_reported(self):
        (self.root / "app/src/main/res/values-de/strings.xml").write_text(
            '<resources><string name="greeting">Hallo %1$d</string></resources>', encoding="utf-8"
        )
        result = self.check_strings()
        self.assertEqual(result.returncode, 1)
        self.assertIn("app: German placeholders differ in greeting", result.stdout)


if __name__ == "__main__":
    unittest.main()
