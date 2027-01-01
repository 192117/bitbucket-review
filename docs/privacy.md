# Data use and permissions

**English** · [Русский](privacy.ru.md) · [Project overview](../README.md)

Bitbucket Review clients connect directly to the configured Bitbucket instance. A comment, draft, resolution or review decision changes state on that server.

## Browser

- The manifest declares optional HTTPS host access so that a server can be chosen at runtime. There is no preselected domain or required host grant. The popup requests a single hostname chosen by the user. Browser host permissions cover ports on that host. The extension also checks the configured origin, including its port, before starting the UI and authorizing API work.
- The extension uses your signed-in browser session. Changes makes same-origin requests. The **Мои ревью** (My reviews) popup requests open PRs from the selected Bitbucket dashboard when you open it, change lists, refresh or load another page. It keeps entries in memory while the popup is open. The extension requires no personal token. Enable it only on a trusted site because access also covers other applications on that origin.
- Path, PR and diff searches run locally. Diff search can request missing file changes from Bitbucket. The extension does not send search terms to the server. Copying a line or discussion link puts a Bitbucket URL on the clipboard, which may reveal the server, repository, path, revision or comment ID.
- Bitbucket stores drafts, including edits made in Changes. Your other clients can see them under the same account. **Опубликовать всё** (Publish all) submits all your drafts for the PR, including ones saved in other clients.
- The browser stores the server origin, application path and preferences locally. Viewed markers and reading positions use hashed keys scoped to your account, server, PR and comparison. Positions include the side, line and scroll offset. If the account cannot be identified, progress stays on the page.
- In the full PR view, a local `visit:v1:` record holds the visit time, the PR tip commit and the highest published comment ID seen. For up to 2,000 files, it also holds short hashes of file paths and versions for repeat-review badges. Larger lists omit the entire file map. These records contain no raw file paths, source text or comments. Progress and visit records expire after 30 days and are cleaned up when progress is next loaded.
- In the popup, **Настройки → Очистить отметки просмотра** clears viewed markers, reading positions and visit records. You can disconnect the server separately. **Удалить локальные данные…** closes open reviews, revokes site access and clears local and session storage for this extension instance. Downloaded files, your website login and server drafts remain intact.
- Diagnostics are off by default. **Настройки → Режим диагностики** starts recording in one PR tab for up to 20 minutes. Click **Остановить** in Changes or the popup to stop early. Browser session storage holds action categories, counters, layout measurements, timings, sizes and response statuses. The JSON export omits URLs, usernames, PR contents, search terms and tab IDs. Inspect it before sharing. **Удалить журнал** clears the session log. Remove downloaded copies separately and keep production diagnostics out of this repository.
- The popup requests `https://192117.github.io/bitbucket-review/browser.json` only when you click **Проверить обновления** (Check for updates). This request omits cookies, the referring URL, the installed version and Bitbucket data. GitHub receives ordinary network information such as the IP address. Versions are compared locally. Opening the release link is a separate user action.

## PyCharm

- JetBrains MCP access is off by default. Permissions apply to connected clients in the selected project. The Bitbucket tools omit credentials, connection settings and working copy paths. Code and PR text can still contain addresses, names or secrets. Clients may forward these to a model provider. Use a client and model approved for this data.
- Enabling drafts also exposes your browser drafts to the agent. Revoking access leaves saved drafts in Bitbucket. Other IDE tools have their own permissions.
- With [cross-repository access](mcp-projects.md), connected clients can read project names, repository names and PR data across the selected scope for one account. Changing scope clears MCP draft and publication permissions in the IDE project. Check the target of each review before confirming.
- After you add the custom repository, the IDE checks the XML on GitHub Pages and downloads the selected ZIP from GitHub Releases. These requests do not use your Bitbucket token.
- The personal HTTP token goes into the IDE's Password Safe. Account metadata and repository bindings use IDE settings. Keep TLS verification on. Disabling it for an account can expose credentials and source code to interception.
- The plugin starts with write actions disabled. Enabling them controls the UI and cannot grant missing Bitbucket permissions. Choose a token with only the permissions needed for your review.
- Local editing and branch checkout affect your working copy. Review the selected repository, branch and working tree before proceeding.

## VS Code and VSCodium

- The certificate preview uses a TLS handshake without credentials. If you confirm a server fingerprint, the editor saves that certificate with the workspace connection. Changing or disconnecting the account removes the association. The system trust store stays unchanged.
- Use a trusted workspace. The editor stores your personal HTTP token in SecretStorage for this workspace. Write access starts disabled and lasts for the session. Bitbucket still enforces the permissions of your token.
- MCP starts disabled. Enabling it starts a server on `127.0.0.1` for this window. Copied client settings include a temporary bearer token. Anyone with local access and that token can use the enabled tools. Keep the settings private. Changing access or reloading the window invalidates the old connection.
- Read access exposes PR text, diffs and published comments. A client may send them to its model provider. Use only approved clients. Draft access also exposes private drafts, including browser drafts. Review submission requires confirmation in the editor and publishes all your drafts on this PR. Disabling MCP leaves saved drafts in Bitbucket.
- [Expanding the scope](mcp-projects.md) lets this window's MCP clients see projects, repositories and PRs beyond the connected repository. Changing scope revokes the old key. Writing across repositories also requires your explicit consent.

## Reporting problems

Use a synthetic project and replace all server, repository, issue, user and file identifiers. Exclude credentials, cookies, HTTP headers, private diffs, full log files and source code from production systems. Reproduce the problem with a minimal example before sharing a screenshot.
