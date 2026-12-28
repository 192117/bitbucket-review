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
    # The Gradle JVM and the target IDE need not use the same Java version.
    if sys.platform == "darwin":
        jdk = Path("/Applications/PyCharm.app/Contents/jbr/Contents/Home")
        if (jdk / "bin/javac").is_file() and 'JAVA_VERSION="25' in (jdk / "release").read_text():
            env.setdefault("JAVA_HOME", str(jdk))
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([str(wrapper), *args], env=env, cwd=ROOT, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--https", action="store_true", help="Include the loopback HTTPS test")
    args = parser.parse_args()
    gradle("test", "checkArchive", *([] if args.https else ["-PskipHttps=true"]))
