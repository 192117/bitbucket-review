"""Exercise the actual project guides under a project subpath with no GitHub connection."""
from html.parser import HTMLParser
import json
from pathlib import Path
import tempfile
import unittest
from urllib.parse import unquote, urlsplit

import docs_site
import release
import test_release


class Page(HTMLParser):
    def __init__(self, path):
        super().__init__()
        self.ids = set()
        self.urls = []
        self.feed(path.read_text(encoding="utf-8"))

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if "id" in attributes:
            self.ids.add(attributes["id"])
        for attr in ("href", "src"):
            if attr in attributes:
                self.urls.append(attributes[attr])


class DocsSite(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.site = Path(temp.name).resolve() / "bitbucket-review"
        self.site.mkdir()

    def test_all_links_and_local_search(self):
        fixture = test_release.UpdateFeeds()
        fixture.root = self.site.parent
        assets = [fixture.asset("intellij-v1.2.3"), fixture.asset("browser-v1.2.3"), fixture.asset("vscode-v1.2.3")]
        downloads = release.pages(assets, self.site)
        docs_site.build(self.site, downloads, release.REPO)
        pages = {p: Page(p) for p in self.site.rglob("*.html")}
        self.assertEqual(len(pages), 2 * (len(docs_site.GUIDES)+1))
        self.assertFalse(list(self.site.rglob("*.md")))
        for home, label in (("index.html", "Download VSIX"), ("ru/index.html", "Скачать VSIX")):
            self.assertIn(label, (self.site / home).read_text(encoding="utf-8"))
            for _, url, notes in downloads.values():
                for link in (url, url+".sha256", notes):
                    self.assertIn(link, pages[self.site / home].urls)
        for lang in ("en", "ru"):
            home = self.site / ("ru/index.html" if lang == "ru" else "index.html")
            for name in ("diff", "vscodium-changes", "browser-changes"):
                image = f"assets/{name}.png"
                self.assertIn(("../" if lang == "ru" else "") + image, pages[home].urls)
                self.assertIn("../" + image, pages[self.site / lang / "examples.html"].urls)
            self.assertIn("../assets/vscodium-mcp.png", pages[self.site / lang / "vscode-agents.html"].urls)
            for name in ("browser-reviews", "browser-compare"):
                self.assertIn(f"../assets/{name}.png", pages[self.site / lang / "examples.html"].urls)
            script = (self.site / f"assets/{lang}.js").read_text(encoding="utf-8")
            entries = json.loads(script.removeprefix("window.docSections=").strip().removesuffix(";"))
            for guide in ("agents", "vscode-agents"):
                page = f"{lang}/{guide}.html"
                self.assertTrue(any(row[0].split("#")[0] == page and "bb_get_current_pr" in row[3]
                                    for row in entries), page)
            self.assertIn(f"../{lang}/vscode-agents.html", pages[self.site / lang / "vscode.html"].urls)
            self.assertEqual({row[0].split("#")[0] for row in entries},
                             {f"{lang}/{g[0]}.html" for g in docs_site.GUIDES})
            pages[self.site / "index.html"].urls.extend(row[0] for row in entries)
        for page, data in pages.items():
            for url in data.urls:
                parts = urlsplit(url)
                if parts.scheme in ("https", "http", "mailto"):
                    continue
                target = (page.parent / unquote(parts.path)).resolve() if parts.path else page
                self.assertTrue(target.is_relative_to(self.site) and target.is_file(), (page, url))
                if parts.fragment:
                    self.assertIn(unquote(parts.fragment), pages[target].ids, (page, url))

    def test_one_release_does_not_link_to_an_unavailable_update_feed(self):
        docs_site.build(self.site, {"browser": ("1.0", "archive.zip", "notes")}, release.REPO)
        for home in ("index.html", "ru/index.html"):
            urls = Page(self.site / home).urls
            self.assertIn("archive.zip", urls)
            self.assertFalse(any("updatePlugins.xml" in url for url in urls))
