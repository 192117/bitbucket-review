# PyCharm 0.9.0 verification

**English** · [Русский](VERIFICATION.ru.md) · [Project overview](../README.md)

Tested locally with PyCharm 2026.3.2, build 263.9005.85, on macOS.

- The package build verifies plugin entries and ZIP integrity, compiles Java tests separately and runs assertions. The shared activities example runs through the production discussion parser.
- The loopback HTTPS suite exercises authentication, certificate rejection, account-scoped TLS settings, review writes, draft deletion and attachment handling on synthetic responses.
- The isolated headless smoke test loads the packaged plugin and exercises settings, the pull request window, timeline, diff editors and review actions. The test fixtures are loaded separately from the distributable.
- The visual matrix renders 12 combinations of light and dark themes, normal and compact mode, and 100%, 125% and 150% scaling. The [gallery](docs/design/README.md) contains selected captures. Only a sample of the generated images was inspected manually.

The checks do not cover a live Bitbucket server, OS-level focus, interactive window management or compatibility with other IDE branches. The plugin uses JetBrains review APIs that may change between builds. Keep the compatibility bounds in place until the target SDK has been tested.

[Reproduction steps](../docs/development.md)
