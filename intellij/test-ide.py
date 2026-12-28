"""Run a local headless smoke test of the packaged plugin in a disposable PyCharm 263 profile."""
import argparse
import hashlib
from concurrent.futures import ThreadPoolExecutor
from itertools import product
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
from build import ARCHIVE, BIN, CP, IDE, JAR, ROOT

# Start only the platform service container. No IDE launcher, real project, or running instance.
PROBE = """
import com.intellij.diagnostic.LoadingState;
import com.intellij.diff.DiffExtension;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.idea.AppMode;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.ApplicationImpl;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.impl.ProjectImpl;
import com.intellij.openapi.wm.ToolWindowEP;
import com.intellij.platform.ide.bootstrap.kernel.*;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.List;
import javax.swing.*;
import kotlinx.coroutines.*;

@SuppressWarnings("deprecation")
public final class Probe {
    public static void main(String[] args) throws Exception {
        AppMode.setFlags(List.of("bb-smoke"));
        if (!AppMode.isHeadless() || !GraphicsEnvironment.isHeadless()) throw new AssertionError("Headless only");
        if (System.getProperty("review.theme")!=null) {
            com.intellij.ui.IconManager.Companion.activate(new com.intellij.ui.icons.CoreIconManager());
            com.intellij.openapi.util.IconLoader.activate();
        }
        PluginManagerCore.INSTANCE.scheduleDescriptorLoading(GlobalScope.INSTANCE);
        PluginManagerCore.INSTANCE.getEnabledPluginRawList().get();
        KernelStarted db = BuildersKt.runBlocking(kotlin.coroutines.EmptyCoroutineContext.INSTANCE,
                (scope, c) -> KernelKt.startServerKernel(GlobalScope.INSTANCE, c));
        SwingUtilities.invokeAndWait(() -> {
            try {
                check(db, args.length > 0);
            } catch (Throwable t) {
                t.printStackTrace();
                System.exit(1);
            }
        });
        if (args.length > 0) {
            ClassLoader loader = PluginManagerCore.getPlugin(PluginId.getId("dev.bbreview")).getPluginClassLoader();
            var finish = loader.loadClass("dev.bbreview.WindowSmoke").getMethod("finish");
            boolean[] ready = {false};
            for (int i=0;i<120 && !ready[0];i++) {
                Thread.sleep(90);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        var app = ApplicationManager.getApplication();
                        ready[0] = app.runWriteIntentReadAction(() -> (Boolean)finish.invoke(null));
                    } catch (Throwable ex) { ex.printStackTrace(); System.exit(1); }
                });
            }
            if (!ready[0]) { System.err.println("Missing formatted timeline"); System.exit(1); }
        }
        if (args.length > 1) {
            try {
                ClassLoader loader = PluginManagerCore.getPlugin(PluginId.getId("dev.bbreview")).getPluginClassLoader();
                loader.loadClass("dev.bbreview.ApiTest").getMethod("main", String[].class)
                        .invoke(null, (Object) new String[0]);
            } catch (Throwable t) {
                t.printStackTrace();
                System.exit(1);
            }
        }
        System.exit(0);
    }

    private static void check(KernelStarted db, boolean viewers) throws Exception {
        var app = new ApplicationImpl(CoroutineScopeKt.CoroutineScope(db.getCoroutineContext()), false);
        ApplicationManager.setApplication(app);
        ApplicationImpl.postInit(app);
        com.intellij.openapi.progress.util.SuvorovProgress.INSTANCE.init(app);
        app.registerComponents();
        LoadingState.setCurrentState(LoadingState.COMPONENTS_REGISTERED);
        app.getComponentStore().setPath(Path.of("config").toAbsolutePath());
        LoadingState.setCurrentState(LoadingState.CONFIGURATION_STORE_INITIALIZED);
        var project = new ProjectImpl(app, true, "bb-smoke");
        project.registerComponents();
        project.getComponentStore().setPath(Path.of("project").toAbsolutePath());
        if (System.getProperty("review.theme")!=null) {
            var settings = com.intellij.ide.ui.UISettings.getInstance();
            settings.setCompactMode(Boolean.getBoolean("review.compact"));
            float scale = Float.parseFloat(System.getProperty("review.scale"));
            settings.setIdeScale(scale);
            var laf = new com.intellij.ide.ui.laf.LafManagerImpl(CoroutineScopeKt.CoroutineScope(db.getCoroutineContext()));
            boolean dark = "dark".equals(System.getProperty("review.theme"));
            var theme = dark ? laf.getDefaultDarkLaf() : laf.getDefaultLightLaf();
            laf.setCurrentLookAndFeel(theme,false);
            laf.initializeComponent();
            // The headless service returns no theme, even when Swing has installed the IDE look and feel.
            // VCS status colours and code fragments resolve the theme via this service.
            app.replaceServiceInstance(com.intellij.ide.ui.LafManager.class,laf,project);
            laf.updateUI();
            com.intellij.ui.JBColor.setDark(dark);
            var colors = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance();
            var scheme = colors.getScheme(theme.getEditorSchemeId());
            if (scheme==null) {
                String resource = dark ? "/themes/islands/IslandSchemeDark.xml" : "/themes/expUI/expUI_lightScheme.xml";
                var bundled = new com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl(
                    colors.getScheme(dark ? "Darcula" : "Default"));
                try (var stream = Probe.class.getResourceAsStream(resource)) {
                    bundled.readExternal(com.intellij.openapi.util.JDOMUtil.load(stream));
                }
                if (!theme.getEditorSchemeId().equals(bundled.getName())) throw new AssertionError(resource);
                colors.resolveSchemeParent(bundled);
                colors.addColorScheme(bundled);
                scheme = bundled;
            }
            colors.setGlobalScheme(scheme);
            if (settings.getCompactMode()!=Boolean.getBoolean("review.compact")
                    || com.intellij.util.ui.JBUI.scale(100)!=Math.round(scale*100)
                    || com.intellij.ui.ColorUtil.isDark(UIManager.getColor("Panel.background"))!=dark)
                throw new AssertionError("Unexpected visual profile");
            System.out.println("Visual check " + theme.getName() + " laf=" + UIManager.getLookAndFeel()
                + " compact=" + settings.getCompactMode() + " scale=" + com.intellij.util.ui.JBUI.scale(100)
                + " panel=" + UIManager.getColor("Panel.background") + " font=" + UIManager.getFont("Label.font")
                + " editor=" + colors.getGlobalScheme().getName()
                + " vcs=" + colors.getSchemeForCurrentUITheme().getName() + " modified=" + com.intellij.openapi.vcs.FileStatus.MODIFIED.getColor());
        }

        var plugin = PluginManagerCore.getPlugin(PluginId.getId("dev.bbreview"));
        if (plugin == null || !plugin.isEnabled()) throw new AssertionError("Plugin not loaded");
        ClassLoader loader = plugin.getPluginClassLoader();
        if (loader == null || DiffExtension.EP_NAME.getExtensionList().stream()
                .noneMatch(e -> e.getClass().getName().equals("dev.bbreview.ReviewDiffExtension")
                        && e.getClass().getClassLoader() == loader)) throw new AssertionError("Diff extension");
        for (String name : List.of("com.google.gson.JsonParser", "java.net.http.HttpClient",
                                   "git4idea.config.GitExecutableManager", "com.intellij.ide.passwordSafe.PasswordSafe"))
            loader.loadClass(name);
        var window = ToolWindowEP.EP_NAME.getExtensionList().stream()
                .filter(w -> "Bitbucket Pull Requests".equals(w.id)).findFirst().orElseThrow();
        if (window.getToolWindowFactory(window.getPluginDescriptor()).getClass().getClassLoader() != loader)
            throw new AssertionError("Tool window");
        var settings = Configurable.PROJECT_CONFIGURABLE.getExtensions(project).stream()
                .filter(e -> "dev.bbreview.settings".equals(e.id)).findFirst().orElseThrow().createConfigurable();
        if (!(settings.createComponent() instanceof JPanel)) throw new AssertionError("Settings");
        settings.disposeUIResources();
        if (viewers) {
            for (String id : List.of("org.jetbrains.plugins.github", "org.jetbrains.plugins.gitlab")) {
                var other = PluginManagerCore.getPlugin(PluginId.getId(id));
                if (other != null && other.isEnabled()) throw new AssertionError(id + " is still enabled");
            }
            System.out.println("GitHub and GitLab disabled in temporary profile");
            app.runWriteIntentReadAction(() -> {
                com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx.getInstance(project).initializeBlocking();
                loader.loadClass("dev.bbreview.Smoke").getMethod("run", Project.class).invoke(null, project);
                loader.loadClass("dev.bbreview.WindowSmoke").getMethod("start", Project.class).invoke(null, project);
                return null;
            });
        }
        System.out.println("BBREVIEW_SMOKE_OK " + plugin.getVersion() + " " +
                (viewers ? "with fixtures" : "original ZIP") + " | classpath, DiffExtension, tool window, settings");
    }
}
"""


