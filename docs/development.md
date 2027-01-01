# Development

**English** · [Русский](development.ru.md) · [Project overview](../README.md)

Keep the full checkout. PyCharm and browser tests share [a synthetic activities response](../shared/fixtures/activities.json). Each client runs independently. Git ignores the generated files in each component.

## VS Code and VSCodium

Use Node.js 22 and npm. The loopback TLS test uses `openssl` to generate temporary certificates. From the repository root, install the locked development dependencies, run the tests and package one VSIX for both desktop editors.

```sh
cd vscode
npm ci
npm test
npm run package
```

Select `vscode/dist/BitbucketReview-VSCode-0.2.1.vsix` in **Extensions → … → Install from VSIX…**. See the [extension guide](../vscode/README.md) for connection and MCP settings.

From the repository root, run `python3 -B .github/release.py vscode` to validate the manifests, version and entry point, then generate the checksum and release notes in `build/release/vscode/`.

## Browser

Run from the repository root with Node.js 22 and Python 3.11 or newer. No npm packages are required.

```sh
cd browser
python3 -B build.py
node tests/preview.mjs
node --test tests/*.test.mjs
```

The Python script builds the manifest, JavaScript bundles and icons, checks syntax, and compares the ZIP contents with the inputs. The tests exercise the packaged scripts in Node with mocked browser APIs and synthetic responses. For interactive checks load the unpacked folder in `browser/dist/`. Test grant, revocation and reconnection on a dedicated test instance.

For an offline check, open `build/popup-preview.html` from the browser directory, select PR #17, compare two commits and return to the full PR. Follow the [browser example](examples.md#changes-in-the-browser) to check search and the review preview. Append `?theme=dark&mode=split` to `build/changes-preview.html` for the dark side-by-side layout.

## PyCharm

Run the Gradle 9.3.1 wrapper from `intellij/` with JDK 25, Git and Python 3.11 or newer. In PowerShell use `.\gradlew.bat` in place of `./gradlew`. Installing the finished plugin ZIP requires no build tools.

Gradle downloads PyCharm 2025.1 by default and targets Java 21. Gradle itself runs on JDK 25. To use a local IDE, set `PYCHARM_HOME` to the directory containing `lib`. Its version must match `-PpycharmVersion` (default `2025.1`). This macOS example uses JBR 25 from PyCharm 2026.3 and a project-local Gradle cache.

```sh
export JAVA_HOME=/Applications/PyCharm.app/Contents/jbr/Contents/Home
export GRADLE_USER_HOME="$PWD/.gradle/local"
```

Gradle compiles the optional tools against JetBrains Marketplace MCP `252.28238.29` and checks the archive's SHA-256. Supply a local copy with `-PmcpArchive=/path/to/mcpserver-252.28238.29.zip`. The plugin ZIP excludes the server JAR. The first `smoke` profile loads the ZIP with MCP disabled. The second checks native tool registration and schema generation on 2025.2 and later.

In CI on PyCharm 2026.3.2, [McpScenario](../intellij/src/testMcp/java/dev/bbreview/McpScenario.java) calls the built-in MCP dispatcher in the existing Xvfb desktop session. A local HTTPS fixture simulates Bitbucket. The scenario reads a PR and diff, creates, edits and deletes a draft, confirms IDE dialogs and checks denial without permission and on a changed revision. Only the isolated profile receives the test JAR. Check MCP transport and an external client separately with the [agent guide](agents.md).

For [multi-repository review](mcp-projects.md), the desktop scenario keeps `TEST/demo #12` selected while it reads and drafts on `OTHER/demo #12`. It also checks that narrowing the scope invalidates background IDs. The [VS Code tests](../vscode/test/api.test.cjs) use matching PR numbers in different projects to check the destination of drafts and confirmation requests.

| Goal | Command |
| --- | --- |
| Check the Windows, macOS and Linux launcher paths without starting PyCharm | `python3 -B test_launcher.py` |
| Package and inspect `dist/BitbucketReview-0.13.1.zip` | `./gradlew checkArchive` |
| Rerun tests on source changes | `./gradlew test --continuous` |
| Run JUnit, load the ZIP in disposable profiles and check compatibility | `./gradlew check verifyPluginStructure verifyPlugin` |
| Launch a separate development PyCharm | `./gradlew runIde` |
| Refresh the plugin in the running sandbox from another terminal | `./gradlew prepareSandbox_runIde` |
| Exercise the tool window and settings with JetBrains Starter and Driver | `./gradlew -PpycharmVersion=2026.3.2 testUi -x buildPlugin -x testClasses` |
| Capture 12 UI profiles | `./gradlew -PpycharmVersion=2026.3.2 visualMatrix -x buildPlugin -x testClasses` |

