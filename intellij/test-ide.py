"""Run a local headless smoke test of the packaged plugin in a disposable PyCharm profile."""
import argparse
import hashlib
import io
from itertools import product
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

sys.dont_write_bytecode = True
from build import ARCHIVE, ROOT, VERSION, gradle


def checked_jar(distribution, require_current=True):
    """Only allow the distributable plugin JAR, resources and production classes."""
    with zipfile.ZipFile(distribution) as outer:
        entries = [item for item in outer.infolist() if not item.is_dir()]
        if len(entries) != 1 or not re.fullmatch(r"BitbucketReview/lib/[A-Za-z0-9._-]+\.jar", entries[0].filename):
            raise ValueError(f"Unexpected distribution entries: {entries}")
        data = outer.read(entries[0])
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
        names = set(jar.namelist())
        if len(names) != len(jar.infolist()) or jar.testzip() is not None:
            raise ValueError("Duplicate or corrupt plugin entries")
        expected = {"META-INF/plugin.xml", "META-INF/pluginIcon.svg", "icons/bitbucketReview.svg"}
        if require_current or "META-INF/LICENSE" in names:
            expected.add("META-INF/LICENSE")
        if require_current or "META-INF/vcs.xml" in names:
            expected.add("META-INF/vcs.xml")
        if require_current or "META-INF/mcp.xml" in names:
            expected.update({"META-INF/mcp.xml", "META-INF/BitbucketReview.kotlin_module"})
        if not expected.issubset(names):
            raise ValueError("Missing resources")
        plugin = ET.fromstring(jar.read("META-INF/plugin.xml"))
        if plugin.findtext("id") != "dev.bbreview" or (require_current and plugin.findtext("version") != VERSION):
            raise ValueError("Unexpected plugin identity or version")
        if require_current and plugin.find("idea-version").attrib != {"since-build": "251.23774.444", "until-build": "263.*"}:
            raise ValueError("Unexpected PyCharm compatibility range")
        descriptors = [plugin]
        if require_current:
            dependency = plugin.find("depends[@config-file='mcp.xml']")
            if dependency is None or dependency.text != "com.intellij.mcpServer" or dependency.get("optional") != "true":
                raise ValueError("MCP must stay optional")
            descriptors.append(ET.fromstring(jar.read("META-INF/mcp.xml")))
            if descriptors[1].find("./extensions/mcpServer.mcpToolset") is None:
                raise ValueError("Missing JetBrains MCP toolset")
        for tag in (node for descriptor in descriptors for node in descriptor.iter()):
            for key in ("class", "factoryClass", "implementation", "instance", "icon"):
                if value := tag.get(key):
                    entry = value.removeprefix("/") if key == "icon" else value.replace(".", "/") + ".class"
                    if entry not in names:
                        raise ValueError("Missing plugin entry " + entry)
        for name in names - expected - {"META-INF/MANIFEST.MF"}:
            if name.endswith("/"):
                continue
            if not name.startswith("dev/bbreview/") or not name.endswith(".class"):
                raise ValueError("Unexpected file " + name)
            if require_current and jar.read(name)[:8] != bytes.fromhex("cafebabe00000041"):
                raise ValueError("Expected Java 21 bytecode in " + name)
            source = name[:-6].split("$")[0] + ".java"
            if (ROOT / "src/test/java" / source).exists():
                raise ValueError("Test code in distributable " + name)
        allowed = {b"http://www.w3.org", b"https://git-lfs.github.com", b"https://bitbucket.example.org"}
        for name in names:
            if set(re.findall(rb"(?:https?|ssh)://[a-z0-9._*:-]+", jar.read(name), re.I)) - allowed:
                raise ValueError("Unexpected embedded host in " + name)
    return PurePosixPath(entries[0].filename).name, data


def launch_arguments(ide, arguments):
    # product-info.json uses launcher macros. Java reads our @file without a shell.
    home = ide.as_posix()
    options = []
    for arg in arguments:
        if arg.startswith(("-Dsplash=", "-Didea.paths.selector=")):
            continue
        arg = (arg.replace("$APP_PACKAGE/Contents", home).replace("$IDE_HOME/Contents", home)
               .replace("$IDE_HOME", home).replace("%IDE_HOME%", home))
        if arg.startswith("-Xbootclasspath/a:"):
            for entry in arg.removeprefix("-Xbootclasspath/a:").split(os.pathsep):
                if not Path(entry).is_file():
                    raise SystemExit(f"Missing PyCharm boot library {entry} (IDE home {home})")
        options.append(arg)
    return options


