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
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.wm.ToolWindowEP;
import com.intellij.platform.ide.bootstrap.kernel.*;
import com.intellij.serviceContainer.ComponentManagerImpl;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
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
        // Use the IDE's shared pool. The short overload closes nested descriptors too early on 251.
        PluginManagerCore.INSTANCE.scheduleDescriptorLoading(GlobalScope.INSTANCE,
                CompletableDeferredKt.CompletableDeferred(new com.intellij.platform.ide.bootstrap.ZipFilePoolImpl()),
                CompletableDeferredKt.CompletableDeferred(PluginManagerCore.class.getClassLoader()), null);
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
            for (int i=0;i<240 && !ready[0];i++) {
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

    // The smoke harness bootstraps the installed IDE, whose internal startup API varies by release.
    private static ProjectImpl newProject(ApplicationImpl app, Path directory) throws ReflectiveOperationException {
        try {
            return ProjectImpl.class.getConstructor(ComponentManagerImpl.class, Path.class, String.class)
                    .newInstance(app, directory, "bb-smoke");
        } catch (NoSuchMethodException newerPlatform) {
            return ProjectImpl.class.getConstructor(ComponentManagerImpl.class, boolean.class, String.class)
                    .newInstance(app, true, "bb-smoke");
        }
    }

    private static void check(KernelStarted db, boolean viewers) throws Exception {
        // 251 requires dialog setup before startup. Keep normal headless TLS validation enabled.
        var dialog = new AtomicReference<>(TestDialog.DEFAULT);
        if (viewers) TestDialogManager.setTestDialog(message -> dialog.getAndSet(TestDialog.DEFAULT).show(message));
        var app = new ApplicationImpl(CoroutineScopeKt.CoroutineScope(db.getCoroutineContext()), false);
        ApplicationManager.setApplication(app);
        ApplicationImpl.postInit(app);
        try {
            var progress = Class.forName("com.intellij.openapi.progress.util.SuvorovProgress");
            progress.getMethod("init", com.intellij.openapi.Disposable.class).invoke(progress.getField("INSTANCE").get(null), app);
        } catch (ClassNotFoundException olderPlatform) {
            // Older IDEs initialize progress as part of application startup.
        }
        app.registerComponents();
        LoadingState.setCurrentState(LoadingState.COMPONENTS_REGISTERED);
        com.intellij.openapi.util.registry.RegistryKeyBean.Companion.addKeysFromPlugins();
        app.getComponentStore().setPath(Path.of("config").toAbsolutePath());
        LoadingState.setCurrentState(LoadingState.CONFIGURATION_STORE_INITIALIZED);
        var directory = Path.of("project").toAbsolutePath();
        var project = newProject(app, directory);
        project.registerComponents();
        project.getComponentStore().setPath(directory);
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
                String resource = !dark ? "/themes/expUI/expUI_lightScheme.xml"
                        : "Dark".equals(theme.getEditorSchemeId()) ? "/themes/expUI/expUI_darkScheme.xml"
                        : "/themes/islands/IslandSchemeDark.xml";
                var bundled = new com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl(
                    colors.getScheme(dark ? "Darcula" : "Default"));
                try (var stream = Probe.class.getResourceAsStream(resource)) {
                    if (stream == null) throw new AssertionError("Missing color scheme " + resource);
                    bundled.readExternal(com.intellij.openapi.util.JDOMUtil.load(stream));
                }
                if (!theme.getEditorSchemeId().equals(bundled.getName()))
                    throw new AssertionError("Expected " + theme.getEditorSchemeId() + " in " + resource);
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
                var index = com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndex.Companion.getInstance(project);
                ((com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx) index).initializeBlocking();
                loader.loadClass("dev.bbreview.Smoke").getMethod("run", Project.class, AtomicReference.class)
                        .invoke(null, project, dialog);
                loader.loadClass("dev.bbreview.WindowSmoke").getMethod("start", Project.class).invoke(null, project);
                return null;
            });
        }
        System.out.println("BBREVIEW_SMOKE_OK " + plugin.getVersion() + " " +
                (viewers ? "with fixtures" : "original ZIP") + " | classpath, DiffExtension, tool window, settings");
    }
}
