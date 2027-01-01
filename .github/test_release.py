"""Offline checks for independent releases and the Pages update sources."""
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

import release


@patch.dict(os.environ, GITHUB_REPOSITORY="demo/review")
@patch("release.time.sleep", lambda _: None)
class ReleaseSource(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(id=45, head_sha="abc", head_branch="main", event="push",
                             head_repository={"full_name": "demo/review"}, status="completed", conclusion="success")

    def select(self, client):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, GITHUB_REF_TYPE="branch"):
            output = Path(tmp) / "outputs"
            tag = release.client_tag(client)
            with patch.dict(os.environ, GITHUB_REF_TYPE="tag", GITHUB_REF_NAME=tag, GITHUB_OUTPUT=str(output)), \
                    patch("release.subprocess.check_output", return_value="abc\n"):
                release.select_source()
            return output.read_text().splitlines()

    def test_waits_for_same_commit_and_pins_the_verified_archive(self):
        for client, name in (("browser", "BitbucketReview-browser"), ("intellij", "BitbucketReview-ubuntu-24.04"),
                             ("vscode", "BitbucketReview-vscode")):
            with self.subTest(client=client), patch("release.actions_api", side_effect=[
                {"workflow_runs": []},
                {"workflow_runs": [dict(self.run_info, status="in_progress", conclusion=None)]},
                self.run_info,
                {"artifacts": [dict(id=72, name=name, expired=False)]},
            ]) as api:
                self.assertEqual(self.select(client), ["run_id=45", "artifact_id=72"])
                query = f"workflows/{client}.yml/runs?branch=main&event=push&head_sha=abc&per_page=1"
                self.assertEqual([call.args[0] for call in api.call_args_list],
                                 [query, query, "runs/45", f"runs/45/artifacts?name={name}"])

    def test_only_missing_runs_and_unavailable_archives_require_a_build(self):
        with patch("release.actions_api", return_value={"workflow_runs": []}):
            self.assertEqual(self.select("browser"), ["build=browser", "artifact_name=BitbucketReview-browser"])
            self.assertEqual(self.select("vscode"), ["build=vscode", "artifact_name=BitbucketReview-vscode"])
        with patch("release.actions_api", side_effect=[
            {"workflow_runs": [self.run_info]}, {"artifacts": [
                dict(id=71, name="BitbucketReview-windows-2025", expired=False),
                dict(id=72, name="BitbucketReview-ubuntu-24.04", expired=True),
            ]},
        ]):
            self.assertEqual(self.select("intellij"), ["build=intellij", "artifact_name=BitbucketReview-ubuntu-24.04"])

    def test_failed_or_untrusted_runs_do_not_fall_back_to_a_release_build(self):
        for change in (dict(conclusion="failure"), dict(conclusion="cancelled"), dict(event="pull_request"),
                       dict(head_sha="other"), dict(head_branch="dev"), dict(head_repository={"full_name": "fork/review"})):
            with self.subTest(change=change), patch("release.actions_api", return_value={
                "workflow_runs": [dict(self.run_info, **change)]
            }) as api:
                with self.assertRaises(ValueError):
                    release.main_artifact("browser", "abc")
                api.assert_called_once()


