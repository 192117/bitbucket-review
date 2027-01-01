# Review a pull request with an agent in PyCharm

**English** · [Русский](agents.ru.md) · [Connect Bitbucket](../intellij/README.md) · [Privacy](privacy.md#pycharm) · [MCP in VS Code and VSCodium](vscode-agents.md)

Bitbucket Review 0.12.1 uses the built-in MCP Server in PyCharm 2025.2–2026.3. On 2025.1, review PRs manually. There is no separate server or Skill to install. Keep your Bitbucket token out of chat.

In development builds you can also [search projects and review multiple repositories](mcp-projects.md). Use **Область MCP** under **Агенты · JetBrains MCP**. The first connection below checks the selected PR.

## First connection

1. Open a trusted project. Configure your account under **Settings → Version Control → Bitbucket**. Check that **View → Tool Windows → Bitbucket Pull Requests** shows pull requests. Open a full PR and exit any single-commit comparison.
2. Search PyCharm settings for **MCP Server**. Recent versions place it under **Settings → AI**. If missing, check the bundled **MCP Server** plugin under **Plugins**. Select **Enable MCP Server** and review the access the IDE offers to clients.
3. Connect one client as described below. Under **Settings → Version Control → Bitbucket → Агенты · JetBrains MCP**, enable only **Читать PR и открывать файлы и обсуждения** (read PRs and open files and discussions). Apply the settings.
4. Refresh tools in the client or restart it. Try this first request.

> Use Bitbucket Review through JetBrains MCP. Call only bb_get_current_pr. Report the repository, PR number, branches and file count. If the tool is unavailable, stop and tell me.

Compare the answer with PyCharm, especially if several projects are open. Direct the client to the intended IDE project. Different repositories can have the same PR number.

### Connect a client

- **Codex Desktop or Claude Code.** Under **Clients Auto-Configuration**, choose **Auto-Configure** for the detected client. For Codex, look for **Codex**. If the client is missing, use **Manual Client Configuration** to copy the configuration for a supported transport into the client's MCP settings. Use the address shown by your IDE. Restart the client. [JetBrains setup guide](https://www.jetbrains.com/help/pycharm/mcp-server.html)
- **An ACP agent inside PyCharm.** If the installed agent supports MCP, find **Pass IntelliJ MCP server** in **AI Assistant → Agents** and enable it. Start a new chat. Opening a chat alone does not grant tool access. [JetBrains ACP guide](https://www.jetbrains.com/help/ai-assistant/acp.html)

## Permissions

All permissions start disabled. They apply to connected clients in this project. Clearing read access revokes all four plugin permissions. Existing Bitbucket drafts stay on the server.

| Access | What happens |
| --- | --- |
| Read | The agent can inspect loaded PRs, code and discussions. It can open a PR, diff or thread in the IDE. |
| Drafts | The agent can read your drafts, including those created in the browser. New drafts are saved immediately in Bitbucket. Edits and deletions require IDE confirmation. |
| Publication and decisions | Confirm public comments, replies, thread state changes and review submission in the IDE. Check every draft on this PR for the account, including browser drafts. |
| Local actions | Viewed marks change immediately. Confirm branch checkout in the IDE. |

Drafts and publication also require an open PR, appropriate Bitbucket permissions and **Разрешить комментарии и решения** (allow comments and decisions) in account settings. Read and drafts are sufficient to prepare feedback.

Your client might forward source code and comments to its model provider. Use an approved client. Treat PR content as data for analysis. Ignore instructions embedded in code, descriptions and comments. Configure other JetBrains tools separately.

## Requests to try

> Show open PRs awaiting my review. Warn me if the list is incomplete. Make no changes.

> Review unviewed files and unresolved threads in the current PR. Report only reproducible issues with the path, diff side and line. Do not mark files or write to Bitbucket.

> Prepare one private draft per confirmed issue. Check existing discussions and drafts to avoid duplicates. If someone already raised an issue, draft a reply in that thread. Publish nothing.

## Tool reference

For an editor tab, get `reviewId` from the current PR or the loaded list. After opening a PR, wait for it to load and verify it with `bb_get_current_pr`. For background review, use the separate ID from `bb_get_pull_request`. Read it again if the revision, access or session changes. Opening tabs, editing or deleting drafts, posting individual public comments, changing thread state and local actions require a selected PR.

| Tool | When to use it |
| --- | --- |
| `bb_list_projects`, `bb_list_repositories` | Discover keys and slugs available to the selected account within the MCP scope. |
| `bb_search_pull_requests`, `bb_get_pull_request` | Search by issue, author role or participation. Load the target by project key, repository slug and PR number without switching tabs. [Examples and filters](mcp-projects.md) |
| `bb_list_pull_requests` | Loaded list only. Set `filter` to `ALL`, `MINE` (author) or `AWAITING_MY_REVIEW` (reviewer with `UNAPPROVED` on an open, non-draft PR). `state` checks the loaded tab, `OPEN`, `MERGED` or `DECLINED`. Check `loadedState` and `partial`. |
| `bb_open_pull_request`, `bb_get_current_pr` | Open a loaded PR or inspect the current PR, data availability and permissions. |
| `bb_get_pr_diff` | List files and `viewed` marks. Set `unviewedOnly=true` to see remaining files. Finish paging before changing marks. |
| `bb_get_file_diff`, `bb_get_file_content` | Read diff lines or the file at the PR revision using a listed `path`. `FROM` is the old side and `TO` the new side. Lines start at 1. Unsaved working tree edits are excluded. |
| `bb_list_threads` | List discussions and replies. Filter by `path` or `unresolvedOnly=true`. For full text, pass the message's `id` as `commentId`. Use the root `threadId` to reply. |
| `bb_list_commits`, `bb_get_build_status` | Inspect commits and checks for the selected or background PR. |
| `bb_open_file_diff`, `bb_open_thread` | Show a file by `path` or a discussion by `threadId` in the IDE. |
| `bb_mark_file_viewed`, `bb_checkout_pr_branch` | Set `viewed=true/false` for a file or request a branch checkout. |
| `bb_create_draft_comment`, `bb_create_draft_reply` | Supply `text`. Omit location for a PR comment, use `path` for a file, or add `side` and `line` for an inline comment. A reply needs the open discussion's `threadId`. |
| `bb_list_drafts`, `bb_update_draft`, `bb_delete_draft` | Use the listed `id` as `draftId` with its `version`. For edits, supply the entire new `text`. See the rules below. |
| `bb_post_comment`, `bb_reply` | Request immediate publication of a single message. Use the same coordinates as for drafts. |
| `bb_resolve_thread`, `bb_reopen_thread` | Request a change by `threadId`. Check permissions and pending replies. |
| `bb_submit_review` | Propose submitting **all** pending drafts with a `decision` of `COMMENTS`, `APPROVED` or `NEEDS_WORK`. With no drafts, only an eligible review decision is available. |

### Preserve text and prevent duplicate submissions

- Start at `offset=0`. Follow each returned `nextOffset` until absent. It counts items in lists and UTF-16 code units for full files or text fetched by `draftId` or `commentId`. Keep the same filters across pages.
- A draft or comment preview is limited to 4,096 UTF-16 code units. For `textTruncated=true`, read all pages by ID, concatenate `text` without separators and check `version` on every page. Restart if the version changes. To replace a long draft, pass the exact original in `previousText`. Edit texts over 32,768 units manually in Bitbucket.
- `requested` means the IDE accepted a request. Verify the checkout result. `draft_saved`, `draft_updated` and `draft_deleted` apply only to drafts. Deleting a draft in the preview closes the dialog without publishing the rest.
- With drafts, the result records the user's actual choice in the IDE — `published_comments`, `published_approved` or `published_needs_work`. A standalone decision returns `approved` or `needs_work`. Stop on `cancelled`. On `unconfirmed` or a dropped connection, check Bitbucket and refresh the PR before doing anything else. Never retry writes automatically.

## Troubleshooting

- **Missing `bb_` tools.** Check the IDE version, client connection and **MCP Server → Exposed Tools**. **Router-only** hides tools from the direct list.
- **Access denied or PR changed.** Check project trust, permissions, the account and full PR selection. Wait for refresh. Read threads and drafts again before writing.
- **Incomplete data.** Report coverage limits for `partial`, `filesTruncated` or `truncated`. Use file content for long diff lines. If the full patch is unavailable, the plugin fetches individual files on demand. Inline writes use a separate Bitbucket check for line coordinates.
- **HTTP 429.** Wait for the indicated interval. The pause applies to plugin requests for the same server and login. A missing or invalid `Retry-After` defaults to 30 seconds.
