# Bitbucket Review

**English** · [Русский](README.ru.md)

[![PyCharm CI](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml) [![Browser CI](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml) [![VS Code CI](https://github.com/192117/bitbucket-review/actions/workflows/vscode.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/vscode.yml)

Review Bitbucket Data Center pull requests in PyCharm, VS Code, VSCodium or your browser. Each client installs independently and connects directly to your Bitbucket instance.

| | [PyCharm plugin](intellij/README.md) | [Browser extension](browser/README.md) | [VS Code / VSCodium](vscode/README.md) |
| --- | --- | --- | --- |
| Version | **[↓ 0.13.1 ZIP](https://github.com/192117/bitbucket-review/releases/download/intellij-v0.13.1/BitbucketReview-PyCharm-0.13.1.zip)** | **[↓ 0.4.1 ZIP](https://github.com/192117/bitbucket-review/releases/download/browser-v0.4.1/BitbucketReview-Browser-0.4.1.zip)** | **[↓ 0.2.1 VSIX](https://github.com/192117/bitbucket-review/releases/download/vscode-v0.2.1/BitbucketReview-VSCode-0.2.1.vsix)** |
| Start from | Pull request list in the IDE | My reviews in the toolbar or an open Bitbucket PR | Bitbucket Review sidebar |
| Read code | Native diff editors, combined diff, commit selection | Search across diffs, compare commits or review changes since your last visit | Native diffs and viewed files |
| Discuss | Inline comments, replies, resolve and reopen | Inline comments, replies, resolve and reopen | Inline comments, replies, resolve and reopen |
| Review | Drafts and review decisions | Drafts and review decisions | Drafts and review decisions |
| Sign in | Personal HTTP access token in Password Safe | Existing session on one selected HTTPS server | Personal HTTP access token in SecretStorage |

The clients target the Bitbucket Server / Data Center 8.19 REST API. Bitbucket Cloud is outside the supported scope. Most interface labels are in Russian.

Use MCP to read pull requests and prepare draft comments with an agent. See [PyCharm 2025.2 and later](docs/agents.md) or [VS Code and VSCodium](docs/vscode-agents.md).

[Review multiple repositories](docs/mcp-projects.md) with one Bitbucket account. Find PRs awaiting your review, compare related changes and save private drafts without switching tabs.

## Quick start

[Documentation and downloads](https://192117.github.io/bitbucket-review/) · [PyCharm updates](intellij/README.md#updates) · [Browser updates](browser/README.md#updates)

Downloads on the website reflect published releases. The repository may contain newer versions.

**PyCharm** · Use PyCharm 2025.1–2026.3 with Git enabled. Combined diff requires 2025.1.1 or later. Install the plugin ZIP from **Settings → Plugins → ⚙ → Install Plugin from Disk**. Under **Version Control → Bitbucket**, add your server, username and token. Test the connection and open **Bitbucket Pull Requests**. Write actions are off by default.

**VS Code / VSCodium** · Download the VSIX from the [downloads page](https://192117.github.io/bitbucket-review/). In desktop version 1.102 or later, choose **Extensions → … → Install from VSIX…** and select the downloaded file. In a trusted workspace, open **Bitbucket Review → Подключить Bitbucket** and enter the HTTPS URL of the repository or PR, your username and your personal HTTP token. See the [extension guide](vscode/README.md).

**Browser** · Extract the browser ZIP and load the folder containing `manifest.json` as an unpacked extension in a compatible Chromium browser (120+). Enter your Bitbucket origin, for example `https://bitbucket.example.org`, in the extension popup. Grant access and sign in through the site. Open **Changes** on a PR so the extension can discover the context path. Then use the extension icon to open [My reviews](browser/README.md#my-reviews).

Build any client locally using the [development guide](docs/development.md). GitHub’s automatic source archives cannot be installed as plugins.

## Review examples

| [PyCharm](docs/examples.md#pycharm) | [VS Code and VSCodium](docs/examples.md#vs-code-and-vscodium) | [Changes in the browser](docs/examples.md#changes-in-the-browser) |
| --- | --- | --- |
| [![Comments under the changed lines](intellij/docs/design/diff.png)](intellij/docs/design/diff.png) | [![Combined diff in VSCodium](.github/site/vscodium-changes.png)](.github/site/vscodium-changes.png) | [![File tree and discussion in Changes](.github/site/browser-changes.png)](.github/site/browser-changes.png) |
| Tell zero from a missing value | Check a refund limit | Find an empty-cart test |

[Step-by-step examples](docs/examples.md) · [More PyCharm screenshots](intellij/docs/design/README.md) · [Offline browser demo](browser/README.md#offline-preview)

## Before you submit a review

Drafts saved to Bitbucket belong to the reviewer and pull request. Submitting a review can publish drafts from **all clients** and the Bitbucket web UI. Review the full list first. File viewing progress is local to each client.

- [Data use and permissions](docs/privacy.md)
- [Shared API behavior and test fixtures](shared/api-contracts/README.md)
- [Builds, tests and release tags](docs/development.md)
- [Changelog](CHANGELOG.md)

## License

© 2026–2027 192117. Bitbucket Review is available under the [MIT license](LICENSE).

| Download | Where to find the full license |
| --- | --- |
| PyCharm ZIP | Open the plugin JAR under `BitbucketReview/lib/` and look for `META-INF/LICENSE`. |
| VS Code and VSCodium VSIX | Open the VSIX as a ZIP and look for `extension/LICENSE.txt`. |
| Browser ZIP | Open `LICENSE` next to `manifest.json`. |

This is an independent project. It is not affiliated with Atlassian or JetBrains.
