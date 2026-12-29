# Bitbucket Review for VS Code and VSCodium

**English** · [Русский](README.ru.md) · [Project overview](../README.md) · [Data and permissions](../docs/privacy.md)

Version 0.1.0 supports desktop VS Code and VSCodium 1.102 or later on macOS, Windows and Linux. It opens Bitbucket Data Center pull requests in the native diff editor. You can review changes without switching branches. The extension's commands are in Russian.

## Install and connect

1. In **Extensions → … → Install from VSIX…**, select the local `vscode/dist/BitbucketReview-VSCode-0.1.0.vsix`. Reload the window if prompted.
2. Open a trusted folder. Select **Bitbucket Review** on the Activity Bar and click **Подключить Bitbucket**. You can also search the Command Palette for **Подключить репозиторий** (Connect repository).
3. Paste the HTTPS URL of a repository or PR, such as `https://bitbucket.example.org/projects/APP/repos/service/pull-requests/42`. Check the host, then enter your Bitbucket username and personal HTTP access token. The editor keeps the token in SecretStorage for this workspace.

If the editor does not trust the Bitbucket certificate authority, it shows the server's SHA-256 fingerprint during setup. Verify the fingerprint with your administrator over a separate channel. Select **Отпечаток совпадает** (Fingerprint matches) only after verification. Otherwise, select **Отмена** (Cancel).

Trust applies only to this connection in the current workspace. After certificate rotation, run **Подключить репозиторий** again. If the hostname or validity dates are wrong, contact the server administrator.

## Review a PR

- **Пул-реквесты** (Pull requests) shows all open PRs. Use the filter to see PRs awaiting your review or your own PRs. Select a PR.
- **Изменения** (Changes) opens individual files or **Открыть общий дифф** (Combined diff). Mark files as viewed and hide them as you go.
- **Обсуждения** (Discussions) shows threads and private drafts. To write, click the shield **Разрешения на запись** (Write permissions) for this session. You can draft a PR comment, a file comment or a reply. For **Черновик к строке** (Line draft), select a line within a diff hunk returned by Bitbucket.

Drafts are saved immediately in Bitbucket. Before confirming **Отправить ревью** (Submit review), check **all your drafts on this PR**, including those saved in the browser. Refresh the PR if a write result is uncertain.

## Connect an agent through MCP

1. In **Пул-реквесты**, choose **Настроить MCP → Только чтение** (Read only). MCP starts disabled.
2. VS Code registers the server automatically when the MCP provider API is available. For an external client, open the same menu and select **Скопировать конфигурацию Codex** (TOML with `http_headers`) or **Скопировать конфигурацию MCP** (JSON with `servers`, `url` and `headers`). Paste it into the client's private settings and refresh its tools.
3. Test the connection with an open PR.

> Call only bb_get_current_pr. Report the PR number, branches and changed file count.

Use the returned `reviewId` for `bb_get_pr_diff`, `bb_get_file_diff` and `bb_list_threads`. Follow `nextOffset` for more results. Get a fresh ID when the PR changes.

With write permissions enabled, **Черновики** (Drafts) also lets the agent read and save private drafts using `bb_list_drafts`, `bb_create_draft_comment` and `bb_create_draft_reply`. **Публикация с подтверждением** (Publish with confirmation) adds `bb_submit_review`. You confirm the request in the editor.

Choose **Выключить** to stop MCP. The copied configuration contains a temporary access token. Keep it out of chat and version control. Copy it again after changing access or reloading the window.
