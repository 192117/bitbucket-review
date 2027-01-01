# Changelog

**English** · [Русский](CHANGELOG.ru.md) · [Project overview](README.md)

Each client has its own version.

## PyCharm · 0.13.1

- The plugin now ships under the [MIT license](https://github.com/192117/bitbucket-review/blob/main/LICENSE). The plugin JAR includes the full text in `META-INF/LICENSE`.

## VS Code · 0.2.1

- The VSIX for VS Code and VSCodium now declares the [MIT license](https://github.com/192117/bitbucket-review/blob/main/LICENSE) and includes its full text in `extension/LICENSE.txt`.

## Browser · 0.4.1

- The extension ZIP now includes the [MIT license](https://github.com/192117/bitbucket-review/blob/main/LICENSE) alongside `manifest.json`.

## PyCharm · 0.13.0

- Use JetBrains MCP to [find and review PRs across repositories](https://192117.github.io/bitbucket-review/en/mcp-projects.html) without switching tabs. Search for an issue, find PRs awaiting your review and compare diffs, commits and discussions.
- Search starts in the connected repository. In Bitbucket settings, select project keys or all repositories readable by one account. Changing scope resets draft and publication permissions.
- Prepare private drafts on several PRs. Check the target and confirm each submission separately in PyCharm.

## VS Code · 0.2.0

- In VS Code and VSCodium, [search projects, repositories and PRs through MCP](https://192117.github.io/bitbucket-review/en/mcp-projects.html) while keeping your current PR open. Choose the connected repository, selected projects or all repositories available to one account.
- Changing scope revokes the previous MCP key. Writes beyond the connected repository require explicit permission. Confirm each review submission in the editor.
- The extension rechecks the discussion before saving a draft reply and stops if the thread changed or was resolved.

## VS Code · 0.1.0

- Install one VSIX in VS Code or VSCodium. Open a Bitbucket Data Center pull request in the sidebar, compare files in native diff editors and mark files as viewed.
- Save draft comments on a pull request, file or line, reply to discussions and submit your review.
- [Connect an agent through MCP](https://192117.github.io/bitbucket-review/en/vscode-agents.html) to read diffs and threads. Grant access to drafts separately. Publishing requires confirmation in the editor.

## Browser · 0.4.0

- Open **Мои ревью** (My reviews) from the toolbar. Find PRs awaiting your review, your own PRs and PRs you participate in. Open a result directly in Changes. The list loads on demand.
- Compare the entire PR, a single commit, a range, or changes since your last review or visit. Revisit new and changed files while keeping viewed marks on unchanged versions.
- Filter discussions by your participation, drafts or new replies. Edit your Bitbucket drafts, step through them and preview the complete review before submitting. Changes refreshes discussions and drafts when you return to the tab.
- Search across the diff with **Ctrl / ⌘ + F**, including files outside the viewport. Copy links to code and discussions. Adjust syntax highlighting, whitespace highlighting and automatic folding.
- Choose a light, dark or automatic theme. Diagnostics stay off until you start a 20-minute session in Settings. Stop it early in Changes or the popup.

## Browser · 0.3.3

- Changes now loads your saved Bitbucket drafts when you open the tab or refresh the PR. Drafts you leave in Diff appear when you return to Changes without opening the Review menu.
- Draft replies stay visible while the original discussion is on an older page. Once you load that page, each reply appears under its parent.

## PyCharm · 0.12.1

- Filter authored PRs, pending reviews, unviewed files and unresolved threads through MCP. Read long messages in pages. Editing a long draft requires its complete original text.
- Agents receive the actual review outcome. Deleting a draft in the preview no longer reports a published review.
- Agent diff reads use one full patch with a PR revision check and reuse verified data. Confirmed draft changes on the same revision refresh the draft list without reloading the PR.
- Respect Retry-After for the same account after HTTP 429. Added an agent guide in English and Russian.

## PyCharm · 0.12.0

- Connect a client through JetBrains' built-in MCP server in PyCharm 2025.2–2026.3. Access is off by default for each project. Manual review remains available on 2025.1 and with MCP disabled.
- Let agents inspect diffs, commits, checks and discussions, open files, mark them viewed and prepare drafts in Bitbucket.
- Confirm draft edits and deletions, public comments, review decisions, thread resolution or reopening and branch checkout in the IDE.

## PyCharm · 0.11.0

- Install the same plugin ZIP on PyCharm 2025.1 through 2026.3. Existing installations keep their settings and update feed.
- Keep the native file tree, reviewer statuses and discussions. Combined diff is available from 2025.1.1. The original 2025.1 build opens individual files because its combined diff toolbar fails to initialize.
- Check the packaged plugin in all six PyCharm series. Limit downloads while streaming, including on the Java 21 runtime bundled with older IDEs.

## Browser · 0.3.2

- Check for updates in the popup settings on demand. GitHub Pages provides the version and the popup links to the matching release. Unpacked installations still require a manual update.
- Wait for the diff to finish loading in the PR refresh test. Releases include an installable ZIP and SHA-256 checksum.

## PyCharm · 0.10.0

- Publish the tested ZIP on a version tag and offer updates through a custom PyCharm repository on GitHub Pages.
- Search the PR file tree with `⌘ F` on macOS and `Ctrl F` on Windows and Linux. Windows paths are handled correctly when mapping Git remotes.
- Build with the Gradle Wrapper. Run an isolated PyCharm, a local Bitbucket fixture and an interactive JetBrains Starter and Driver test.
- Check the plugin on three operating systems in GitHub Actions. Compare local screenshots with the gallery or a previous full run.

## Browser · 0.3.1

- Start without a predefined server. Reject a preset host during packaging.
- Reset extension permissions, preferences, reading progress and local diagnostics from the popup.

## Browser · 0.3.0

- Choose an HTTPS server in the popup and grant access to that hostname.
- Read a continuous pull request diff with file navigation, viewed markers and per-commit comparisons.
- Reply to threads, review drafts, preview image attachments and submit review decisions.
- Collect an optional local diagnostic report for a single tab.

## PyCharm · 0.9.0

- Browse pull requests, timelines and file trees in the IDE.
- Review individual files or use the combined diff, with inline discussions and draft replies.
- Attach a repository automatically or select it manually. Local editing and branch checkout are separate actions.
- Support narrow tool windows, compact mode and scaled light and dark themes.
