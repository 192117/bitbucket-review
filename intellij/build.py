"""Build the local PyCharm plugin from the installed SDK. No dependency downloads."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent
IDE = Path(os.environ.get("PYCHARM_HOME", "/Applications/PyCharm.app/Contents")).resolve()
BIN = IDE / "jbr/Contents/Home/bin"
RESOURCES = ROOT / "src/main/resources"
PLUGIN = ET.parse(RESOURCES / "META-INF/plugin.xml").getroot()
ARCHIVE = f"BitbucketReview-{PLUGIN.findtext('version')}.zip"
JAR = "BitbucketReview/lib/bitbucket-review.jar"
CP = os.pathsep.join(str(IDE / directory / "*") for directory in (
    "lib", "plugins/vcs-git/lib", "plugins/vcs-git/lib/modules",
    "plugins/platform-vcs-plugin/lib", "plugins/platform-vcs-plugin/lib/modules"))


def pack(entries):
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as archive:
        for name, value in sorted(entries.items()):
            item = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            item.external_attr = 0o100644 << 16
            archive.writestr(item, value, compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(data) as archive:
        if archive.testzip() is not None:
            raise RuntimeError("CRC mismatch in plugin package")
    return data.getvalue()


def compile_sources(source, output, cp):
    files = sorted((ROOT / "src" / source / "java").rglob("*.java"))
    subprocess.run([BIN / "javac", "-proc:none", "-encoding", "UTF-8", "-classpath", cp,
                    "-d", output, *files], check=True)
    return files


def build(work, https):
    info = json.loads((IDE / "Resources/product-info.json").read_text())
    print("Building with", info["name"], info["version"], info["buildNumber"], flush=True)
    if not info["buildNumber"].startswith("263."):
        raise SystemExit("Set PYCHARM_HOME to the Contents directory of PyCharm 2026.3.2")
    classes = work / "classes"
    compile_sources("main", classes, CP)
    entries = {p.relative_to(classes).as_posix(): p.read_bytes() for p in classes.rglob("*.class")}
    # Package only the plugin metadata and artwork, never local files in the resources tree.
    for name in ("META-INF/plugin.xml", "META-INF/pluginIcon.svg", "icons/bitbucketReview.svg"):
        entries[name] = (RESOURCES / name).read_bytes()
    allowed = {b"http://www.w3.org", b"https://git-lfs.github.com", b"https://bitbucket.example.org"}
    for name, data in entries.items():
        if set(re.findall(rb"(?:https?|ssh)://[a-z0-9._*:-]+", data, re.I)) - allowed:
            raise SystemExit(f"Unexpected embedded host in {name}")
    for tag in PLUGIN.iter():
        for key in ("class", "factoryClass", "implementation", "instance", "icon"):
            if name := tag.get(key):
                path = name.lstrip("/") if key == "icon" else name.replace(".", "/") + ".class"
                if path not in entries:
                    raise RuntimeError("Missing plugin entry " + path)
    jar = pack(entries)
    sdk_cp = os.pathsep.join([str(work / "plugin.jar"), CP])
    (work / "plugin.jar").write_bytes(jar)
    tests = work / "tests"
    sources = compile_sources("test", tests, sdk_cp)
    for path in sources:
        if not path.stem.endswith("Test") or (path.stem == "ApiTest" and not https):
            continue
        subprocess.run([BIN / "java", "-ea", "-Xverify:all", "-Djava.awt.headless=true",
                        "-Dreview.fixtures=" + str(ROOT.parent / "shared/fixtures"),
                        "-Djava.io.tmpdir=" + str(work), "-cp", os.pathsep.join([str(tests), sdk_cp]),
                        "dev.bbreview." + path.stem], check=True, timeout=90, cwd=work)
    if not https:
        print("Loopback HTTPS suite skipped. Use --https to include ApiTest.")
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)
    output = work / ARCHIVE
    output.write_bytes(pack({JAR: jar}))
    print("SHA256", hashlib.sha256(output.read_bytes()).hexdigest())
    output.replace(dist / ARCHIVE)
    print(dist / ARCHIVE)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--https", action="store_true", help="Also test against an isolated HTTPS server on 127.0.0.1")
    args = parser.parse_args()
    base = ROOT / "build"
    base.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as folder:
        build(Path(folder), args.https)
