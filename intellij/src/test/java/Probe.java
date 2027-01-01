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
            var poll = loader.loadClass("dev.bbreview.WindowSmoke").getMethod("poll");
            var pending = new AtomicReference<String>();
            long start = System.nanoTime();
            do {
                Thread.sleep(90);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        var app = ApplicationManager.getApplication();
                        pending.set(app.runWriteIntentReadAction(() -> (String)poll.invoke(null)));
                    } catch (Throwable ex) { ex.printStackTrace(); System.exit(1); }
                });
            } while (pending.get()!=null && System.nanoTime()-start < java.util.concurrent.TimeUnit.SECONDS.toNanos(60));
            if (pending.get()!=null) {
                System.err.println("UI smoke timed out waiting for " + pending.get());
                System.exit(1);
            }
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

    // Test the optional descriptor and native schema generation without starting a network listener.
    private static void checkMcp(ApplicationImpl app) throws Exception {
        String point = "com.intellij.mcpServer.mcpToolset";
        if (!app.getExtensionArea().hasExtensionPoint(point)) {
            System.out.println("JetBrains MCP unavailable, checking standalone plugin");
            return;
        }
        var toolset = com.intellij.openapi.extensions.ExtensionPointName.create(point).getExtensionList().stream()
                .filter(t -> t.getClass().getName().equals("dev.bbreview.BitbucketTools")).findFirst().orElseThrow();
        var loader = toolset.getClass().getClassLoader();
        var json = loader.loadClass("kotlinx.serialization.json.Json");
        var tools = (List<?>)loader.loadClass("com.intellij.mcpserver.impl.util.ToolsetReflection_utilKt")
                .getMethod("asTools",loader.loadClass("com.intellij.mcpserver.McpToolset"),json)
                .invoke(null,toolset,json.getField("Default").get(null));
        var names = new java.util.HashSet<String>();
        for (Object tool : tools) {
            var descriptor = tool.getClass().getMethod("getDescriptor").invoke(tool);
            String name = (String)descriptor.getClass().getMethod("getName").invoke(descriptor);
            var schema = descriptor.getClass().getMethod("getInputSchema").invoke(descriptor);
            var required = (java.util.Set<?>)schema.getClass().getMethod("getRequiredProperties").invoke(schema);
            boolean valid = switch (name) {
                case "bb_get_pull_request" -> required.equals(java.util.Set.of("project","repository","id"));
                case "bb_get_current_pr", "bb_list_pull_requests", "bb_list_projects", "bb_list_repositories",
                     "bb_search_pull_requests" -> required.isEmpty();
                default -> required.contains("reviewId");
            };
            if (!name.startsWith("bb_") || !names.add(name) || !valid)
                throw new AssertionError("Unexpected MCP tool " + name + " " + required);
        }
        if (names.size()!=27 || !names.containsAll(java.util.Set.of("bb_list_projects","bb_list_repositories",
                "bb_search_pull_requests","bb_get_pull_request"))) throw new AssertionError("Incomplete MCP schema " + names);
        System.out.println("BBREVIEW_MCP_OK " + names.size() + " native tool schemas");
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
        checkMcp(app);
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
