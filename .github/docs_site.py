"""Static, bilingual guide pages. Only the listed guides and public gallery assets ship."""
from html import escape, unescape
import json
from pathlib import Path
import re
import shutil

from doc_markdown import ROOT, render

ASSETS = Path(__file__).with_name("site")
# The order here is also the sidebar and next/previous reading order.
SECTIONS = [
    ("Get started", "Начало работы", [
        ("overview", "README", "Overview", "Обзор"),
        ("pycharm", "intellij/README", "PyCharm plugin", "Плагин PyCharm"),
        ("vscode", "vscode/README", "VS Code and VSCodium", "VS Code и VSCodium"),
        ("browser", "browser/README", "Browser extension", "Расширение браузера"),
    ]),
    ("Code review", "Ревью кода", [
        ("examples", "docs/examples", "Review examples", "Примеры ревью"),
        ("agents", "docs/agents", "MCP in PyCharm", "MCP в PyCharm"),
        ("vscode-agents", "docs/vscode-agents", "MCP in VS Code and VSCodium", "MCP в VS Code и VSCodium"),
        ("mcp-projects", "docs/mcp-projects", "Review across repositories", "Ревью нескольких репозиториев"),
        ("screenshots", "intellij/docs/design/README", "PyCharm interface", "Интерфейс PyCharm"),
        ("privacy", "docs/privacy", "Data and permissions", "Данные и разрешения"),
    ]),
    ("Project", "Проект", [
        ("changelog", "CHANGELOG", "Release notes", "История изменений"),
        ("development", "docs/development", "Development", "Разработка"),
        ("api", "shared/api-contracts/README", "API contracts", "Контракты API"),
        ("design", "intellij/DESIGN", "Design guidelines", "Правила дизайна"),
        ("verification", "intellij/VERIFICATION", "Verification", "Проверки"),
    ]),
]
GUIDES = [item for _, _, group in SECTIONS for item in group]
GALLERY = [
    ROOT / f"intellij/docs/design/{name}.png"
    for name in ("list", "detail", "detail-2025.1", "timeline", "diff", "file-comment", "compact-list")
] + [ASSETS / name for name in ("browser-changes.png", "browser-reviews.png", "browser-compare.png",
                                "vscodium-changes.png", "vscodium-mcp.png")]


def icon(name):
    return f'<svg class="icon" aria-hidden="true"><use href="#i-{name}"/></svg>'


def menu(ru, current, base):
    sections = []
    for en_label, ru_label, group in SECTIONS:
        items = []
        for slug, _, en, rus in group:
            active = ' aria-current="page"' if slug == current else ""
            items.append(f'<a href="{base}{slug}.html"{active}>{rus if ru else en}{icon("arrow")}</a>')
        sections.append(f'<section><h2>{ru_label if ru else en_label}</h2>{"".join(items)}</section>')
    return "".join(sections)


