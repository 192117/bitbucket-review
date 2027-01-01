"""Package the Chromium extension offline. Requires Python 3 and node --check."""
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import zipfile
import zlib

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"
DIST = ROOT / "dist"
SCRIPTS = ("ui", "patch", "api", "progress", "tree", "diff", "feed", "actions", "search", "review", "main")
STYLES = ("main", "tree", "diff")
ICONS = {str(n): f"icon{n}.png" for n in (16, 32, 48, 128)}


def icon(size):
    """Blue rounded tile with two diff columns, rasterized at 4x per axis."""
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    scan = bytearray()
    step = 16 / (size * 4)
    for row in range(size):
        scan.append(0)
        for col in range(size):
            covered = ink = 0
            for iy in range(4):
                y = (row * 4 + iy + .5) * step - 8
                for ix in range(4):
                    x = (col * 4 + ix + .5) * step - 8
                    if max(0, abs(x) - 4.5) ** 2 + max(0, abs(y) - 4.5) ** 2 > 3.5 ** 2:
                        continue
                    covered += 1
                    if ((1.75 <= abs(x) <= 6.25 and abs(y) < .75)
                            or (abs(x - 4) < .75 and abs(y) < 2.25)):
                        ink += 1
                    elif abs(x) < .5 and abs(y) < 5.25:
                        ink += .65
            t = row / (size - 1)
            for color in (45 - 24 * t, 122 - 44 * t, 242 - 48 * t):
                scan.append(round(color + (255 - color) * ink / max(1, covered)))
            scan.append(round(255 * covered / 16))
    header = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(scan, 9)) + chunk(b"IEND", b"")


def bundle():
    css = "\n".join((SRC / (name + ".css")).read_text(encoding="utf-8") for name in STYLES)
    js = "\n".join((SRC / (name + ".js")).read_text(encoding="utf-8") for name in SCRIPTS)
    return ("(async () => {\n'use strict';\n"
            "if (window !== window.top || location.protocol !== 'https:') return;\n"
            "const {serverOrigin} = await chrome.storage.local.get('serverOrigin');\n"
            "if (serverOrigin !== location.origin || globalThis.__bbrInstalled) return;\n"
            "globalThis.BBR = {styles: " + json.dumps(css, ensure_ascii=False) + "};\n"
            + js + "\n})();\n").encode("utf-8")


def archive(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as out:
        for name, data in sorted(files.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            out.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    return buf.getvalue()


def build():
    files = {name: (SRC / name).read_bytes() for name in ("manifest.json", "popup.html", "popup.js", "worker.js")}
    manifest = json.loads(files["manifest.json"])
    version = manifest["version"]
    if not re.fullmatch(r"\d+(?:\.\d+){0,3}", version) or manifest["manifest_version"] != 3:
        raise SystemExit("Unexpected manifest version")
    if (manifest.get("optional_host_permissions") != ["https://*/*"]
            or "host_permissions" in manifest or "content_scripts" in manifest
            or sorted(manifest.get("permissions", [])) != ["scripting", "storage"]):
        raise SystemExit("Expected optional HTTPS access without a preset server")
    if (manifest["icons"] != ICONS or manifest["background"]["service_worker"] != "worker.js"
            or manifest["action"]["default_popup"] != "popup.html"):
        raise SystemExit("Manifest and packaging inputs disagree")
    files["changes.js"] = bundle()
    files["worker.js"] = (SRC / "diagnostics.js").read_bytes() + b"\n" + files["worker.js"]
    for script in ("worker.js", "popup.js"):
        files[script] = (SRC / "server.js").read_bytes() + b"\n" + files[script]
    # Runtime server names must come from the user's selection, never a build input.
    for name, data in files.items():
        allowed = {b"http://www.w3.org"}
        if name == "popup.html":
            allowed.add(b"https://bitbucket.example.org")
        if name == "popup.js":
            # Only the manual version check and the project's release link are external.
            data = data.replace(b"'https://192117.github.io/bitbucket-review/browser.json'", b"")
            data = data.replace(b"'https://github.com/192117/bitbucket-review/releases'", b"")
        if name == "manifest.json":
            allowed.add(b"https://*")
        if set(re.findall(rb"(?:https?|ssh)://[a-z0-9._*:-]+", data, re.I)) - allowed:
            raise SystemExit(f"Unexpected embedded host in {name}")
        if any(marker in data for marker in (b"example.invalid", b"localhost", b"127.0.0.1", b"/Users/", b"sourceMappingURL=")):
            raise SystemExit(f"Unexpected development reference in {name}")
    files.update({name: icon(int(size)) for size, name in ICONS.items()})

    name = f"BitbucketReview-{version}"
    folder = DIST / name
    package = DIST / (name + ".zip")
    link = ROOT / package.name
    if (link.exists() or link.is_symlink()) and (
        not link.is_symlink() or link.readlink() != package.relative_to(ROOT)
    ):
        raise SystemExit(f"Unexpected existing file at {link}")
    if DIST.is_symlink() or folder.is_symlink() or (folder.exists() and any(
        p.name not in files and p.name != ".DS_Store" for p in folder.iterdir()
    )):
        raise SystemExit(f"Unexpected content at {folder}")

    DIST.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=DIST) as temp:
        stage = Path(temp)
        for filename, data in files.items():
            path = stage / filename
            path.write_bytes(data)
            if path.suffix == ".js":
                subprocess.run(["node", "--check", str(path)], check=True)
        data = archive(files)
        if data != archive(files):
            raise SystemExit("Reproducibility check failed")
        with zipfile.ZipFile(io.BytesIO(data)) as check:
            if check.testzip() or check.namelist() != sorted(files) or any(
                check.read(key) != original for key, original in files.items()
            ):
                raise SystemExit("ZIP content check failed")
        (stage / package.name).write_bytes(data)
        folder.mkdir(exist_ok=True)
        for filename in files:
            (stage / filename).replace(folder / filename)
        (stage / package.name).replace(package)
    if not link.is_symlink():
        link.symlink_to(package.relative_to(ROOT))
    print("Unpacked", folder)
    print("Archive", package, f"({len(data)} bytes, {len(files)} entries)")
    print("SHA256", hashlib.sha256(data).hexdigest())


if __name__ == "__main__":
    build()
