# PyCharm plugin verification

**English** · [Русский](VERIFICATION.ru.md) · [Project overview](../README.md)

## 0.12.1 · Agent review

On macOS, one offline Gradle worker used the installed PyCharm 2026.3.2 SDK and the pinned MCP 252 API. All 19 focused JUnit tests passed. They cover permissions, filters, long messages, diff parsing and paging, cache behavior, anchors and a local HTTPS Bitbucket simulation. Three reads of the same file used one patch request and one revision check. The fixture also verified that a second client sent no request during a server pause.

[GitHub Actions](https://github.com/192117/bitbucket-review/actions/runs/52384687078) passed on Ubuntu and Windows. The Ubuntu ZIP passed all six PyCharm compatibility checks from 2025.1.1 through 2026.3.2, including the desktop test for the built-in MCP dispatcher and confirmation dialogs on 2026.3.2.

On Apple Silicon, PyCharm 2026.3.2 loaded the ZIP in an isolated profile with MCP disabled. With MCP enabled, the fixture verified 23 tool schemas, diff editors and review threads. The [published ZIP](https://github.com/192117/bitbucket-review/releases/tag/intellij-v0.12.1) has the same SHA-256 as the archive tested on the Mac. This check used synthetic data without a live Bitbucket account or external MCP client.

## 0.12.0 · JetBrains MCP

The local build used the installed PyCharm 2026.3.2 (263.9005.85), the pinned 252 MCP API and one Gradle worker. Ten focused JUnit tests passed, including a local HTTPS Bitbucket simulation. The tests cover access revocation, project and revision isolation, paging, line anchors and draft update conflicts. The ZIP passed the archive check.

An isolated PyCharm process loaded the plugin and synthetic fixtures. JetBrains generated 23 tool schemas. The settings form was checked at widths of 500 and 640 in Islands Dark. This check uses no MCP network listener or live Bitbucket account. A connected client, real pending-comment edits and the multi-version CI build remain unverified locally.

## 0.11.0 · Previous compatibility results

Local checks used macOS on Apple silicon, Gradle 9.3.1 and JDK 25. The plugin targets Java 21 and compiles against PyCharm 2025.1.

### Real PyCharm builds

Each IDE ran in a disposable profile with its bundled runtime. The first launch loaded the packaged plugin. The second added a separate fixture JAR and disabled the bundled GitHub and GitLab plugins.

| PyCharm | Build | Diff support | Plugin Verifier |
| --- | --- | --- | --- |
| 2025.1 | 251.23774.444 | Individual files | Compatible |
| 2025.1.1 | 251.25410.122 | Individual and combined | Compatible |
| 2025.2.6.5 | 252.28539.186 | Individual and combined | Compatible |
| 2025.3.6.4 | 253.33813.137 | Individual and combined | Compatible |
| 2026.1.5.3 | 261.27258.210 | Individual and combined | Compatible |
| 2026.2.7 | 262.13339.18 | Individual and combined | Compatible |
| 2026.3.2 | 263.9005.85 | Individual and combined | Compatible |

The toolbar in the first 2025.1 build fails to initialize in the combined viewer. The plugin opens the selected file on this build. The native tree supports row checkboxes from 2025.3. The footer and Space shortcut remain available on earlier builds.

### Results and scope

- The 11 JUnit tests passed. The archive checks cover the plugin ID, build range, Java bytecode, extensions, resources and embedded hosts. The ZIP only contains the production JAR.
- Checks covered PR navigation, reviewed files, diffs, threads, editing and deleting drafts, Markdown and attachments. A loopback HTTPS server simulated Bitbucket, including oversized chunked responses. Branch switching was simulated.
- Starter and Driver opened a temporary project in PyCharm 2026.3.2, activated the tool window and reached the connection check in settings. The 12 visual profiles on this build produced 588 screenshots across light and dark themes, standard and compact modes and three scales. Selected captures were inspected manually. Four screens passed the comparison with the previous [gallery](docs/design/README.md).
- Plugin Verifier reported 335 experimental API usages and up to 17 deprecated API usages per build. The seven verdicts, desktop run and full visual matrix apply to the build before the last headless TLS adjustment. Only the HTTP client and its nested classes changed in the JAR.
- In headless mode through 2026.1, the IDE can accept untrusted certificates automatically. The client now uses the system trust store there. The corrected HTTP client passed the HTTPS scenario on 2026.1.5.3 in an isolated test build. The final ZIP passed on 2025.1. The entire matrix was not repeated locally.

The [CI workflow](../.github/workflows/intellij.yml) checks macOS, Windows and Linux. No remote run, production Bitbucket access or changes to a working branch were part of this verification.

[Reproduction steps](../docs/development.md)