def home(ru, base, downloads, repo):
    def t(en, rus):
        return rus if ru else en

    cards = []
    for client, slug, name, intro in [
        ("intellij", "pycharm", t("PyCharm plugin", "Плагин PyCharm"),
         t("Review code, write comments and prepare drafts with an AI agent in your IDE.",
           "Проверяйте код, обсуждайте изменения и готовьте черновики с агентом в IDE.")),
        ("vscode", "vscode", t("VS Code and VSCodium", "VS Code и VSCodium"),
         t("Open native diffs, save draft comments and connect an AI agent through MCP.",
           "Сравнивайте версии в редакторе, сохраняйте черновики и подключайте агента через MCP.")),
        ("browser", "browser", t("Browser extension", "Расширение браузера"),
         t("Find PRs awaiting your review, compare commits and reply in Changes.",
           "Находите PR, которые ждут вашего ревью, сравнивайте коммиты и отвечайте в Changes.")),
    ]:
        if client not in downloads:
            continue
        version, url, notes = downloads[client]
        package = "VSIX" if client == "vscode" else "ZIP"
        feed = f'<a href="{base}updatePlugins.xml">{t("Update feed", "Каталог обновлений")}</a>' if client=="intellij" else ""
        cards.append(f"""
        <section class="product">
          <h3>{icon(slug)}{name} <span class="version">v{version}</span></h3>
          <p>{intro}</p>
          <div class="actions">
            <a class="button" href="{url}">{icon("download")}{t("Download", "Скачать")} {package}</a>
            <a href="{base}{t('en','ru')}/{slug}.html">{t("Installation", "Установка")} {icon("arrow")}</a>
          </div>
          <div class="meta"><a href="{notes}">{t("Release notes", "Что нового")}</a>
            <a href="{url}.sha256">SHA-256</a>{feed}</div>
        </section>""")
    docs = base + t("en/", "ru/")
    return f"""
    <main id="main">
      <div class="hero"><div class="limit">
        <div><h1>Bitbucket Review</h1>
          <p>{t("Review Bitbucket Data Center pull requests in PyCharm, VS Code, VSCodium or your browser.",
                 "Проверяйте пул-реквесты Bitbucket Data Center в PyCharm, VS Code, VSCodium или в браузере.")}</p>
          <div class="actions"><a class="button primary" href="{docs}overview.html">{t("Get started","Начать работу")}{icon("arrow")}</a>
          <a class="button" href="#downloads">{icon("download")}{t("Downloads","Скачать")}</a></div>
        </div>
        <img src="{base}assets/review.svg" alt="" width="478" height="286">
      </div></div>
      <div class="limit landing">
        <div class="row"><h2 id="downloads">{t("Downloads","Загрузки")}</h2>
          <a href="{repo}/releases">{t("All releases","Все версии")} {icon("external")}</a></div>
        <div class="products">{"".join(cards)}</div>
        <h2 id="docs">{t("Explore the documentation","Документация")}</h2>
        <nav class="guides">{menu(ru, None, docs)}</nav>
        <div class="row"><h2 id="examples">{t("Review examples","Примеры ревью")}</h2>
          <a href="{docs}examples.html">{t("Step by step","По шагам")} {icon("arrow")}</a></div>
        <div class="gallery">
          <a href="{docs}examples.html#pycharm">
            <img src="{base}assets/diff.png" alt="{t('Inline comments','Обсуждения под строками кода')}" loading="lazy">
            PyCharm {icon("arrow")}
          </a>
          <a href="{docs}examples.html#{t('vs-code-and-vscodium','vs-code-и-vscodium')}">
            <img src="{base}assets/vscodium-changes.png" alt="{t('Combined diff','Общий дифф')}" loading="lazy">
            {t("VS Code and VSCodium","VS Code и VSCodium")} {icon("arrow")}
          </a>
          <a href="{docs}examples.html#{t('changes-in-the-browser','changes-в-браузере')}">
            <img src="{base}assets/browser-changes.png" alt="{t('File tree and replies','Дерево файлов и ответы')}" loading="lazy">
            {t("Changes in the browser","Changes в браузере")} {icon("arrow")}
          </a>
        </div>
      </div>
    </main>"""


def article(ru, slug, title, body, toc, repo, source):
    def t(en, rus):
        return rus if ru else en

    anchors = "".join(f'<a href="#{escape(key)}" class="level-{level}">{escape(text)}</a>'
                      for level, key, text in toc if level<=3)
    contents = t("In this article", "В этой статье")
    index = next(i for i, guide in enumerate(GUIDES) if guide[0]==slug)
    adjacent = []
    for i, direction, label, arrow in [(index-1, "prev", t("Previous", "Назад"), "back"),
                                        (index+1, "next", t("Next", "Далее"), "arrow")]:
        if 0 <= i < len(GUIDES):
            key, _, en, rus = GUIDES[i]
            adjacent.append(f'<a class="{direction}" href="{key}.html"><small>{label}</small>'
                            f'<span>{icon(arrow)}{t(en,rus)}</span></a>')
    return f"""
    <main class="layout" id="main">
      <details class="sidebar" open><summary>{icon("menu")}{t("Browse docs","Разделы")}</summary>
        <nav aria-label="{t("Documentation","Документация")}">{menu(ru, slug, "")}</nav>
      </details>
      <div class="reading">
        <div class="crumb"><a href="{"index.html" if ru else "../index.html"}#docs">{t("Docs","Документация")}</a>
        <span>/</span>{t(*GUIDES[index][2:])}</div>
        <article><h1>{escape(title)}</h1>
          {f'<details class="small-toc"><summary>{contents}</summary>{anchors}</details>' if anchors else ""}
          {body}
        </article>
        <nav class="adjacent">{"".join(adjacent)}</nav>
        <a class="source" href="{repo}/blob/main/{source.relative_to(ROOT).as_posix()}">{icon("code")}{t("View source on GitHub","Исходный файл на GitHub")}</a>
      </div>
      <aside class="toc">{f'<h2>{contents}</h2>{anchors}' if anchors else ""}</aside>
    </main>"""


