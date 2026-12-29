"""Render a project guide and route its links within the localized Pages site."""
from html import escape, unescape
from pathlib import Path
import re
from urllib.parse import quote, unquote, urlsplit

from markdown import Markdown
from markdown.extensions.toc import slugify_unicode

ROOT = Path(__file__).resolve().parents[1]


def render(source: Path, links: dict[Path, str], images: dict[Path, str], repo: str
           ) -> tuple[str, str, list[tuple[int, str, str]]]:
    title, _, body = source.read_text(encoding="utf-8").partition("\n")
    if not title.startswith("# "):
        raise ValueError(f"Missing title in {source.name}")
    # The site provides its own language switcher, navigation and published release links.
    body = re.sub(r"^(?:\*\*English\*\*|\[English\]).*Русский.*\n", "", body.lstrip(), count=1)
    if source.parent == ROOT and source.name.startswith("README."):
        body = re.sub(r"^(?:\[!\[PyCharm CI\]|\| (?:Version|Версия) \|).*\n", "", body, flags=re.M)

    md = Markdown(extensions=["tables", "fenced_code", "sane_lists", "toc"],
                  extension_configs={"toc": {"slugify": slugify_unicode}})
    article = md.convert(body)

    def destination(url, image):
        if url in ("https://192117.github.io/bitbucket-review/", "https://192117.github.io/bitbucket-review/ru/"):
            return links[ROOT / "index.html"]
        parts = urlsplit(url)
        if parts.scheme or parts.netloc:
            if image or parts.scheme not in ("https", "http", "mailto"):
                raise ValueError(f"Unsupported URL in {source.name}")
            return url
        if not parts.path:
            return url
        path = (source.parent / unquote(parts.path)).resolve()
        if not path.is_relative_to(ROOT):
            raise ValueError(f"Link outside repository in {source.name}")
        if image or path in images:
            target = images[path]
        elif path in links:
            target = links[path]
        else:
            if not path.exists():
                raise ValueError(f"Unmapped link in {source.name}: {parts.path}")
            kind = "tree" if path.is_dir() else "blob"
            target = f"{repo}/{kind}/main/{quote(path.relative_to(ROOT).as_posix())}"
        return target + ("?" + parts.query if parts.query else "") + ("#" + parts.fragment if parts.fragment else "")

    # Process rendered links so fenced code stays literal and the README's HTML images keep their widths.
    def rewrite(match):
        url = destination(unescape(match[3]), match[2] == "img")
        return match[1] + escape(url) + '"'

    article = re.sub(r'(<(a|img)\b[^>]*?\s(?:href|src)=")([^"]*)"', rewrite, article)

    def headings(items):
        for item in items:
            yield item["level"], item["id"], unescape(item["name"])
            yield from headings(item["children"])

    return title[2:].strip(), article, list(headings(md.toc_tokens))
