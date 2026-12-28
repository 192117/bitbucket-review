# Bitbucket Review

**English** · [Русский](README.ru.md)

[![PyCharm CI](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml) [![Browser CI](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml)

Review Bitbucket Data Center pull requests in PyCharm or in a continuous **Changes** view in your browser. Both clients connect directly to your Bitbucket instance. You can install either one independently.

| | [PyCharm plugin](intellij/README.md) | [Browser extension](browser/README.md) |
| --- | --- | --- |
| Version | **[↓ 0.12.0 ZIP](https://github.com/192117/bitbucket-review/releases/download/intellij-v0.12.0/BitbucketReview-PyCharm-0.12.0.zip)** | **[↓ 0.3.2 ZIP](https://github.com/192117/bitbucket-review/releases/download/browser-v0.3.2/BitbucketReview-Browser-0.3.2.zip)** |
| Start from | Pull request list in the IDE | An open pull request in Bitbucket |
| Read code | Native diff editors, combined diff, commit selection | Scrollable diffs, file tree, commit selection |
| Discuss | Inline comments, replies, resolve and reopen | Inline comments, replies, resolve and reopen |
| Review | Drafts and review decisions | Drafts and review decisions |
| Sign in | Personal HTTP access token in Password Safe | Existing session on one selected HTTPS server |

The clients target the Bitbucket Server / Data Center 8.19 REST API. Bitbucket Cloud is outside the supported scope. Most interface labels are in Russian.

In PyCharm 2025.2 and later, [connect an agent through the built-in MCP server](intellij/README.md#jetbrains-mcp) to read PRs and prepare drafts.

## Quick start

[Latest downloads](https://192117.github.io/bitbucket-review/) · [PyCharm updates](intellij/README.md#updates) · [Browser updates](browser/README.md#updates)

ZIP links become available when each release is published. The update catalog requires a successful GitHub Pages deployment.

**PyCharm** · Use PyCharm 2025.1–2026.3 with Git enabled. Combined diff requires 2025.1.1 or later. Install the plugin ZIP from **Settings → Plugins → ⚙ → Install Plugin from Disk**. Under **Version Control → Bitbucket**, add your server, username and token. Test the connection and open **Bitbucket Pull Requests**. Write actions are off by default.

**Browser** · Extract the browser ZIP and load the folder containing `manifest.json` as an unpacked extension in a compatible Chromium browser (120+). Enter your Bitbucket origin, for example `https://bitbucket.example.org`, in the extension popup. Grant access, sign in through the site and open **Changes** on a pull request. The extension discovers the context path from the PR URL.

Build locally using the [development guide](docs/development.md). The two ZIPs have different installation formats. GitHub's automatic source archives contain the repository and cannot be installed as plugins.

## Inside PyCharm

<img src="intellij/docs/design/detail.png" width="320" alt="Pull request with file tree, review status and combined diff action"> <img src="intellij/docs/design/timeline.png" width="426" alt="Review timeline with an inline thread and an approval">

[More screenshots](intellij/docs/design/README.md) · [Browser demo with generated data](browser/README.md#offline-preview)

## Before you submit a review

Drafts saved to Bitbucket belong to the reviewer and pull request. Submitting a review can publish drafts from **both clients** and the Bitbucket web UI. Review the full list first. File viewing progress is local to each client.

- [Data use and permissions](docs/privacy.md)
- [Shared API behavior and test fixtures](shared/api-contracts/README.md)
- [Builds, tests and release tags](docs/development.md)
- [Changelog](CHANGELOG.md)

This is an independent project. It is not affiliated with Atlassian or JetBrains.
