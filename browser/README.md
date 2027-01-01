# Bitbucket Review · Changes

**English** · [Русский](README.ru.md) · [Project overview](../README.md)

Bitbucket Review 0.4.1 adds **Changes** next to **Diff** on a Bitbucket Server or Data Center pull request. Use the toolbar icon to find a PR, compare revisions, read replies and submit a review. The extension requires Chromium 120+ (Manifest V3) and uses your signed-in Bitbucket session. The interface is in Russian.

## Installation

1. Extract the browser ZIP from the [downloads page](https://192117.github.io/bitbucket-review/) to a folder you can keep in place. For a local build, use `browser/dist/BitbucketReview-0.4.1/`.
2. Open your browser's extensions manager and enable developer mode. Choose **Load unpacked** and select the folder containing `manifest.json`.
3. Open the extension popup and enter your server address, for example `https://bitbucket.example.org:8443`. Include only the HTTPS scheme, hostname and optional port. The extension reads the application path from the pull request URL.
4. Select **Включить на этом сервере** (Enable on this server) and grant access to the selected site. Sign in to Bitbucket as usual.
5. Open a pull request and choose **Changes**. If the page was already open, reload it or select **Открыть Changes в текущей вкладке** (Open Changes in this tab) in the popup.

If your PR URL starts with `https://bitbucket.example.org:8443/team/projects/…`, enter `https://bitbucket.example.org:8443`. Open the popup once on that PR so it learns the `/team` path for **Мои ревью** (My reviews).

To switch servers, open **Настройки → Отключить на этом сервере** (Settings → Disable on this server), then enter the new address. If you previously used a build with a preset server, enter the address again. Keep only one copy of the extension active on a given site.

## My reviews

Click the extension icon to load open PRs from your Bitbucket dashboard. The popup makes a request when you open it, switch lists, refresh or load another page. It does not poll in the background.

- **Ждут меня** (Awaiting my review) shows PRs where you are a reviewer with status `UNAPPROVED`. It excludes draft PRs. A `+` beside the count means more pages are available.
- **Я автор** (Authored by me) shows your open PRs. **Участвую** (Participating) shows the open PRs on your dashboard across roles.
- **Новый коммит** (New commit) means the PR tip differs from the commit Bitbucket recorded for your last review.

Search the loaded entries by PR number, title, author or repository. Select **Загрузить ещё** (Load more) to extend the search. Click a PR to open Changes in a new tab. If sign-in interrupts navigation, open **Changes** on the PR after signing in. The gear opens **Настройки** (Settings), where you can choose a theme and a compact list.

## Updates

Starting with 0.3.2, select **Настройки → Проверить обновления** (Settings → Check for updates) in the popup. This requests the version from GitHub Pages. If an update is available, choose **Открыть релиз** (Open release). If the feed is unavailable, check [GitHub Releases](https://github.com/192117/bitbucket-review/releases) manually.

Save any unfinished replies. Download `BitbucketReview-Browser-<version>.zip`, replace the contents of the same unpacked folder and click **Reload** on the extension card in your browser. Reload the PR tab. The extension never installs code automatically.

## Reviewing changes

[Follow the illustrated example](../docs/examples.md#changes-in-the-browser) to find a discussion in a 112-file PR and check the author's reply against the diff.

Open **Все изменения PR** (All PR changes) at the top of Changes. After you select a comparison, its name appears on this button.

| Choice | What you see |
| --- | --- |
| **Все изменения PR** (All PR changes) | The full review with discussions and drafts. Changes requests one patch and loads metadata, discussions and missing sections separately. |
| A single commit | Its changes relative to its first parent. A commit without a parent is unavailable. |
| **Диапазон коммитов** (Commit range) | Choose a starting and ending commit in the PR and click **Сравнить** (Compare). You see the difference between the two revisions. |
| **С моего ревью** (Since my review) | Changes from your last reviewed commit in Bitbucket to the current PR tip. |
| **С последнего посещения** (Since my last visit) | Changes from the PR tip remembered in this browser to the current tip. Opening the full PR can set this marker even if you submit nothing. |

All commit comparisons are **read-only**. Return to **Все изменения PR** to comment or submit a review. The two “since” options need a saved starting point and a different current tip. If a history rewrite removed the earlier commit from the PR, review the full diff.

For a second pass, open **Фильтры → Новые и изменённые** (Filters → New and changed) in the full PR. It keeps the full diff and shows files added or changed since the previous visit. The file badges need a local record from a PR with at most 2,000 files. Open **Обсуждения → Новые ответы** (Discussions → New replies) to find later replies from others in threads where you commented. The first visit establishes a baseline.

## Code and navigation

- Choose **Дерево** (Tree) or **Список** (List) and type part of a path. Under **Фильтры**, hide viewed files, select a file extension or show files with open discussions. The last option requires the complete discussion history. **Сбросить фильтры** clears file filters.
- Press **Ctrl + F** or **⌘ + F**, enter text and press **Enter** or **Найти** (Find). The search looks for literal text, ignoring case, in all diff lines in the selected comparison, even in filtered files. Changes may fetch missing diffs. **Enter** and **Shift + Enter** cycle through up to 500 matching lines. **Esc** closes search. If the results are incomplete, expand large files or retry failed loads before searching again.
- Use **Inline** or **Side-by-side**. In **Настройки просмотра** (View settings), toggle wrapping, syntax highlighting, automatic folding of viewed files, discussion visibility and keyboard shortcuts. **Игнорировать пробелы** tones down changes involving only spaces or tabs. Both original lines remain available for copying and commenting.
- Use the file header to copy a path. Hover over a line or focus its number to copy a Bitbucket link to that side and revision. In **Обсуждения**, use the copy icon on a published thread to link to the discussion.
- **J / K** move between files, **N / P** between threads and **V** toggles **Просмотрено** (Viewed). **Shift + F** toggles the tree and **Shift + D** switches diff layouts. Viewed applies to a particular file version and comparison. When the extension can identify you, it saves progress in this browser for 30 days.

## Discussions and drafts

1. Open **Обсуждения** for the PR or a file. **Мои обсуждения** shows threads you joined, **Мои черновики** shows threads with your drafts, and **Новые ответы** highlights follow-ups. The same choices under **Фильтры** narrow the file list. Select **Загрузить ещё** to include older activity.
2. Click **+** beside the line on the appropriate side, comment on a file, choose **Ответить** (Reply) or use **Ревью → Комментарий к PR** for a general comment. **В черновики** or **Ctrl / ⌘ + Enter** saves privately in Bitbucket. **Опубликовать сразу** posts immediately. You can resolve or reopen threads when Bitbucket permits it.
3. Changes loads drafts when you open or refresh the full PR. Returning to the tab checks for new replies and drafts when no menu or editor is open. If a draft from **Diff** or an IDE is missing, save unfinished text and choose **Обновить PR** (Refresh PR). When the PR itself changes, refresh the comparison.
4. Open **Ревью** (Review) to inspect all drafts. Use **Предыдущий** and **Следующий** to move between them or click a file location to jump to the discussion. **Изменить → Сохранить черновик** edits your existing draft in place when its location and permissions allow it. **Удалить** removes a single draft after confirmation.
5. Choose **Только комментарии** (Comments only), **Одобрить** (Approve) or **Запросить правки** (Request changes) as available. Click **Опубликовать всё** (Publish all) or, if you have no drafts, **Отправить решение** (Submit decision). Check the preview and click **Отправить** (Send). Publication includes your drafts from every client on this PR. Avoid changing them elsewhere during submission.

If a draft changed elsewhere, copy your unfinished text before refreshing. If Bitbucket could not confirm a write, check the PR on the server before retrying to avoid duplicate posts. After HTTP 429, wait for the countdown and select **Продолжить** (Continue) or **Повторить** (Retry) to resume loading. This does not resend a comment.

## Diagnostics and local data

Diagnostics are off by default. With a PR open, select **Настройки → Режим диагностики** (Settings → Diagnostics) in the extension popup. Recording covers one tab for up to 20 minutes. Use **Поставить метку** in Changes to mark an event. Click **Остановить** (Stop) in Changes or the popup, or turn off the setting. In Settings, download the JSON if needed and choose **Удалить журнал** (Delete log) before starting a new recording.

**Очистить отметки просмотра** clears local viewed markers, reading positions and visit history. For a full reset, save unfinished text and select **Настройки → Удалить локальные данные…**. After confirmation the extension closes Changes in all tabs, revokes site access and clears this installation's settings, progress and diagnostics. Your Bitbucket login, saved drafts and downloaded files remain intact. See [data use and permissions](../docs/privacy.md).

## Offline preview

Run these commands from `browser/` with Python 3.11 or newer and Node.js 22.

```sh
python3 -B build.py
node tests/preview.mjs
node --test tests/*.test.mjs
```

Open `build/popup-preview.html` for My reviews and select PR #17 to open Changes. You can also open `build/changes-preview.html` directly. Both previews use synthetic data. They work offline and simulate reads only. Browser permissions, sign-in and posting require a test server. See [data use and permissions](../docs/privacy.md).
