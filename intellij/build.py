"""Compatibility entry point. Gradle owns compilation, dependencies, tests and packaging."""
from pathlib import Path
import argparse
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
VERSION = ET.parse(ROOT / "src/main/resources/META-INF/plugin.xml").findtext("version")
ARCHIVE = f"BitbucketReview-{VERSION}.zip"


def gradle(*args):
    env = os.environ.copy()
    env.setdefault("GRADLE_USER_HOME", str(ROOT / ".gradle/local"))
    if sys.platform == "darwin" and "PYCHARM_HOME" not in env:
        default = Path("/Applications/PyCharm.app/Contents")
        if default.is_dir():
            env["PYCHARM_HOME"] = str(default)
    if "PYCHARM_HOME" in env:
        base = Path(env["PYCHARM_HOME"])
        for jdk in (base / "jbr/Contents/Home", base / "jbr"):
            if (jdk / "bin").is_dir():
                env.setdefault("JAVA_HOME", str(jdk))
                break
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([str(wrapper), *args], env=env, cwd=ROOT, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--https", action="store_true", help="Include the loopback HTTPS test")
    args = parser.parse_args()
    gradle("test", "checkArchive", *([] if args.https else ["-PskipHttps=true"]))