class UpdateFeeds(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.site = self.root / "pages"
        self.site.mkdir()

    def asset(self, tag, embedded_version="1.2.3", plugin_id="dev.bbreview", vsix_id="bitbucket-review"):
        path = self.root / release.filename(tag)
        with zipfile.ZipFile(path, "w") as archive:
            if tag.startswith("browser-"):
                archive.writestr("manifest.json", json.dumps({
                    "name": "Bitbucket Review · Changes", "manifest_version": 3, "version": embedded_version
                }))
            elif tag.startswith("vscode-"):
                archive.writestr("extension/package.json", json.dumps({
                    "publisher": "192117", "name": "bitbucket-review", "version": embedded_version,
                    "main": "./out/extension.js"
                }))
                archive.writestr("extension.vsixmanifest", f"""<PackageManifest xmlns="http://schemas.microsoft.com/developer/vsx-schema/2011">
                    <Metadata><Identity Publisher="192117" Id="{vsix_id}" Version="{embedded_version}"/></Metadata>
                </PackageManifest>""")
                archive.writestr("extension/out/extension.js", "exports.activate = () => {};")
            else:
                jar = io.BytesIO()
                with zipfile.ZipFile(jar, "w") as plugin:
                    plugin.writestr("META-INF/plugin.xml", f"""<idea-plugin>
                        <id>{plugin_id}</id><version>{embedded_version}</version>
                        <name>Bitbucket Review</name><description>Code &amp; reviews</description>
                        <change-notes>Release notes</change-notes>
                        <depends>Git4Idea</depends><depends optional="true">Optional</depends>
                        <idea-version since-build="301.42" until-build="301.*"/>
                    </idea-plugin>""")
                archive.writestr("BitbucketReview/lib/BitbucketReview-1.2.3.jar", jar.getvalue())
        path.with_name(path.name + ".sha256").write_text(release.checksum(path))
        return tag, path

    def test_new_builds_require_the_license_but_pages_can_read_older_archives(self):
        license_text = (release.ROOT / "LICENSE").read_bytes()
        for client in release.CLIENTS:
            with self.subTest(client=client):
                tag, path = self.asset(f"{client}-v1.2.3")
                release.verified_zip(tag, path)
                with self.assertRaisesRegex(ValueError, "license"):
                    release.inspect_zip(tag, path, expected_license=license_text)
                if client == "browser":
                    with zipfile.ZipFile(path, "a") as archive:
                        archive.writestr("LICENSE", b"MIT")
                    with self.assertRaisesRegex(ValueError, "license"):
                        release.inspect_zip(tag, path, expected_license=license_text)

    def test_latest_is_numeric_independent_and_stable(self):
        tags = ["intellij-v0.10.0", "browser-v1.2.9", "intellij-v0.9.9", "browser-v1.2.10",
                "intellij-v0.11.0-beta", "other-v9.9.9", "browser-v01.0.0", "intellij-v65536.0.0"]
        self.assertCountEqual(release.latest(tags), ["intellij-v0.10.0", "browser-v1.2.10"])
        self.assertCountEqual(release.latest(reversed(tags)), release.latest(tags))
        with self.assertRaises(ValueError):
            release.latest(["browser-v0.3.2-rc1", "browser-v0.0.0"])

    def test_publishing_one_client_keeps_the_other_and_waits_for_the_new_tag(self):
        tags = "intellij-v1.2.3\nbrowser-v1.1.0\n"
        with patch.dict(os.environ, GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="browser-v1.2.3"), \
                patch("release.subprocess.check_output", return_value=tags) as listing, \
                patch("release.subprocess.run") as download:
            with self.assertRaisesRegex(ValueError, "not visible"):
                list(release.github_assets(self.root))
            download.assert_not_called()
            listing.return_value += "browser-v1.2.3\n"
            download.side_effect = lambda cmd, check: self.asset(cmd[3])
            release.pages(release.github_assets(self.root), self.site)
            self.assertEqual(download.call_count, 2)
            self.assertEqual({p.name for p in self.site.iterdir()}, {"browser.json", "updatePlugins.xml"})

    def test_feeds_use_the_released_zip_and_its_compatibility(self):
        assets = [self.asset("browser-v1.2.3"), self.asset("intellij-v1.2.3"), self.asset("vscode-v1.2.3")]
        downloads = release.pages(assets, self.site)
        xml = ET.parse(self.site / "updatePlugins.xml")
        self.assertEqual(len(xml.findall("plugin")), 1)
        plugin = xml.find("plugin")
        self.assertEqual(plugin.get("id"), "dev.bbreview")
        self.assertEqual(plugin.get("version"), "1.2.3")
        self.assertEqual(plugin.find("idea-version").attrib, {"since-build": "301.42", "until-build": "301.*"})
        self.assertEqual(plugin.findtext("description"), "Code & reviews")
        self.assertEqual(plugin.findtext("change-notes"), "Release notes")
        self.assertEqual([item.text for item in plugin.findall("depends")], ["Git4Idea"])
        self.assertTrue(plugin.get("url").endswith("/releases/download/intellij-v1.2.3/BitbucketReview-PyCharm-1.2.3.zip"))
        self.assertEqual(json.loads((self.site / "browser.json").read_bytes()), {"version": "1.2.3"})
        self.assertTrue(downloads["vscode"][1].endswith("/releases/download/vscode-v1.2.3/BitbucketReview-VSCode-1.2.3.vsix"))
        self.assertEqual({p.name for p in self.site.iterdir()}, {"browser.json", "updatePlugins.xml"})
        for tag, package in assets:
            client, version = release.parse(tag)
            self.assertEqual(downloads[client], (version, f"{release.REPO}/releases/download/{tag}/{package.name}",
                                                 f"{release.REPO}/releases/tag/{tag}"))

    def test_first_release_does_not_advertise_an_unreleased_plugin(self):
        downloads = release.pages([self.asset("browser-v1.2.3")], self.site)
        self.assertEqual(set(downloads), {"browser"})
        self.assertEqual({p.name for p in self.site.iterdir()}, {"browser.json"})

    def test_incomplete_or_incorrect_artifacts_block_deployment(self):
        for tag in ("intellij-v1.2.3", "browser-v1.2.3", "vscode-v1.2.3"):
            with self.assertRaises(ValueError):
                release.pages([self.asset(tag, "1.2.4")], self.site)
            asset = self.asset(tag)
            asset[1].write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "checksum"):
                release.pages([asset], self.site)
        with self.assertRaises(ValueError):
            release.pages([self.asset("intellij-v1.2.3", plugin_id="other")], self.site)
        with self.assertRaisesRegex(ValueError, "VSIX identity"):
            release.pages([self.asset("vscode-v1.2.3", vsix_id="other")], self.site)

    def test_wrong_tag_is_rejected_before_publication(self):
        with patch.dict(os.environ, GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="browser-v999.0.0"):
            for client in release.CLIENTS:
                with self.assertRaisesRegex(ValueError, "Expected tag"):
                    release.prepare(client)


if __name__ == "__main__":
    unittest.main()
