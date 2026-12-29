# Bitbucket Review · Changes

**English** · [Русский](README.ru.md) · [Project overview](../README.md)

This Chromium 120+ extension (Manifest V3) adds **Changes** next to **Diff** on a Bitbucket pull request. Scroll through all changed files, jump to a file in the tree, select a commit, reply to discussions and submit your review.

## Installation

1. Extract the browser ZIP to a folder you can keep in place. If you built it locally, use `dist/BitbucketReview-0.3.3/`.
2. Open your browser's extensions manager and enable developer mode. Choose **Load unpacked** and select the folder containing `manifest.json`.
3. Open the extension popup and enter your server address, for example `https://bitbucket.example.org:8443`. Include only the HTTPS scheme, hostname and optional port. The extension reads the application path from the pull request URL.
4. Select **Включить на этом сервере** (Enable on this server) and grant access to the selected site. Sign in to Bitbucket as usual.
5. Open a pull request and choose **Changes**. If the page was already open, reload it or select **Открыть Changes** (Open Changes) in the popup.

To switch servers, open **Настройки → Отключить на этом сервере** (Settings → Disable on this server), then enter the new address. If you previously used a build with a preset server, enter the address again. Keep only one copy of the extension active on a given site.

To reset the extension, first save any text you are editing. Select **Настройки → Удалить локальные данные…** (Settings → Delete local data). After confirmation, the extension closes Changes in all tabs, revokes site access and clears the server address, preferences, viewed markers, reading positions and diagnostic log. Your website session, drafts in Bitbucket and downloaded files remain intact. Each installation has its own storage.

## Updates

Starting with 0.3.2, select **Настройки → Проверить обновления** (Settings → Check for updates) in the popup. This requests the version from GitHub Pages. If an update is available, choose **Открыть релиз** (Open release). If the feed is unavailable, check [GitHub Releases](https://github.com/192117/bitbucket-review/releases) manually.

Save any unfinished replies. Download `BitbucketReview-Browser-<version>.zip`, replace the contents of the same unpacked folder and click **Reload** on the extension card in your browser. Reload the PR tab. The extension never installs code automatically.

## Reviewing changes

[Follow the illustrated example](../docs/examples.md#changes-in-the-browser) to find a discussion in a 112-file PR and check the author's reply against the diff.

- Scroll through the diffs or choose a path in the file tree. When the extension can identify your account, it saves viewed markers locally.
- For all changes, the extension requests a single patch for the pull request. It loads metadata, discussions and missing sections separately. Comparing a single commit with its first parent is read-only.
- Changes loads your saved Bitbucket drafts when you open the tab or refresh the PR. This includes drafts from Diff and PyCharm. Check the full list in **Ревью** (Review) before submitting.
- If an error appears after submission, check the server before retrying. A second click could post a duplicate.

## Offline preview

Run these commands from `browser/` with Python 3.11 or newer and Node.js 22.

```sh
python3 -B build.py
node tests/preview.mjs
node --test tests/*.test.mjs
```

Open `build/changes-preview.html` to see the interface with synthetic data and no Bitbucket connection. The preview does not exercise browser permissions or sign-in. See [data use and permissions](../docs/privacy.md).