def build(site, downloads, repo):
    assets = site / "assets"
    assets.mkdir(exist_ok=True)
    for name in ("site.js", "site.css", "review.svg"):
        shutil.copyfile(ASSETS / name, assets / name)
    shutil.copyfile(ROOT / "intellij/src/main/resources/META-INF/pluginIcon.svg", assets / "logo.svg")
    images = {}
    for path in GALLERY:
        shutil.copyfile(path, assets / path.name)
        images[path] = "../assets/" + path.name
    symbols = (ASSETS / "icons.svg").read_text(encoding="utf-8")
    links = {ROOT / (src + ext): f"../{lang}/{slug}.html" for slug, src, _, _ in GUIDES
             for lang, ext in (("en",".md"),("ru",".ru.md"))}
    for lang in ("en", "ru"):
        ru = lang == "ru"
        directory = site / lang
        directory.mkdir(exist_ok=True)
        landing = "ru/index.html" if ru else "index.html"
        links[ROOT / "index.html"] = "../" + landing
        write_page(site / landing, lang, "", home(ru, "../" if ru else "", downloads, repo), repo, symbols)
        index = []
        for slug, src, en, rus in GUIDES:
            source = ROOT / (src + (".ru.md" if ru else ".md"))
            title, body, toc = render(source, links, images, repo)
            content = article(ru, slug, title, body, toc, repo, source)
            write_page(directory / f"{slug}.html", lang, title, content, repo, symbols)
            parts = re.split(r'<h[2-6] [^>]+>.*?</h[2-6]>', body, flags=re.S)
            for section, text in zip([(1,"",""), *toc], parts, strict=True):
                _, anchor, heading = section
                words = " ".join(unescape(re.sub("<[^>]+>", " ", text)).split())
                index.append([f"{lang}/{slug}.html" + ("#"+anchor if anchor else ""), rus if ru else en,
                              heading or title, words])
        (assets / f"{lang}.js").write_text("window.docSections="+json.dumps(index,ensure_ascii=False)+";\n",encoding="utf-8")


def write_page(path, lang, title, content, repo, symbols):
    ru = lang == "ru"
    base = "../" if title or ru else ""
    landing = base + ("ru/index.html" if ru else "index.html")
    other = base + (("en/" if ru else "ru/") + path.name if title else ("index.html" if ru else "ru/index.html"))

    def t(en, rus):
        return rus if ru else en

    search = t("Search docs", "Поиск по документации")
    path.write_text(f"""<!doctype html>
<html lang="{lang}" data-base="{base}">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>{escape(title) + " · " if title and title != "Bitbucket Review" else ""}Bitbucket Review · {t("Docs","Документация")}</title>
  <link rel="icon" href="{base}assets/logo.svg">
  <link rel="stylesheet" href="{base}assets/site.css">
  <script>try{{document.documentElement.dataset.theme=localStorage.getItem('bbr-theme')||''}}catch{{}}</script>
  <script defer src="{base}assets/{lang}.js"></script>
  <script defer src="{base}assets/site.js"></script>
</head>
<body>
  {symbols}
  <a class="skip" href="#main">{t("Skip to content","К содержанию")}</a>
  <header><div class="top">
    <a class="brand" href="{landing}"><img width="34" height="34" src="{base}assets/logo.svg" alt="">Bitbucket Review</a>
    <a class="docs-link" href="{landing}#docs">{t("Docs","Документация")}</a>
    <button class="search" aria-label="{search}" aria-haspopup="dialog">{icon("search")}<span>{search}</span><kbd>/</kbd></button>
    <a class="lang" href="{other}" hreflang="{t("ru","en")}" aria-label="{t("Русский","English")}">{icon("globe")}{t("RU","EN")}</a>
    <button class="theme" aria-label="{t("Switch theme","Сменить тему")}">{icon("moon")}{icon("sun")}</button>
    <a class="github" href="{repo}">GitHub {icon("external")}</a>
  </div></header>
  {content}
  <footer><span>Bitbucket Review</span>
    <a href="{base}{lang}/privacy.html">{t("Privacy","Конфиденциальность")}</a>
    <a href="{base}{lang}/changelog.html">{t("Release notes","История изменений")}</a>
    <a href="{repo}/blob/main/LICENSE">{t("MIT license","Лицензия MIT")}</a>
    <a href="{repo}">GitHub {icon("external")}</a>
  </footer>
  <dialog aria-label="{search}">
    <form method="dialog">{icon("search")}<input type="search" autocomplete="off" placeholder="{search}" aria-label="{search}">
    <button aria-label="{t("Close","Закрыть")}">Esc</button></form>
    <div id="results" aria-live="polite"></div>
  </dialog>
</body></html>""",encoding="utf-8")