First run `./gradlew check verifyPluginStructure verifyPlugin` against 2025.1. To test the same ZIP and fixtures on another version, set its number in the command below. Unset `PYCHARM_HOME` to let Gradle fetch it. Keep the build directory between steps.

```sh
./gradlew -PpycharmVersion=2026.3.2 smoke verifyPlugin visual -x buildPlugin -x testClasses
```

Restart `runIde` for changes the IDE cannot reload dynamically. The `testUi` task requires a desktop or Xvfb on Linux. The existing `python3 -B build.py --https` and `python3 -B test-ide.py --https` commands delegate to Gradle. Omit the `--https` flags to skip tests that open a loopback socket.

### Demo pull request

Run `./gradlew demoBitbucket` in another terminal. Copy the printed URL including the port and `/ctx`. In the sandbox PyCharm select **Version Control → Bitbucket → Без Git…**. Use repository `TEST/demo`, user `reviewer` and test token `sample-token`. Disable SSL verification only for this loopback account with its temporary certificate. Open PR #12. Press Enter in the terminal to stop the server. All example data is synthetic and held in memory.

### Screenshot comparison

`./gradlew -PpycharmVersion=2026.3.2 compareVisual -x buildPlugin -x testClasses` checks four screens against the macOS [gallery](../intellij/docs/design/README.md). To check every profile, copy the previous `build/visual/BitbucketReview-<version>` into a separate directory and run `./gradlew -PpycharmVersion=2026.3.2 compareVisual -x buildPlugin -x testClasses -Pbaseline=/path/to/copy`. Match the OS, IDE build and fonts. Inspect the report and highlighted differences in `build/visual-diff/`. See the [design guide](../intellij/DESIGN.md).

## GitHub Actions

Code changes on `main` and pull requests run the affected client checks. Changes to shared files or release tooling run all three workflows. Markdown-only and gallery-only changes skip builds. You can also run any client workflow manually. Only pushing a new matching tag can publish a release.

Each build includes the root [MIT license](../LICENSE). The release check compares the packaged copy with that file.

| Client | Version | Tag | Checks |
| --- | --- | --- | --- |
| [PyCharm](../.github/workflows/intellij.yml) | [plugin.xml](../intellij/src/main/resources/META-INF/plugin.xml) | `intellij-v0.13.1` | Build, JUnit, ZIP loading in PyCharm 2025.1, Plugin Verifier and screenshots on Windows and Linux. Linux also checks the same ZIP on 2025.1.1 and the 2025.2–2026.3 series, with a desktop test under Xvfb on 2026.3.2. |
| [Browser](../.github/workflows/browser.yml) | [manifest.json](../browser/src/manifest.json) | `browser-v0.4.1` | ZIP validation, a synthetic preview and packaged script tests in Node.js 22. |
| [VS Code / VSCodium](../.github/workflows/vscode.yml) | [package.json](../vscode/package.json) | `vscode-v0.2.1` | TypeScript compilation, Node.js 22 tests, VSIX packaging and manifest checks on Windows and Linux. |

Checks have read access to repository contents. PyCharm reports and screenshots stay in `checks-<OS>` and `checks-<version>` for seven days. Successful builds outside pull requests save the archive, checksum and notes in `BitbucketReview-<OS>`, `BitbucketReview-vscode` or `BitbucketReview-browser`.

The six PyCharm compatibility checks start once Ubuntu verifies the ZIP. Publishing PyCharm requires Windows, Ubuntu and all six checks to pass. For VS Code, both the Windows and Ubuntu checks must pass. To check Apple Silicon separately, go to **Actions**, choose **PyCharm plugin** or **VS Code extension**, click **Run workflow** and select **Run only macOS (Apple Silicon)**. This optional run has its own queue and does not block publication.

For a desktop test failure, inspect the Starter screenshots in `checks-2026.3.2` alongside the `testUi` report. The Linux runner skips the Gradle Actions cache to leave room for the extracted IDE.

### Local verification

