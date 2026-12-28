"""Prepare tested archives and generate both update feeds from stable GitHub Releases."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
REPO = "https://github.com/" + os.environ.get("GITHUB_REPOSITORY", "192117/bitbucket-review")
CLIENTS = {"intellij": "PyCharm", "browser": "Browser"}
TAG = re.compile(r"(intellij|browser)-v((?:0|[1-9][0-9]{0,4})(?:\.(?:0|[1-9][0-9]{0,4})){2})")


def parse(tag):
    match = TAG.fullmatch(tag)
    if not match:
        raise ValueError(f"Invalid release tag {tag}")
    client, version = match.groups()
    if version == "0.0.0" or max(map(int, version.split("."))) > 65535:
        raise ValueError(f"Invalid version {version}")
    return client, version


def filename(tag):
    client, version = parse(tag)
    return f"BitbucketReview-{CLIENTS[client]}-{version}.zip"


def checksum(path):
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return f"{digest}  {path.name}\n"


def inspect_zip(tag, path):
    client, version = parse(tag)
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() or len(set(archive.namelist())) != len(archive.namelist()):
            raise ValueError("Invalid archive")
        if client == "browser":
            manifest = json.loads(archive.read("manifest.json"))
            if (manifest.get("version") != version or manifest.get("manifest_version") != 3
                    or manifest.get("name") != "Bitbucket Review · Changes"):
                raise ValueError("Unexpected browser manifest")
            return
        files = [entry for entry in archive.infolist() if not entry.is_dir()]
        if len(files) != 1 or files[0].filename != f"BitbucketReview/lib/BitbucketReview-{version}.jar":
            raise ValueError("Unexpected PyCharm distribution")
        with zipfile.ZipFile(io.BytesIO(archive.read(files[0]))) as jar:
            xml = ET.fromstring(jar.read("META-INF/plugin.xml"))
    if xml.findtext("id") != "dev.bbreview" or xml.findtext("version") != version:
        raise ValueError("Plugin identity or version differs from release tag")
    bounds = xml.find("idea-version")
    if bounds is None or not bounds.get("since-build") or not bounds.get("until-build"):
        raise ValueError("Missing compatibility bounds")
    return xml


def notes(client, version):
    sections = []
    for language, suffix in (("English", ""), ("Русский", ".ru")):
        title = "Браузер" if suffix and client == "browser" else CLIENTS[client]
        text = (ROOT / f"CHANGELOG{suffix}.md").read_text(encoding="utf-8")
        heading = f"\n## {title} · {version}\n"
        if text.count(heading) != 1:
            raise ValueError(f"Expected a single {language} changelog entry for {title} {version}")
        body = text.split(heading)[1].split("\n## ")[0].strip()
        if not body:
            raise ValueError("Empty changelog entry")
        sections.append(f"## {language}\n\n{body}")
    return "\n\n".join(sections) + "\n"


def prepare(client):
    root = ROOT / client
    if client == "browser":
        version = json.loads((root / "src/manifest.json").read_bytes())["version"]
    else:
        version = ET.parse(root / "src/main/resources/META-INF/plugin.xml").findtext("version")
    tag = f"{client}-v{version}"
    name = filename(tag)
    if os.environ.get("GITHUB_REF_TYPE") == "tag" and os.environ.get("GITHUB_REF_NAME") != tag:
        raise ValueError(f"Expected tag {tag}")
    source = root / "dist" / f"BitbucketReview-{version}.zip"
    inspect_zip(tag, source)
    destination = BUILD / "release" / client
    destination.mkdir(parents=True, exist_ok=True)
    package = destination / name
    shutil.copyfile(source, package)
    (destination / (name + ".sha256")).write_text(checksum(package), encoding="ascii", newline="\n")
    (destination / "notes.md").write_text(notes(client, version), encoding="utf-8")
    print(f"{tag} · {package}")
    return tag, package


def latest(tags):
    selected = {}
    for tag in tags:
        try:
            client, version = parse(tag)
        except ValueError:
            continue
        key = tuple(map(int, version.split(".")))
        if client not in selected or key > selected[client][0]:
            selected[client] = (key, tag)
    if not selected:
        raise ValueError("No stable releases found")
    return [value[1] for value in selected.values()]


def github_assets(folder):
    # Read all pages. The two products can ship in either order.
    result = subprocess.check_output([
        "gh", "api", "--paginate", "repos/{owner}/{repo}/releases?per_page=100",
        "--jq", ".[] | select(.draft == false and .prerelease == false) | .tag_name"
    ], text=True)
    tags = result.splitlines()
    if os.environ.get("GITHUB_REF_TYPE") == "tag" and os.environ["GITHUB_REF_NAME"] not in tags:
        raise ValueError("The new release is not visible yet. Retry Pages from main.")
    for tag in latest(tags):
        name = filename(tag)
        subprocess.run(["gh", "release", "download", tag, "--dir", folder,
                        "--pattern", name, "--pattern", name + ".sha256"], check=True)
        yield tag, folder / name


def pages(assets, site):
    links = []
    for tag, package in sorted(assets):
        client, version = parse(tag)
        if package.name != filename(tag) or package.with_suffix(".zip.sha256").read_text() != checksum(package):
            raise ValueError(f"Invalid checksum for {tag}")
        descriptor = inspect_zip(tag, package)
        url = f"{REPO}/releases/download/{tag}/{package.name}"
        if client == "browser":
            (site / "browser.json").write_text(json.dumps({"version": version}) + "\n", encoding="utf-8")
        else:
            plugins = ET.Element("plugins")
            plugin = ET.SubElement(plugins, "plugin", id=descriptor.findtext("id"), version=version, url=url)
            for key in ("idea-version", "name", "description", "change-notes", "depends"):
                for item in descriptor.findall(key):
                    if key != "depends" or item.get("optional") != "true":
                        ET.SubElement(plugin, key, item.attrib).text = item.text
            ET.indent(plugins)
            ET.ElementTree(plugins).write(site / "updatePlugins.xml", encoding="utf-8", xml_declaration=True)
        feed = ' · <a href="updatePlugins.xml">PyCharm repository</a>' if client == "intellij" else ""
        links.append(f'<section><h2>{CLIENTS[client]} <small>{version}</small></h2>'
                     f'<a class="zip" href="{url}">Download ZIP ↓</a> '
                     f'<a href="{REPO}/releases/tag/{tag}">Release notes</a> · '
                     f'<a href="{url}.sha256">SHA-256</a>{feed}</section>')
    template = Path(__file__).with_name("downloads.html").read_text(encoding="utf-8")
    (site / "index.html").write_text(template.replace("{{downloads}}", "\n".join(links)).replace("{{repo}}", REPO),
                                     encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task", choices=[*CLIENTS, "preview", "pages"])
    task = parser.parse_args().task
    if task in CLIENTS:
        prepare(task)
    else:
        # Keep local previews out of the directory uploaded by Actions.
        site = BUILD / task
        # A deploy must never pick up stale files left behind in the workspace.
        site.mkdir(parents=True, exist_ok=task == "preview")
        with tempfile.TemporaryDirectory() as temp:
            assets = (prepare(c) for c in CLIENTS) if task == "preview" else github_assets(Path(temp))
            pages(assets, site)
        print(site)
