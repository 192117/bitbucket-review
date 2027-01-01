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
import time
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
REPO = "https://github.com/" + os.environ.get("GITHUB_REPOSITORY", "192117/bitbucket-review")
CLIENTS = {"intellij": "PyCharm", "browser": "Browser", "vscode": "VS Code"}
ARTIFACTS = {"intellij": "BitbucketReview-ubuntu-24.04", "browser": "BitbucketReview-browser",
             "vscode": "BitbucketReview-vscode"}
TAG = re.compile(r"(intellij|browser|vscode)-v((?:0|[1-9][0-9]{0,4})(?:\.(?:0|[1-9][0-9]{0,4})){2})")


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
    if client == "vscode":
        return f"BitbucketReview-VSCode-{version}.vsix"
    return f"BitbucketReview-{CLIENTS[client]}-{version}.zip"


def checksum(path):
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return f"{digest}  {path.name}\n"


def inspect_zip(tag, path, *, expected_license=None):
    def check_license(archive, name):
        if expected_license is not None and (name not in archive.namelist() or archive.read(name) != expected_license):
            raise ValueError(f"Missing or incorrect license in {name}")

    client, version = parse(tag)
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() or len(set(archive.namelist())) != len(archive.namelist()):
            raise ValueError("Invalid archive")
        if client == "vscode":
            check_license(archive, "extension/LICENSE.txt")
            manifest = json.loads(archive.read("extension/package.json"))
            identity = ET.fromstring(archive.read("extension.vsixmanifest")).find("./{*}Metadata/{*}Identity")
            expected = ("192117", "bitbucket-review", version)
            if identity is None or (identity.get("Publisher"), identity.get("Id"), identity.get("Version")) != expected:
                raise ValueError("Unexpected VSIX identity")
            if (manifest.get("publisher"), manifest.get("name"), manifest.get("version")) != expected:
                raise ValueError("Unexpected VSIX package.json")
            if manifest.get("main") != "./out/extension.js" or "extension/out/extension.js" not in archive.namelist():
                raise ValueError("Unexpected VSIX entry point")
            return
        if client == "browser":
            check_license(archive, "LICENSE")
            manifest = json.loads(archive.read("manifest.json"))
            if (manifest.get("version") != version or manifest.get("manifest_version") != 3
                    or manifest.get("name") != "Bitbucket Review · Changes"):
                raise ValueError("Unexpected browser manifest")
            return
        files = [entry for entry in archive.infolist() if not entry.is_dir()]
        if len(files) != 1 or files[0].filename != f"BitbucketReview/lib/BitbucketReview-{version}.jar":
            raise ValueError("Unexpected PyCharm distribution")
        with zipfile.ZipFile(io.BytesIO(archive.read(files[0]))) as jar:
            check_license(jar, "META-INF/LICENSE")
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


def client_tag(client):
    root = ROOT / client
    if client == "browser":
        version = json.loads((root / "src/manifest.json").read_bytes())["version"]
    elif client == "vscode":
        version = json.loads((root / "package.json").read_bytes())["version"]
    else:
        version = ET.parse(root / "src/main/resources/META-INF/plugin.xml").findtext("version")
    tag = f"{client}-v{version}"
    if os.environ.get("GITHUB_REF_TYPE") == "tag" and os.environ.get("GITHUB_REF_NAME") != tag:
        raise ValueError(f"Expected tag {tag}")
    return tag


def prepare(client):
    tag = client_tag(client)
    _, version = parse(tag)
    name = filename(tag)
    root = ROOT / client
    source = root / "dist" / (name if client == "vscode" else f"BitbucketReview-{version}.zip")
    # Pages also reads older releases that predate the license or have a different copyright year.
    inspect_zip(tag, source, expected_license=(ROOT / "LICENSE").read_bytes())
    destination = BUILD / "release" / client
    destination.mkdir(parents=True, exist_ok=True)
    package = destination / name
    shutil.copyfile(source, package)
    (destination / (name + ".sha256")).write_text(checksum(package), encoding="ascii", newline="\n")
    (destination / "notes.md").write_text(notes(client, version), encoding="utf-8")
    print(f"{tag} · {package}")
    return tag, package


