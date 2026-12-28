# Development

**English** · [Русский](development.ru.md) · [Project overview](../README.md)

Keep the full checkout. Both test suites use [the same synthetic activities response](../shared/fixtures/activities.json). Each runtime is standalone. Builds write to ignored `build/` and `dist/` directories inside the component.

## Browser

Run from the repository root with Node.js 22 and Python 3.11 or newer. No npm packages are required.

```sh
cd browser
python3 -B build.py
node tests/preview.mjs
node --test tests/*.test.mjs
```

The Python script builds the manifest, JavaScript bundles and icons, checks syntax, and compares the ZIP contents with the inputs. The tests exercise the packaged scripts in Node with mocked browser APIs and synthetic responses. For interactive checks load the unpacked folder in `browser/dist/`. Test grant, revocation and reconnection on a dedicated test instance.

## PyCharm

Run the Gradle 9.3.1 wrapper from `intellij/` with JDK 25, Git and Python 3.11 or newer. In PowerShell use `.\gradlew.bat` in place of `./gradlew`. Installing the finished plugin ZIP requires no build tools.

Gradle downloads PyCharm 2026.3.2 for the host OS. To reuse an existing installation set `PYCHARM_HOME` to the IDE directory containing `lib`. The following macOS example uses the bundled JBR and a project-local Gradle cache.

```sh
export PYCHARM_HOME=/Applications/PyCharm.app/Contents
export JAVA_HOME="$PYCHARM_HOME/jbr/Contents/Home"
export GRADLE_USER_HOME="$PWD/.gradle/local"
```

| Goal | Command |
| --- | --- |
| Package and inspect `dist/BitbucketReview-0.10.0.zip` | `./gradlew checkArchive` |
| Rerun tests on source changes | `./gradlew test --continuous` |
| Run JUnit, load the ZIP in disposable profiles and check compatibility | `./gradlew check verifyPluginStructure verifyPlugin` |
| Launch a separate development PyCharm | `./gradlew runIde` |
| Refresh the plugin in the running sandbox from another terminal | `./gradlew prepareSandbox_runIde` |
| Exercise the tool window and settings with JetBrains Starter and Driver | `./gradlew testUi` |
| Capture 12 UI profiles | `./gradlew visualMatrix` |

Restart `runIde` for changes the IDE cannot reload dynamically. The `testUi` task requires a desktop or Xvfb on Linux. The existing `python3 -B build.py --https` and `python3 -B test-ide.py --https` commands delegate to Gradle. Omit the `--https` flags to skip tests that open a loopback socket.

### Demo pull request

Run `./gradlew demoBitbucket` in another terminal. Copy the printed URL including the port and `/ctx`. In the sandbox PyCharm select **Version Control → Bitbucket → Без Git…**. Use repository `TEST/demo`, user `reviewer` and test token `sample-token`. Disable SSL verification only for this loopback account with its temporary certificate. Open PR #12. Press Enter in the terminal to stop the server. All example data is synthetic and held in memory.

### Screenshot comparison

`./gradlew compareVisual` checks four screens against the macOS [gallery](../intellij/docs/design/README.md). To check every profile, copy the previous `build/visual/BitbucketReview-<version>` into a separate directory and run `./gradlew compareVisual -Pbaseline=/path/to/copy`. Match the OS, IDE build and fonts. Inspect the report and highlighted differences in `build/visual-diff/`. See the [design guide](../intellij/DESIGN.md).

## GitHub Actions

Both workflows have read-only repository access. They upload build artifacts to workflow runs. Publishing a GitHub Release is a separate manual step.

| Client | Trigger | Version source |
| --- | --- | --- |
| Browser | Changes to the browser or shared files on main and PRs, manual run, or a `browser-v0.3.1` style tag | [manifest.json](../browser/src/manifest.json) |
| PyCharm | Changes to the plugin or shared files on main and PRs, manual run, or an `intellij-v0.10.0` style tag | [plugin.xml](../intellij/src/main/resources/META-INF/plugin.xml) |

The [PyCharm workflow](../.github/workflows/intellij.yml) builds, runs JUnit, loads the ZIP headlessly, runs Plugin Verifier and captures one visual profile on macOS, Windows and Linux. Linux also runs the interactive test under Xvfb. Reports and captures are kept for seven days in `checks-<OS>`. Successful runs outside pull requests include the installable ZIP in `BitbucketReview-<OS>`.

## Release checklist

1. Update only the shipping client's version, matching test paths and both language versions of the changelog. Keep its plugin identifier unchanged.
2. Run the corresponding suite and test the resulting ZIP. Inspect the tracked files and both levels of the PyCharm ZIP/JAR. Keep production exports, local reports, credentials and IDE settings out of version control.
3. For a release, use a tag matching the version and component. The matching workflow checks the tag and packages that client.
4. Extract the workflow artifact. Attach the inner installable ZIP to the matching release and include its checksum and supported versions. Do not attach the workflow wrapper or a repository source archive.
