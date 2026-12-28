# PyCharm 0.11.0 verification

**English** · [Русский](VERIFICATION.ru.md) · [Project overview](../README.md)

Local checks used macOS on Apple silicon, Gradle 9.3.1 and JDK 25. The plugin targets Java 21 and compiles against PyCharm 2025.1.

## Real PyCharm builds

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

## Results and scope

- The 11 JUnit tests passed. The archive checks cover the plugin ID, build range, Java bytecode, extensions, resources and embedded hosts. The ZIP only contains the production JAR.
- Checks covered PR navigation, reviewed files, diffs, threads, editing and deleting drafts, Markdown and attachments. A loopback HTTPS server simulated Bitbucket, including oversized chunked responses. Branch switching was simulated.
- Starter and Driver opened a temporary project in PyCharm 2026.3.2, activated the tool window and reached the connection check in settings. The 12 visual profiles on this build produced 588 screenshots across light and dark themes, standard and compact modes and three scales. Selected captures were inspected manually. Four screens passed the comparison with the previous [gallery](docs/design/README.md).
- Plugin Verifier reported 335 experimental API usages and up to 17 deprecated API usages per build. The seven verdicts, desktop run and full visual matrix apply to the build before the last headless TLS adjustment. Only the HTTP client and its nested classes changed in the JAR.
- In headless mode through 2026.1, the IDE can accept untrusted certificates automatically. The client now uses the system trust store there. The corrected HTTP client passed the HTTPS scenario on 2026.1.5.3 in an isolated test build. The final ZIP passed on 2025.1. The entire matrix was not repeated locally.

The [CI workflow](../.github/workflows/intellij.yml) checks macOS, Windows and Linux. No remote run, production Bitbucket access or changes to a working branch were part of this verification.

[Reproduction steps](../docs/development.md)
