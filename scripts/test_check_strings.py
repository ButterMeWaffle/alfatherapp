import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPT = pathlib.Path(__file__).with_name("check_strings.py").resolve()


class CheckStringsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = pathlib.Path(self.tmp.name)
        for module in ("app", "wear"):
            res = self.root / module / "src/main/res"
            for locale in ("values", "values-es"):
                (res / locale).mkdir(parents=True)
            (res / "values/strings.xml").write_text(
                '<resources><string name="app_name" translatable="false">AllFather</string>'
                '<string name="greeting">Hello</string></resources>', encoding="utf-8"
            )
            (res / "values-es/strings.xml").write_text(
                '<resources><string name="greeting">Hola</string></resources>', encoding="utf-8"
            )

    def check_strings(self):
        return subprocess.run(
            [sys.executable, str(SCRIPT)], cwd=self.root, capture_output=True, text=True, check=False
        )

    def test_nontranslatable_string_may_be_missing_from_spanish(self):
        result = self.check_strings()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_missing_translatable_string_is_still_reported(self):
        (self.root / "app/src/main/res/values-es/strings.xml").write_text(
            "<resources></resources>", encoding="utf-8"
        )
        result = self.check_strings()
        self.assertEqual(result.returncode, 1)
        self.assertIn("app: missing in values-es: greeting", result.stdout)
        self.assertNotIn("missing in values-es: app_name", result.stdout)


if __name__ == "__main__":
    unittest.main()