Use Python 3.10+ and install the site builder once in a virtual environment. From the repository root, run the following to check both languages, internal links, search indexes and release metadata. The tests use sample ZIP and VSIX files and work without building the clients.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r .github/pages-requirements.txt
.venv/bin/python -B -m unittest discover -s .github -p 'test_*.py'
```

On Windows, use `.venv\Scripts\python.exe` for the environment's interpreter. For a full local preview, build all three clients and run `.venv/bin/python -B .github/release.py preview`. The preview uses local packages and leaves Git tags untouched.

Look for packages and `.sha256` files in `build/release/{intellij,browser,vscode}/`. Run `shasum -a 256 -c *.sha256` from the client directory to verify. Open `build/preview/index.html` and inspect `updatePlugins.xml` and `browser.json`. Preview links point to future GitHub Release assets. Keep production exports, credentials, caches and IDE settings out of version control.

### GitHub Pages setup

Edit each guide in its original `.md` and `.ru.md` files. Add new pairs to `SECTIONS` in [docs_site.py](../.github/docs_site.py). The site builds its navigation, article outlines and offline search index from these guides. The English homepage lives at the site root and the Russian homepage under `ru/`.

The **Release and update feeds** workflow checks documentation on pull requests. A documentation push to `main` publishes the site without rebuilding clients. A push that also changes a plugin manifest defers deployment to the release tag or a manual run on `main`. Pages always reads guides from `main` and derives downloads, `updatePlugins.xml` and `browser.json` from verified stable releases.

Public updates require anonymous access to Pages and release assets. In the public repository, set **Settings → Pages → Build and deployment → Source → GitHub Actions** once. If deployment rules restrict the `github-pages` environment, allow tags `intellij-v*`, `browser-v*` and `vscode-v*` plus the `main` branch for recovery. See [GitHub Pages setup](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages). In a private repository releases stay private and Pages is skipped.

### Publishing a version

1. Update the client's `X.Y.Z` version, links in both project READMEs and the matching entries in [CHANGELOG.md](../CHANGELOG.md) and [CHANGELOG.ru.md](../CHANGELOG.ru.md). Keep the plugin ID stable. Check the ZIP or VSIX and preview locally.
2. Push the tested commit to `main`. At that commit run **only the pair of commands for the client you intend to release**. Each client ships independently.

```sh
git tag intellij-v0.13.1
git push origin intellij-v0.13.1
```

```sh
git tag browser-v0.4.1
git push origin browser-v0.4.1
```

```sh
git tag vscode-v0.2.1
git push origin vscode-v0.2.1
```

3. Open **Release and update feeds → source**. The [release workflow](../.github/workflows/release.yml) looks for the client's `main` push at the exact tagged commit. You can push the tag while checks are running.

    - On success, the release uses the tested archive by artifact ID. For PyCharm and VS Code this is the Ubuntu build from the required checks on `main`.
    - If the run failed or was cancelled, publication stops. Once the same run on `main` passes, rerun the release.
    - If there is no matching run or the artifact expired or was deleted, the tag runs the full checks for that client only.

4. **publish** checks the version against the tag, source manifest and archive, verifies SHA-256 and publishes the package, checksum and bilingual notes on GitHub Releases. Only this job receives `contents: write`. The built-in GitHub Actions token is sufficient.
5. The Pages job uses `pages: write` and `id-token: write`. It selects each client's highest stable release by numeric version, downloads the assets and verifies each archive. The [download page](https://192117.github.io/bitbucket-review/) lists only released clients. Check the [PyCharm XML](https://192117.github.io/bitbucket-review/updatePlugins.xml) and [browser version](https://192117.github.io/bitbucket-review/browser.json) as each becomes available. For VS Code, Pages lists the VSIX and its checksum. There is no separate update feed.

### Recovering the update catalog

If a release is available but the download page still lists an older version or an update feed returns 404, check the **pages** job. If it failed, check the Pages source and deployment rules above. If it succeeded, [allow up to 10 minutes for publication](https://docs.github.com/en/pages/getting-started-with-github-pages/creating-a-github-pages-site#viewing-your-published-site).

When multiple tags point to the same commit, a [second successful deployment may still serve the first catalog](https://github.com/actions/deploy-pages/issues/383). Prefer a separate commit for each client's release. To recover, use a newer commit on `main` and leave the published tags in place.

1. Open [Release and update feeds](https://github.com/192117/bitbucket-review/actions/workflows/release.yml), click **Run workflow**, select `main` and confirm.
2. The manual run skips **publish** and rebuilds **pages** from existing releases. It keeps the existing archives and skips the platform tests.
3. Verify the download links and versions in `updatePlugins.xml` and `browser.json` against GitHub Releases.

If the package itself needs a fix, ship a new version. Re-running publication compares the existing archive and checksum with the build and stops on a mismatch.
