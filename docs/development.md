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

The build reads a macOS PyCharm application bundle. Use PyCharm 2026.3.2 (build 263.9005.85), its bundled JBR with `javac`, Git and Python 3.11 or newer. The default SDK location is `/Applications/PyCharm.app/Contents`. If PyCharm is installed elsewhere, set `PYCHARM_HOME` to its `Contents` directory.

Run these commands from the repository root.

```sh
cd intellij
python3 -B build.py --https
python3 -B test-ide.py --https
```

The HTTPS suite uses a temporary loopback server and a test certificate. Omit both `--https` flags if loopback sockets are unavailable. The IDE smoke test runs the packaged plugin in a disposable headless profile. For visual changes follow [the design guide](../intellij/DESIGN.md) and run `python3 -B test-ide.py --matrix`.

## GitHub Actions

Both workflows have read-only repository access. They upload build artifacts to workflow runs. Publishing a GitHub Release is a separate manual step.

| Client | Trigger | Version source |
| --- | --- | --- |
| Browser | Changes to the browser or shared files on main and PRs, manual run, or a `browser-v0.3.1` style tag | [manifest.json](../browser/src/manifest.json) |
| PyCharm | Manual run or an `intellij-v0.9.0` style tag | [plugin.xml](../intellij/src/main/resources/META-INF/plugin.xml) |

Before running the PyCharm workflow, set two **repository variables** under **Settings → Secrets and variables → Actions → Variables**. Use the official JetBrains ARM64 DMG for the supported build on the macOS runner. Set `PYCHARM_DMG_URL` to its HTTPS download URL under `download.jetbrains.com/python/` and `PYCHARM_DMG_SHA256` to the verified lowercase 64-character checksum. The workflow mounts the verified image read-only for that job. Local builds use the installed SDK.

## Release checklist

1. Update only the shipping client's version, matching test paths and both language versions of the changelog. Keep its plugin identifier unchanged.
2. Run the corresponding suite and test the resulting ZIP. Inspect the tracked files and both levels of the PyCharm ZIP/JAR. Keep production exports, local reports, credentials and IDE settings out of version control.
3. For a release, use a tag matching the version and component. The matching workflow checks the tag and packages that client.
4. Extract the workflow artifact. Attach the inner installable ZIP to the matching release and include its checksum and supported versions. Do not attach the workflow wrapper or a repository source archive.
