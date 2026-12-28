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


class UpdateFeeds(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.site = self.root / "pages"
        self.site.mkdir()

    def asset(self, tag, embedded_version="1.2.3", plugin_id="dev.bbreview"):
        path = self.root / release.filename(tag)
        with zipfile.ZipFile(path, "w") as archive:
            if tag.startswith("browser-"):
                archive.writestr("manifest.json", json.dumps({
                    "name": "Bitbucket Review · Changes", "manifest_version": 3, "version": embedded_version
                }))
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
        path.with_suffix(".zip.sha256").write_text(release.checksum(path))
        return tag, path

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
        assets = [self.asset("browser-v1.2.3"), self.asset("intellij-v1.2.3")]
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
        for tag, package in assets:
            client, version = release.parse(tag)
            self.assertEqual(downloads[client], (version, f"{release.REPO}/releases/download/{tag}/{package.name}",
                                                 f"{release.REPO}/releases/tag/{tag}"))

    def test_first_release_does_not_advertise_an_unreleased_plugin(self):
        downloads = release.pages([self.asset("browser-v1.2.3")], self.site)
        self.assertEqual(set(downloads), {"browser"})
        self.assertEqual({p.name for p in self.site.iterdir()}, {"browser.json"})

    def test_incomplete_or_incorrect_artifacts_block_deployment(self):
        for tag in ("intellij-v1.2.3", "browser-v1.2.3"):
            with self.assertRaises(ValueError):
                release.pages([self.asset(tag, "1.2.4")], self.site)
            asset = self.asset(tag)
            asset[1].write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "checksum"):
                release.pages([asset], self.site)
        with self.assertRaises(ValueError):
            release.pages([self.asset("intellij-v1.2.3", plugin_id="other")], self.site)

    def test_wrong_tag_is_rejected_before_publication(self):
        with patch.dict(os.environ, GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="browser-v999.0.0"):
            for client in release.CLIENTS:
                with self.assertRaisesRegex(ValueError, "Expected tag"):
                    release.prepare(client)


if __name__ == "__main__":
    unittest.main()