def run(work, viewers, https, visual=None):
    launch = json.loads((IDE / "Resources/product-info.json").read_text())["launch"][0]
    cp = os.pathsep.join(str(IDE / "lib" / jar) for jar in launch["bootClassPathJarNames"])
    for folder in ("config", "system", "plugins", "log", "tmp", "home", "classes", "project"):
        (work / folder).mkdir()
    env = {"HOME": str(work / "home"), "TMPDIR": str(work / "tmp"),
           "LANG": "en_US.UTF-8", "PATH": "/usr/bin:/bin:/usr/sbin:/sbin"}
    distribution = visual.archive if visual and visual.archive else ROOT / "dist" / ARCHIVE
    with zipfile.ZipFile(distribution) as archive:
        jar = Path(archive.extract(JAR, work / "plugins"))
    (work / "Probe.java").write_text(PROBE)
    subprocess.run([BIN / "javac", "-proc:none", "-cp", cp, "-d", "classes", "Probe.java"],
                   cwd=work, env=env, check=True, timeout=30)
    if viewers:
        (work / "config/disabled_plugins.txt").write_text("org.jetbrains.plugins.github\norg.jetbrains.plugins.gitlab\n")
        # Keep the distribution JAR byte-for-byte identical. The test JAR uses its plugin class loader.
        sources = ROOT / "src/test/java/dev/bbreview"
        fixture_sources = [sources / name for name in ("Smoke.java", "TreeSmoke.java", "EditorSmoke.java", "WindowSmoke.java", "ListSmoke.java", "MarkdownTest.java", "BranchSmoke.java")]
        if https:
            fixture_sources.append(sources / "ApiTest.java")
        subprocess.run([BIN / "javac", "-proc:none", "-cp", cp + os.pathsep + CP + os.pathsep + str(jar),
                        "-d", "fixtures", *fixture_sources],
                       cwd=work, env=env, check=True, timeout=30)
        with zipfile.ZipFile(jar.with_name("test-fixtures.jar"), "w") as fixture:
            for path in (work / "fixtures").rglob("*.class"):
                fixture.write(path, path.relative_to(work / "fixtures"))
    options = (IDE / "Resources" / launch["vmOptionsFilePath"]).read_text().splitlines()
    options += [a.replace("$APP_PACKAGE/Contents", str(IDE)) for a in launch["additionalJvmArguments"]
                if not a.startswith(("-Dsplash=", "-Didea.paths.selector="))]
    options += [f"-Didea.{d}.path={work / d}" for d in ("config", "system", "plugins", "log")]
    options += [f"-Didea.home.path={IDE}", f"-Duser.home={work / 'home'}", f"-Djava.io.tmpdir={work / 'tmp'}",
                "-Djava.awt.headless=true", "-Didea.force.headless=true", "-Dsplash=false",
                "-Didea.filewatcher.disabled=true", "-Dide.browser.jcef.enabled=false",
                "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=1", "-Dhttps.proxyHost=127.0.0.1", "-Dhttps.proxyPort=1"]
    if visual:
        profile = f"{visual.theme}-{'compact' if visual.compact else 'normal'}-{visual.scale}"
        output = ROOT / "build" / "visual" / distribution.stem / profile
        capture = work / "capture"
        capture.mkdir()
        options += ["-Dreview.preview=" + str(capture), "-Dreview.theme=" + visual.theme,
                    "-Dreview.compact=" + str(visual.compact).lower(), "-Dreview.scale=" + str(visual.scale / 100)]
    elif viewers:
        options.append("-Dreview.preview=" + str(ROOT / "build/smoke"))
    cmd = [BIN / "java", *options, "-cp", cp + os.pathsep + str(work / "classes"), "Probe"]
    if viewers:
        cmd.append("viewers")
        if https:
            cmd.append("https")
    process = subprocess.run(cmd, cwd=work, env=env, timeout=60, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, text=True)
    failed = process.returncode or "BBREVIEW_SMOKE_OK" not in process.stdout or "ERROR:" in process.stdout
    if not visual or failed:
        print(process.stdout, end="", flush=True)
    if failed:
        raise SystemExit("Headless smoke test failed")
    if visual:
        files = sorted(capture.glob("*.png"))
        expected = {f"{panel}-{w}" for panel in ("list", "detail", "writer") for w in (280,360,480,640)}
        expected.update(("settings", "account", "publish", "empty", "error", "pending", "reply-text-360",
                         "resolved-480", "timeline", "diff-thread-narrow", "diff-unified", "diff-toolbar"))
        missing = expected.difference(p.stem for p in files)
        if missing:
            raise SystemExit(f"{profile} missing screenshots: {missing}")
        output.mkdir(exist_ok=True, parents=True)
        for file in files:
            file.replace(output / file.name)
        summary = next(line for line in process.stdout.splitlines() if line.startswith("Visual check "))
        (output / "profile.log").write_text(process.stdout)
        print(f"{profile} · {len(files)} PNG · {summary}", flush=True)
        return profile, len(files)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-only", action="store_true", help="Only load the unmodified ZIP and check extensions")
    parser.add_argument("--https", action="store_true", help="Include the isolated HTTPS test in the plugin class loader")
    parser.add_argument("--matrix", action="store_true", help="Render 12 isolated combinations of theme, density and scale")
    parser.add_argument("--theme", choices=("light", "dark"), help="Capture actual Swing panels with an IDE theme")
    parser.add_argument("--compact", action="store_true", help="Enable Compact Mode for visual capture")
    parser.add_argument("--scale", type=int, default=100, choices=(100,125,150))
    parser.add_argument("--archive", type=Path, help="Local baseline distribution for visual capture")
    args = parser.parse_args()
    if args.matrix and (args.theme or args.base_only or args.https or args.compact or args.scale != 100):
        parser.error("--matrix runs separate visual profiles and only accepts --archive")
    if args.theme and args.base_only:
        parser.error("--theme requires the fixtures")
    if not args.theme and not args.matrix and (args.compact or args.archive or args.scale != 100):
        parser.error("Use --theme for a visual profile")
    base = ROOT / "build/smoke"
    base.mkdir(exist_ok=True, parents=True)
    if args.matrix:
        distribution = args.archive or ROOT / "dist" / ARCHIVE
        sha = hashlib.sha256(distribution.read_bytes()).hexdigest()

        def capture_profile(profile):
            theme, compact, scale = profile
            options = argparse.Namespace(theme=theme, compact=compact, scale=scale, archive=distribution)
            with tempfile.TemporaryDirectory(dir=base) as folder:
                return run(Path(folder), True, False, options)

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = dict(pool.map(capture_profile, product(("dark","light"), (False,True), (100,125,150))))
        if sha != hashlib.sha256(distribution.read_bytes()).hexdigest():
            raise SystemExit("The distribution changed during capture")
        report = ROOT / "build" / "visual" / distribution.stem / "matrix.json"
        report.write_text(json.dumps({"zip":distribution.name,"sha256":sha,"profiles":results}, indent=2)+"\n")
        print(f"{sum(results.values())} PNG · {report}")
        raise SystemExit(0)

    for viewers in ([True] if args.theme else [False] if args.base_only else [False, True]):
        with tempfile.TemporaryDirectory(dir=base) as folder:
            run(Path(folder), viewers, args.https, args if args.theme else None)
