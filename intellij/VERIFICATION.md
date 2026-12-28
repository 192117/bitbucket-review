# PyCharm 0.10.0 verification

**English** · [Русский](VERIFICATION.ru.md) · [Project overview](../README.md)

Local environment · macOS, PyCharm 2026.3.2 (263.9005.85), JBR 25 and Gradle 9.3.1.

## Automated checks

- The build inspects the ZIP and nested JAR, checks the plugin ID, version, registered classes, resources and embedded hosts, and keeps test classes separate.
- All ten JUnit tests passed. They cover repository mappings, Git blobs, diffs, the shared discussion fixture, formatting, attachments and the local HTTPS service. Synthetic requests exercise authentication, certificate rejection, account-scoped TLS settings, review writes and draft deletion.
- The smoke test first loads the packaged plugin in a disposable PyCharm profile. A second profile adds test fixtures to exercise the inbox, PR tab reuse, file filtering, diff navigation, inline replies and the comment editor. Branch switching is simulated.
- The Starter and Driver desktop test opened a temporary project, showed **Bitbucket Pull Requests**, followed **Связать репозиторий…** and found the connection check in settings. The resulting settings window was also checked visually.
- The visual run produced 588 PNGs, 49 per profile, across light and dark themes, normal and compact density and 100%, 125% and 150% scaling. A sample was inspected manually. Four dark 100% screens were compared automatically with the [reference gallery](docs/design/README.md).
- Plugin Verifier reported compatibility and 300 usages of experimental APIs. The result applies to this PyCharm build only. Recheck before expanding the compatibility range.

## Scope

The [CI workflow](../.github/workflows/intellij.yml) checks macOS, Windows and Linux. Consult the corresponding run for platform results. Local checks do not exercise a live Bitbucket server or a real working branch.

[Reproduction steps](../docs/development.md)