def run(work, viewers, https, visual=None):
    info_dir = IDE / "Resources" if (IDE / "Resources/product-info.json").exists() else IDE
    info = json.loads((info_dir / "product-info.json").read_text(encoding="utf-8"))
    print(f"Testing {info['name']} {info['version']} ({info['buildNumber']})", flush=True)
    os_name = {"darwin": "macOS", "win32": "Windows", "linux": "Linux"}[sys.platform]
    launch = next(item for item in info["launch"] if item["os"] == os_name and item.get("javaExecutablePath"))
    java = (info_dir / launch["javaExecutablePath"]).resolve()
    boot = [IDE / "lib" / jar for jar in launch["bootClassPathJarNames"]]
    missing = [jar.name for jar in boot if not jar.is_file()]
    if missing:
        raise SystemExit(f"Missing PyCharm libraries in {IDE / 'lib'}: {', '.join(missing)}")
    cp = os.pathsep.join(map(str, boot))
    launch_options = launch_arguments(IDE, launch["additionalJvmArguments"])
    for folder in ("config", "system", "plugins", "log", "tmp", "home", "classes", "project"):
        (work / folder).mkdir()
    env = {k: os.environ[k] for k in ("PATH", "SystemRoot", "COMSPEC", "PATHEXT", "WINDIR", "SystemDrive") if k in os.environ}
    env.update(HOME=str(work / "home"), USERPROFILE=str(work / "home"), LANG="en_US.UTF-8",
               TMPDIR=str(work / "tmp"), TEMP=str(work / "tmp"), TMP=str(work / "tmp"),
               GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT="0")
    distribution = visual.archive if visual and visual.archive else ROOT / "dist" / ARCHIVE
    plugin_lib = work / "plugins/BitbucketReview/lib"
    plugin_lib.mkdir(parents=True)
    jar_name, jar_bytes = checked_jar(distribution, not (visual and visual.archive))
    (plugin_lib / jar_name).write_bytes(jar_bytes)
    compiled = ROOT / "build/classes/java/test"
    shutil.copyfile(compiled / "Probe.class", work / "classes/Probe.class")
    if not viewers:
        # Chrome DevTools Connect requires MCP Server in PyCharm 2026.3.
        (work / "config/disabled_plugins.txt").write_text("com.intellij.mcpServer\ncom.intellij.chromeConnect\n")
    else:
        (work / "config/disabled_plugins.txt").write_text("org.jetbrains.plugins.github\norg.jetbrains.plugins.gitlab\n")
        # Only the temporary copy gets a test JAR. Production classes come from the packaged ZIP.
        with zipfile.ZipFile(plugin_lib / "test-fixtures.jar", "w") as fixture:
            for path in (compiled / "dev/bbreview").glob("*.class"):
                fixture.write(path, path.relative_to(compiled))

    options = (info_dir / launch["vmOptionsFilePath"]).read_text(encoding="utf-8").splitlines()
    options = [a for a in options if a.startswith("-") and not a.startswith(("-javaagent:", "-agentpath:"))]
    options += launch_options
    options += [f"-Didea.{d}.path={work / d}" for d in ("config", "system", "plugins", "log")]
    options += [f"-Didea.home.path={IDE}", f"-Duser.home={work / 'home'}", f"-Djava.io.tmpdir={work / 'tmp'}",
                "-XX:ActiveProcessorCount=2", "-Djava.awt.headless=true", "-Didea.force.headless=true",
                "-Duser.timezone=GMT+02:00", "-Duser.language=en", "-Duser.country=US", "-Dsplash=false",
                "-Didea.filewatcher.disabled=true", "-Dide.browser.jcef.enabled=false",
                "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=1", "-Dhttps.proxyHost=127.0.0.1", "-Dhttps.proxyPort=1"]
    if visual:
        profile = f"{visual.theme}-{'compact' if visual.compact else 'normal'}-{visual.scale}"
        output = ROOT / "build" / "visual" / distribution.stem / profile
        capture = work / "capture"
        capture.mkdir()
        options += ["-Dreview.preview=" + str(capture), "-Dreview.theme=" + visual.theme,
                    "-Dreview.compact=" + str(visual.compact).lower(), "-Dreview.scale=" + str(visual.scale / 100)]
    elif viewers:
        options.append("-Dreview.preview=" + str(ROOT / "build/smoke"))
    # On Windows the PyCharm boot classpath alone can exceed the process command line limit.
    args_file = work / "java.args"
    args_file.write_text("\n".join(json.dumps(a, ensure_ascii=False) for a in
        [*options, "-cp", cp + os.pathsep + str(work / "classes"), "Probe"]), encoding="utf-8")
    cmd = [java, "@" + str(args_file)]
    if viewers:
        cmd.append("viewers")
        if https:
            cmd.append("https")
    process = subprocess.run(cmd, cwd=work, env=env, timeout=180, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, encoding="utf-8", errors="replace")
    failed = process.returncode or "BBREVIEW_SMOKE_OK" not in process.stdout or "ERROR:" in process.stdout
    if not (visual and visual.archive):
        expect_mcp = viewers and int(info["buildNumber"].split(".")[0]) >= 252
        if expect_mcp != ("BBREVIEW_MCP_OK" in process.stdout):
            print(f"Expected JetBrains MCP tools enabled: {expect_mcp}", flush=True)
            failed = True
    if not visual or failed:
        print(process.stdout, end="", flush=True)
    if failed:
        raise SystemExit("Headless smoke test failed")
    if visual:
        files = sorted(capture.glob("*.png"))
        expected = {f"{panel}-{w}" for panel in ("list", "detail", "writer") for w in (280,360,480,640)}
        expected.update(("settings", "account", "publish", "empty", "error", "pending", "reply-text-360",
                         "resolved-480", "timeline", "diff-thread-narrow", "diff-unified", "diff-toolbar", "file-comment", "file-comment-empty"))
        if info["buildNumber"] == "251.23774.444":
            # The first 251 build uses the single-file editor instead of the affected combined toolbar.
            expected.remove("diff-thread-narrow")
        missing = expected.difference(p.stem for p in files)
        if missing:
            raise SystemExit(f"{profile} missing screenshots: {missing}")
        output.mkdir(exist_ok=True, parents=True)
        for file in files:
            file.replace(output / file.name)
        summary = next(line for line in process.stdout.splitlines() if line.startswith("Visual check "))
        (output / "profile.log").write_text(process.stdout, encoding="utf-8")
        print(f"{profile} · {len(files)} PNG · {summary}", flush=True)
        return profile, len(files)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-only", action="store_true", help="Only load the unmodified ZIP and check extensions")
    parser.add_argument("--https", action="store_true", help="Include the isolated HTTPS test in the plugin class loader")
    parser.add_argument("--matrix", action="store_true", help="Render 12 isolated combinations of theme, density and scale")
    parser.add_argument("--theme", choices=("light", "dark"), help="Capture actual Swing panels with an IDE theme")
    parser.add_argument("--compact", action="store_true", help="Enable Compact Mode for visual capture")
    parser.add_argument("--scale", type=int, default=100, choices=(100,125,150))
    parser.add_argument("--archive", type=Path, help="Local baseline distribution for visual capture")
    parser.add_argument("--check-archive", action="store_true")
    args = parser.parse_args()
    if args.check_archive:
        artifact = ROOT / "dist" / ARCHIVE
        checked_jar(artifact)
        print(artifact, "SHA256", hashlib.sha256(artifact.read_bytes()).hexdigest())
        raise SystemExit(0)
    if not os.environ.get("BBREVIEW_SDK"):
        gradle("prepareProbe")
        IDE = Path((ROOT / "build/probe-sdk.txt").read_text(encoding="utf-8"))
    else:
        IDE = Path(os.environ["BBREVIEW_SDK"])
    if args.matrix and (args.theme or args.base_only or args.https or args.compact or args.scale != 100):
        parser.error("--matrix runs separate visual profiles and only accepts --archive")
    if args.theme and args.base_only:
        parser.error("--theme requires the fixtures")
    if not args.theme and not args.matrix and (args.compact or args.archive or args.scale != 100):
        parser.error("Use --theme for a visual profile")
    base = ROOT / "build/smoke"
    base.mkdir(exist_ok=True, parents=True)
    if args.matrix:
        distribution = args.archive or ROOT / "dist" / ARCHIVE
        sha = hashlib.sha256(distribution.read_bytes()).hexdigest()

        def capture_profile(profile):
            theme, compact, scale = profile
            options = argparse.Namespace(theme=theme, compact=compact, scale=scale, archive=args.archive)
            with tempfile.TemporaryDirectory(dir=base) as folder:
                return run(Path(folder), True, False, options)

        # Render one IDE at a time so a local matrix leaves room for the developer's IDE.
        results = dict(map(capture_profile, product(("dark","light"), (False,True), (100,125,150))))
        if sha != hashlib.sha256(distribution.read_bytes()).hexdigest():
            raise SystemExit("The distribution changed during capture")
        report = ROOT / "build" / "visual" / distribution.stem / "matrix.json"
        report.write_text(json.dumps({"zip":distribution.name,"sha256":sha,"profiles":results}, indent=2)+"\n")
        print(f"{sum(results.values())} PNG · {report}")
        raise SystemExit(0)

    for viewers in ([True] if args.theme else [False] if args.base_only else [False, True]):
        with tempfile.TemporaryDirectory(dir=base) as folder:
            run(Path(folder), viewers, args.https, args if args.theme else None)
