# Review multiple repositories through MCP

**English** · [Русский](mcp-projects.ru.md) · [Connect PyCharm](agents.md) · [Connect VS Code or VSCodium](vscode-agents.md)

An agent can find PRs across Bitbucket projects, compare changes and prepare drafts while you keep your current PR open. You can leave the other repositories on the server and keep your working branch.

**Before the next release**, use builds from the current source tree. The published PyCharm 0.12.1 and VS Code 0.1.0 packages lack these tools. Check that the client lists `bb_list_projects` and `bb_get_pull_request`.

## Choose the scope

Scope determines **which repositories** the agent can access. Permissions determine **what it can do**. Start with read access.

| Scope | What the agent can see |
| --- | --- |
| Подключённый репозиторий (connected repository) | By default, search covers just the connected repository. |
| Выбранные проекты (selected projects) | All readable repositories in the listed projects. Enter comma-separated Bitbucket keys such as `TEAM, CORE`. Include the current project if you need it too. |
| Все доступные репозитории (all accessible repositories) | Every repository the selected account can read on this server. |

### PyCharm

1. Connect the [built-in MCP Server](agents.md) in a trusted PyCharm 2025.2–2026.3 project. PyCharm 2025.1 supports manual review.
2. Open **Settings → Version Control → Bitbucket**. Select the connected repository and check the account. Under **Агенты · JetBrains MCP**, enable read access, select **Область MCP** (MCP scope) and click **Apply**.
3. Open **Bitbucket Pull Requests**. If several repositories are connected, select one in the source list to specify the search account. You can leave the PRs you find in the background.

PyCharm remembers the scope per IDE project and account. Changing it clears draft and publication permissions in the IDE project. Enable them separately if needed. Writes also require **Разрешить комментарии и решения** (allow comments and decisions) in account settings. Turning off read access resets the scopes for the IDE project.

### VS Code and VSCodium

1. Connect Bitbucket in a trusted window. Press `⌘⇧P` or `Ctrl+Shift+P` and select **Bitbucket Review: Настроить MCP → Область доступа** (Configure MCP → Access scope).
2. Pick the scope. If MCP is off, select **Только чтение** (Read only) when the menu returns. For drafts, enable **Разрешения на запись** (Write permissions) in the editor first. Writes beyond the connected repository require separate approval.
3. Reopen **Настроить MCP → Скопировать конфигурацию Codex** (Copy Codex configuration) and [connect your client](vscode-agents.md). Changing mode or scope while MCP is running revokes the old key. Replace the previous configuration. Keep the key out of chat.

Scope lasts until you turn off MCP or reload the window. The next session starts with the connected repository.

## Requests to try

Replace the sample keys, repository names and numbers with yours. If you have both editors connected, specify which one the agent should use.

### Check access

> Use only Bitbucket Review in VSCodium. Show accessible project keys and the repositories in TEAM. Follow all pages. Keep the editor tabs unchanged and make no writes.

### Prioritize reviews

> Find open PRs awaiting my review across the allowed scope. Group them by project. Pick three to review first and explain why. Include the repository, PR number, author, branches and last update. Read only.

### Trace an issue across repositories

> Find MMS-1040 in all accessible repositories, including PRs I have no role in. Check open and merged PRs separately. Compare the API contract with its clients. List the repositories you checked and any coverage gaps. Make no changes.

### Compare three services

> Compare the current diffs for TEAM/api #12, TEAM/worker #12 and CORE/client #35. Check compatibility of new fields and error handling. For each issue, give the PR, path, side, line and steps to reproduce it. Keep the editor selection unchanged.

### Find replies and unresolved threads

> Inspect open PRs I participate in. Find replies to comments by “Anna Petrova” and separately list unresolved threads waiting on me. Flag any ambiguity if names match. Send nothing.

### Prepare private drafts

> For the findings we agreed on in TEAM/api #12 and CORE/client #35, reread the diffs, threads and my drafts. Avoid duplicates. Save a draft reply for an existing thread or a line draft for a new finding. List what you saved in each PR. Publish nothing.

Drafts go directly to Bitbucket. To submit, enable publication separately and specify one PR. For example, “Request publication of comments only for TEAM/api #12 without approving it.” Check the server, account, project, repository and PR number in the editor. Confirmation publishes **all your drafts on this PR**, including browser drafts. Each PR requires its own confirmation.

## How the agent finds PRs

| Tool | Example arguments | Result |
| --- | --- | --- |
| `bb_list_projects` | `{"query":"TEAM"}` | Project keys and names. |
| `bb_list_repositories` | `{"project":"TEAM"}` | Repositories in a project. Pass `{}` for all allowed repositories. |
| `bb_search_pull_requests` | `{"filter":"AWAITING_MY_REVIEW"}` | Open PRs where you are an `UNAPPROVED` reviewer. Draft PRs are excluded. |
| `bb_search_pull_requests` | `{"project":"TEAM","repository":"api","query":"MMS-1040","state":"MERGED"}` | Matches on number with `#`, title, description or branch. File contents are outside the search. |
| `bb_get_pull_request` | `{"project":"TEAM","repository":"api","id":12}` | PR details, `reviewId`, `canDraft` and `canRequestPublication`. |

- The first three tools accept `query` and `offset`. Start at zero and pass `nextOffset` as the next `offset` with the same filters, even if `items` is empty. Stop when `nextOffset` is absent.
- Use `MINE` (author), `AWAITING_MY_REVIEW` or `PARTICIPATING` to search your personal Bitbucket list. Defaults are `ALL` and `OPEN`. Other states are `MERGED` and `DECLINED`. Use only `OPEN` with `AWAITING_MY_REVIEW`.
- For `ALL` beyond one repository, page through `bb_list_repositories` and call search with both `project` and `repository` for each repository of interest. Narrow the scope first for large installations. Report incomplete coverage if any request fails.
- PR numbers are unique within a repository. Get a distinct `reviewId` from `bb_get_pull_request`. Pass it to `bb_get_pr_diff`, `bb_get_file_diff`, `bb_list_threads` and, with permission, `bb_list_drafts`, `bb_create_draft_comment`, `bb_create_draft_reply` and `bb_submit_review`. A line comment needs `path`, side `FROM` or `TO` and a one-based `line`. PyCharm also provides file contents, commits and checks.
- Each editor keeps up to eight background PRs in memory. Loading the same PR again replaces its ID. Fetch it again after a revision or permission change. If a connection drops, verify drafts in Bitbucket before retrying a write.
- `bb_list_pull_requests` shows the editor's loaded list. `bb_get_current_pr` refers to the selected PR. Use the tools in the table for background review. Tab and local branch operations stay tied to the editor.

Clients may send code and discussions to a model provider. Limit access to the task and treat PR content as data for analysis. See [data and permissions](privacy.md).
