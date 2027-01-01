# Bitbucket Review for VS Code and VSCodium

**English** · [Русский](README.ru.md) · [Project overview](../README.md) · [Data and permissions](../docs/privacy.md)

Version 0.1.0 supports desktop VS Code and VSCodium 1.102 or later on macOS, Windows and Linux. It opens Bitbucket Data Center pull requests in the native diff editor. You can review changes without switching branches. The extension's commands are in Russian.

## Install and connect

1. [Download the VSIX](https://github.com/192117/bitbucket-review/releases/download/vscode-v0.1.0/BitbucketReview-VSCode-0.1.0.vsix) for either editor. Choose **Extensions → … → Install from VSIX…**, select the file and reload the window if prompted. For updates, install the new VSIX from the [downloads page](https://192117.github.io/bitbucket-review/) the same way.
2. Open a trusted folder. Select **Bitbucket Review** on the Activity Bar and click **Подключить Bitbucket**. You can also search the Command Palette for **Подключить репозиторий** (Connect repository).
3. Paste the HTTPS URL of a repository or PR, such as `https://bitbucket.example.org/projects/APP/repos/service/pull-requests/42`. Check the host, then enter your Bitbucket username and personal HTTP access token. The editor keeps the token in SecretStorage for this workspace.

If the editor does not trust the Bitbucket certificate authority, it shows the server's SHA-256 fingerprint during setup. Verify the fingerprint with your administrator over a separate channel. Select **Отпечаток совпадает** (Fingerprint matches) only after verification. Otherwise, select **Отмена** (Cancel).

Trust applies only to this connection in the current workspace. After certificate rotation, run **Подключить репозиторий** again. If the hostname or validity dates are wrong, contact the server administrator.

## Review a PR

[Follow the VSCodium example](../docs/examples.md#vs-code-and-vscodium) to go from the combined diff to a line discussion and check how the tests cover a refund limit.

- **Пул-реквесты** (Pull requests) shows all open PRs. Use the filter to see PRs awaiting your review or your own PRs. Select a PR.
- **Изменения** (Changes) opens individual files or **Открыть общий дифф** (Combined diff). Mark files as viewed and hide them as you go.
- **Обсуждения** (Discussions) shows threads and private drafts. To write, click the shield **Разрешения на запись** (Write permissions) for this session. You can draft a PR comment, a file comment or a reply. For **Черновик к строке** (Line draft), select a line within a diff hunk returned by Bitbucket.

Drafts are saved immediately in Bitbucket. Before confirming **Отправить ревью** (Submit review), check **all your drafts on this PR**, including those saved in the browser. Refresh the PR if a write result is uncertain.

## Connect an agent through MCP

In development builds, **Настроить MCP → Область доступа** lets you [review multiple repositories](../docs/mcp-projects.md) without changing the selected PR. Changing scope rotates the key. Copy the new configuration after choosing a scope.

1. Open a PR. In the Command Palette, run **Bitbucket Review: Настроить MCP → Только чтение** (Read only). MCP starts disabled.
2. **Reopen the same menu** or click **Bitbucket MCP** in the status bar. For Codex, select **Скопировать конфигурацию Codex** and paste the block into your personal `~/.codex/config.toml`. Other clients can use **Скопировать конфигурацию MCP** (JSON). Keep the temporary key out of chat and Git.
3. Keep this editor window open, refresh the client's tools and test the connection.

> Call only bb_get_current_pr. Report the PR number, branches and changed file count.

For private drafts, enable **Разрешения на запись** (shield in Discussions), then choose **Настроить MCP → Черновики**. Changing modes or reloading the window invalidates the previous key. Copy the new configuration and replace the old section in your client.

See the [MCP guide for VS Code and VSCodium](../docs/vscode-agents.md) for permissions, example requests, tool names and troubleshooting.
