# Review a pull request with MCP in VS Code and VSCodium

**English** · [Русский](vscode-agents.ru.md) · [Install and connect](../vscode/README.md) · [Data and permissions](privacy.md#vs-code-and-vscodium) · [MCP in PyCharm](agents.md)

Open the PR under **Bitbucket Review → Пул-реквесты** (Pull requests) and wait for the file list. MCP starts disabled. Choosing an access mode starts a server on `127.0.0.1` for this window. Your agent must be able to reach that local address. No separate server or skills are required.

In development builds you can [review multiple repositories](mcp-projects.md) through **Настроить MCP → Область доступа** (Access scope). The first connection below checks the selected PR.

## 1. Choose agent permissions

Open the Command Palette with `⌘⇧P` on macOS or `Ctrl+Shift+P` on Windows and Linux. For a first check, choose **Bitbucket Review: Настроить MCP → Только чтение** (Configure MCP → Read only). Look for **Bitbucket MCP · Только чтение** in the status bar.

| MCP mode | What the agent can do |
| --- | --- |
| **Только чтение** (Read only) | Read PRs, diffs and published discussions. Open PRs and file diffs in the editor. |
| **Черновики** (Drafts) | Also read and save private drafts in Bitbucket. Publication is disabled. |
| **Публикация с подтверждением** (Publish with confirmation) | Also request review submission. You make the final decision in the editor. |

For **reading and drafting**, first run **Bitbucket Review: Разрешения на запись** (Write permissions) or click the shield in the **Обсуждения** (Discussions) header. Check the repository and click **Разрешить** (Allow). Then choose **Настроить MCP → Черновики**. The shield allows writes in the editor until the window closes. Agent permissions are separate.

## 2. Connect Codex

1. Selecting a mode closes the menu. Run **Bitbucket Review: Настроить MCP** **again** or click **Bitbucket MCP** in the status bar.
2. Select **Скопировать конфигурацию Codex** (Copy Codex configuration). This option appears only while the server is running. The clipboard now contains a TOML block with a temporary key. **Keep it out of chats, repositories and bug reports.**
3. Paste the block at the end of your personal `~/.codex/config.toml` (by default `%USERPROFILE%\.codex\config.toml` on Windows). If `[mcp_servers.bitbucket_review]` already exists, replace only that section. Save the file. [Codex MCP settings](https://developers.openai.com/codex/mcp/)
4. Refresh the client's tools or restart Codex. Keep the VS Code or VSCodium window with the selected PR open.

The reopened menu shows the active mode in its title, **Черновики** (Drafts) in this example. Choose **Скопировать конфигурацию Codex** just below the three modes.

[![Reopened MCP menu in VSCodium with commands to copy Codex and MCP configurations](../.github/site/vscodium-mcp.png)](../.github/site/vscodium-mcp.png)

For another client, choose **Скопировать конфигурацию MCP** (Copy MCP configuration) if it accepts JSON with `servers`, `url` and `headers`. If the editor's built-in client already lists **Bitbucket Review**, skip manual registration for that client.

## 3. Check the connection

Send the following request to the agent without any settings or keys.

> Use only the bitbucket_review server from VS Code or VSCodium. Call only bb_get_current_pr. Report the repository, PR number, source and target branches, changed file count and draft permissions. If the tool is unavailable, stop.

Compare the result with **Изменения** (Changes). If the repository or PR differs, select the intended PR in the same window and repeat the check.

## Review and draft comments

> Read the diffs of unviewed files and the unresolved discussions. Report only reproducible issues with the path, line and impact. Make no changes.

> For the findings we agreed on, check the discussions and my drafts. Save one private draft for each new issue. Publish nothing.

The second request writes to Bitbucket. Before submitting a review, check **all your drafts on this PR**, including those saved in PyCharm or the browser. Use an approved client, as it may send code and comments to its model provider.

## MCP tools

- `bb_list_projects` and `bb_list_repositories` show the allowed scope. `bb_search_pull_requests` finds PRs. Use `bb_get_pull_request` with the project key, repository slug and PR number to get a separate `reviewId` without switching tabs. [Examples and filters](mcp-projects.md)

- `bb_list_pull_requests` lists loaded PRs. `bb_open_pull_request` and `bb_open_file_diff` change the editor selection.
- `bb_get_current_pr` returns `reviewId`, `canDraft` and `canRequestPublication`. Request a fresh ID when the PR or revision changes.
- Pass `reviewId` to `bb_get_pr_diff` for the file list, `bb_get_file_diff` for a patch by path and `bb_list_threads` for discussions. While a response contains `nextOffset`, use it as the next `offset` with the same filters.
- `bb_list_drafts` lists private drafts. `bb_create_draft_comment` saves a PR, file or line comment. `bb_create_draft_reply` saves a reply to an open thread. If the connection drops, refresh the PR and check the drafts before retrying.
- `bb_submit_review` requests confirmation in the editor. Only the publication mode exposes it.

## Troubleshooting

- **The copy option is missing.** Select a mode and reopen the menu. If prompted to enable **Разрешения на запись**, use the shield or choose **Только чтение**.
- **Tools disappeared after a restart or the client reports HTTP 401.** Changing modes or scope, closing or reloading the editor window invalidates the key. Enable MCP, copy the new block, replace the old one in the client and refresh the connection.
- **You shared the key or want to end the session.** Choose **Настроить MCP → Выключить** (Off) and remove the obsolete block from your personal settings. Drafts remain in Bitbucket.
