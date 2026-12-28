# Data use and permissions

**English** · [Русский](privacy.ru.md) · [Project overview](../README.md)

Bitbucket Review uses the configured Bitbucket instance directly. Neither client requires a separate application backend. A comment, draft, resolution or review decision changes state on that server.

## Browser

- The manifest declares optional HTTPS host access so that a server can be chosen at runtime. There is no preselected domain or required host grant. The popup requests a single hostname chosen by the user. Browser host permissions cover ports on that host. The extension also checks the configured origin, including its port, before starting the UI and authorizing API work.
- The extension uses the browser's signed-in session and same-origin requests. It does not ask for a personal token. The host grant covers the website, including other applications on the same origin. Enable it only on a trusted Bitbucket site.
- The origin, display preferences and reading progress are local to the browser. The popup can remove the selected server and clear reading progress separately. Changing the server does not delete drafts stored by Bitbucket. The full reset in the popup closes open reviews, revokes site access and clears local and session storage for this extension instance. It leaves downloaded files, the site login and server drafts in place.
- Optional diagnostics record action categories, counters, timings and response statuses in browser session storage for one tab. The capture lasts up to 20 minutes. Exporting writes a local JSON file. Inspect it before sharing and never include production diagnostics in this repository.
- Only clicking **Check for updates** requests `https://192117.github.io/bitbucket-review/browser.json`. This request omits cookies, the referring URL, the installed version and Bitbucket data. GitHub receives ordinary network information such as the IP address. Versions are compared locally. Opening the release link is a separate user action.

## PyCharm

- JetBrains MCP access is off by default. Permissions apply to connected clients in the selected project. The Bitbucket tools omit credentials, connection settings and working copy paths. Code and PR text can still contain addresses, names or secrets. Clients may forward these to a model provider. Use a client and model approved for this data.
- Enabling drafts also exposes your browser drafts to the agent. Revoking access leaves saved drafts in Bitbucket. Other IDE tools have their own permissions.
- After you add the custom repository, the IDE checks the XML on GitHub Pages and downloads the selected ZIP from GitHub Releases. These requests do not use your Bitbucket token.
- The personal HTTP token goes into the IDE's Password Safe. Account metadata and repository bindings use IDE settings. Keep TLS verification on. Disabling it for an account can expose credentials and source code to interception.
- The plugin starts with write actions disabled. Enabling them controls the UI and cannot grant missing Bitbucket permissions. Choose a token with only the permissions needed for your review.
- Local editing and branch checkout affect your working copy. Review the selected repository, branch and working tree before proceeding.

## Reporting problems

Use a synthetic project and replace all server, repository, issue, user and file identifiers. Exclude credentials, cookies, HTTP headers, private diffs, full log files and source code from production systems. Reproduce the problem with a minimal example before sharing a screenshot.