def actions_api(path):
    return json.loads(subprocess.check_output([
        "gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/{path}"
    ]))


def main_artifact(client, sha):
    # A tag and main can arrive in the same push. Never select an older successful run.
    query = f"workflows/{client}.yml/runs?branch=main&event=push&head_sha={sha}&per_page=1"
    for delay in (0, 10, 20):
        if delay:
            time.sleep(delay)
        runs = actions_api(query)["workflow_runs"]
        if runs:
            break
    else:
        return None

    run = runs[0]
    run_id = run["id"]
    if (run["event"] != "push" or run["head_branch"] != "main" or run["head_sha"] != sha
            or run["head_repository"]["full_name"] != os.environ["GITHUB_REPOSITORY"]):
        raise ValueError("Unexpected source for the release build")
    print(f"Checking {client} on main at {sha}, run {run_id}", flush=True)
    # The source job limits the wait. Only the entire workflow can approve the archive.
    while run["status"] != "completed":
        time.sleep(30)
        run = actions_api(f"runs/{run_id}")
    if run["conclusion"] != "success":
        raise ValueError(f"main run {run_id} ended with {run['conclusion']}. Fix it before releasing.")

    name = ARTIFACTS[client]
    artifacts = actions_api(f"runs/{run_id}/artifacts?name={name}")["artifacts"]
    for artifact in artifacts:
        if artifact["name"] == name and not artifact["expired"]:
            return run_id, artifact["id"]
    return None


def select_source():
    client, _ = parse(os.environ["GITHUB_REF_NAME"])
    client_tag(client)
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    artifact = main_artifact(client, sha)
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        if artifact:
            run_id, artifact_id = artifact
            print(f"Reusing artifact {artifact_id} from main run {run_id}")
            print(f"run_id={run_id}\nartifact_id={artifact_id}", file=output)
        else:
            print(f"No retained main build for {sha}. Running {client} checks on the tag.")
            print(f"build={client}\nartifact_name={ARTIFACTS[client]}", file=output)


def verified_zip(tag, package):
    if package.name != filename(tag) or package.with_name(package.name + ".sha256").read_text() != checksum(package):
        raise ValueError(f"Invalid checksum for {tag}")
    return inspect_zip(tag, package)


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
    # Read all pages. Products ship independently.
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
    """Derive the site's downloads and update feeds from the same verified archives."""
    downloads = {}
    for tag, package in sorted(assets):
        client, version = parse(tag)
        descriptor = verified_zip(tag, package)
        url = f"{REPO}/releases/download/{tag}/{package.name}"
        if client == "browser":
            (site / "browser.json").write_text(json.dumps({"version": version}) + "\n", encoding="utf-8")
        elif client == "intellij":
            plugins = ET.Element("plugins")
            plugin = ET.SubElement(plugins, "plugin", id=descriptor.findtext("id"), version=version, url=url)
            for key in ("idea-version", "name", "description", "change-notes", "depends"):
                for item in descriptor.findall(key):
                    if key != "depends" or item.get("optional") != "true":
                        ET.SubElement(plugin, key, item.attrib).text = item.text
            ET.indent(plugins)
            ET.ElementTree(plugins).write(site / "updatePlugins.xml", encoding="utf-8", xml_declaration=True)
        downloads[client] = (version, url, f"{REPO}/releases/tag/{tag}")
    return downloads


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task", choices=[*CLIENTS, "source", "verify", "preview", "pages"])
    task = parser.parse_args().task
    if task in CLIENTS:
        prepare(task)
    elif task == "source":
        select_source()
    elif task == "verify":
        tag = os.environ["GITHUB_REF_NAME"]
        client, _ = parse(tag)
        verified_zip(client_tag(client), ROOT / "release" / filename(tag))
    else:
        from docs_site import build

        # Keep local previews out of the directory uploaded by Actions.
        site = BUILD / task
        # A deploy must never pick up stale files left behind in the workspace.
        site.mkdir(parents=True, exist_ok=task == "preview")
        with tempfile.TemporaryDirectory() as temp:
            assets = (prepare(c) for c in CLIENTS) if task == "preview" else github_assets(Path(temp))
            build(site, pages(assets, site), REPO)
        print(site)
