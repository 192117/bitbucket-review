"""Check all PyCharm launcher formats on each host before downloading the IDE."""
from pathlib import Path
import runpy
import tempfile
import unittest


launch_arguments = runpy.run_path(str(Path(__file__).with_name("test-ide.py")))["launch_arguments"]


class LauncherTest(unittest.TestCase):
    def test_platform_paths(self):
        with tempfile.TemporaryDirectory() as folder:
            ide = Path(folder) / "PyCharm IDE"
            library = ide / "lib" / "nio-fs.jar"
            library.parent.mkdir(parents=True)
            library.touch()
            for macro in ("%IDE_HOME%", "$IDE_HOME", "$APP_PACKAGE/Contents", "$IDE_HOME/Contents"):
                with self.subTest(macro=macro):
                    options = launch_arguments(ide, [
                        f"-Xbootclasspath/a:{macro}/lib/nio-fs.jar",
                        f"-Djna.boot.library.path={macro}/lib/jna",
                        "-Didea.paths.selector=PyCharm", "-Dsplash=true", "-ea",
                    ])
                    self.assertEqual(options, [
                        f"-Xbootclasspath/a:{library.as_posix()}",
                        f"-Djna.boot.library.path={ide.as_posix()}/lib/jna", "-ea",
                    ])

    def test_missing_jar_reports_its_path(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(SystemExit, "Missing PyCharm boot library .*nio-fs.jar"):
                launch_arguments(Path(folder), ["-Xbootclasspath/a:%IDE_HOME%/lib/nio-fs.jar"])


if __name__ == "__main__":
    unittest.main()
