"""Offline checks for guide rendering and link resolution."""
import unittest

from doc_markdown import ROOT, render

REPO = "https://example.invalid/repo"


class Guides(unittest.TestCase):
    def setUp(self):
        self.links = {ROOT / "index.html": "../../"}
        self.images = {p: "../../images/" + p.name for p in (ROOT / "intellij/docs/design").glob("*.png")}
        for path in ["README", "CHANGELOG", "intellij/README", "browser/README", "docs/development",
                     "docs/agents", "docs/privacy", "intellij/docs/design/README", "intellij/DESIGN",
                     "intellij/VERIFICATION", "shared/api-contracts/README"]:
            for suffix in [".md", ".ru.md"]:
                self.links[ROOT / (path + suffix)] = "../" + path.lower() + suffix[:-3] + "/"

    def test_overview_uses_localized_links_and_published_versions(self):
        title, html, toc = render(ROOT / "README.ru.md", self.links, self.images, REPO)
        self.assertEqual(title, "Bitbucket Review")
        for missing in ("<h1", "badge.svg", "/releases/download/", "English"):
            self.assertNotIn(missing, html)
        self.assertIn("<table>", html)
        self.assertIn('href="../../"', html)
        self.assertIn('href="../browser/readme.ru/#обновления"', html)
        self.assertIn('src="../../images/detail.png" width="320"', html)
        self.assertIn((2, "быстрый-старт", "Быстрый старт"), toc)

    def test_article_headings_code_and_links(self):
        for path in self.links:
            if path.suffix != ".md":
                continue
            with self.subTest(page=path.name):
                _, html, toc = render(path, self.links, self.images, REPO)
                self.assertTrue(toc)
                for level, slug, label in toc:
                    self.assertIn(f'<h{level} id="{slug}">', html)
                    self.assertTrue(label)
                self.assertNotIn(str(ROOT), html)
        _, html, toc = render(ROOT / "docs/development.md", self.links, self.images, REPO)
        self.assertIn("<pre><code", html)
        self.assertIn(REPO + "/blob/main/.github/workflows/intellij.yml", html)
        self.assertTrue(any(level == 3 for level, _, _ in toc))
        _, html, _ = render(ROOT / "intellij/docs/design/README.md", self.links, self.images, REPO)
        self.assertIn('src="../../images/timeline.png"', html)


if __name__ == "__main__":
    unittest.main()
