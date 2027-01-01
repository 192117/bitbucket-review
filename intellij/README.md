# Bitbucket Review for PyCharm

**English** · [Русский](README.ru.md) · [Project overview](../README.md)

The plugin adds the **Bitbucket Pull Requests** tool window, a discussion timeline, a file tree and diff views in the PyCharm editor. The same ZIP supports PyCharm 2025.1–2026.3. See [plugin.xml](src/main/resources/META-INF/plugin.xml) for build numbers. Enable Git support in the IDE.

On the original 2025.1 build (`251.23774.444`), **Открыть файл** opens the selected file diff. Native **Общий дифф** (combined diff) is available from 2025.1.1. In 2025.1 and 2025.2, press **Space** or use **Просмотрено** below the tree to mark files as viewed. From 2025.3, the tree also supports row checkboxes.

## Installation and connection

1. Go to **Settings → Plugins → ⚙ → Install Plugin from Disk** and select the plugin ZIP without extracting it. Restart PyCharm if prompted.
2. Open **Settings → Version Control → Bitbucket**, choose your Git remote and add an account. Enter the Bitbucket HTTPS base URL including the application path, your username and your personal HTTP access token.
3. Keep SSL verification enabled. If your server uses an internal certificate authority, configure the IDE to trust its certificate. Start in read-only mode and enable **Разрешить комментарии и решения** (Allow comments and review decisions) when needed.
4. Let the plugin detect the repository or choose **Вручную** (Manual) and enter the project key and repository slug from the URL. Use **Без Git…** (Without Git) if you have no local checkout.
5. Click **Проверить подключение** (Test connection), save the settings and open **View → Tool Windows → Bitbucket Pull Requests**.

## JetBrains MCP

[Connect Codex Desktop, Claude Code or an agent in PyCharm and browse the tool reference](../docs/agents.md)

In development builds, use **Область MCP** to [search projects and review multiple PRs](../docs/mcp-projects.md) from one account. The default keeps search within the connected repository.

PyCharm 2025.2–2026.3 can expose review tools to an agent. Regular review works without MCP. PyCharm 2025.1 hides the agent settings.

1. Search for **MCP Server** in PyCharm settings. Enable [JetBrains' built-in server](https://www.jetbrains.com/help/pycharm/mcp-server.html) and connect your client. If already connected, refresh its tools.
2. Open **Settings → Version Control → Bitbucket → Агенты · JetBrains MCP** in a trusted project. Start with read access. To prepare drafts, enable the draft option here and allow writes in the Bitbucket account settings.
3. Select the full PR in **Bitbucket Pull Requests**. The client gets a `reviewId` from `bb_get_current_pr`, file paths from `bb_get_pr_diff` and lines from `bb_get_file_diff`. Follow `nextOffset` for more results. Line numbers start at one. `FROM` is the old side and `TO` the new side.

The agent can open a PR from the loaded list and inspect commits, checks and discussions. Draft comments and replies go straight to Bitbucket. Editing or deleting a draft requires IDE confirmation. Separate options control publication and local actions. Viewed marks take effect immediately. You confirm checkout, public comments, review decisions and thread state changes in the IDE.

Review **all pending drafts** for your account on this PR before submitting, including browser drafts. If the PR or revision changes, wait for refresh and get the current `reviewId`. Check uncertain writes in Bitbucket before retrying. Turning off read access revokes all agent permissions for the project. [What the agent receives](../docs/privacy.md#pycharm)

## Updates

After the first plugin release, add the [custom repository](https://www.jetbrains.com/help/pycharm/managing-plugins.html) under **Settings → Plugins → ⚙ → Manage Plugin Repositories → +**. Paste this URL and save the settings.

```text
https://192117.github.io/bitbucket-review/updatePlugins.xml
```

- For a new installation, search for **Bitbucket Review** and install it from this repository.
- For an existing ZIP installation, select the repository under **Installed → Bitbucket Review → Additional Info → Updates from**. The **Choose where to get updates from** warning also links to this setting. You can keep the installed plugin.
- PyCharm offers newer compatible builds with the same ID, `dev.bbreview`. A local 0.12.1 installation will skip the 0.12.1 release. To download plugin updates and apply them on restart, enable the IDE-wide **Plugins → ⚙ → Update Plugins Automatically** option.

## Reviewing a pull request

Open a pull request and select a file or **Общий дифф** (Combined diff). Viewing a diff leaves your current branch unchanged. Before editing, check the local repository and branch. Use the separate checkout action to switch branches.

The timeline shows discussions, replies and drafts. Before submitting a review, check all pending messages, including those created in the browser. The available actions depend on your permissions and the state of the pull request.

[Build instructions](../docs/development.md) · [Design](DESIGN.md) · [Screenshots](docs/design/README.md) · [Verification](VERIFICATION.md)
