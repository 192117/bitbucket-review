package dev.bbreview;

import com.intellij.diff.chains.DiffRequestProducer;
import com.intellij.diff.impl.DiffEditorViewerListener;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.requests.ErrorDiffRequest;
import com.intellij.diff.tools.combined.*;
import com.intellij.diff.util.DiffPlaces;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.fileEditor.FileEditorStateLevel;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.RemoteFilePath;
import com.intellij.openapi.vcs.changes.ui.PresentableChange;

import javax.swing.*;
import java.awt.BorderLayout;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** PyCharm owns viewport loading, unloading, navigation and per-block DiffExtension initialization. */
final class ReviewCombined extends JPanel implements Disposable {
    static boolean supported() {
        // The original 2025.1 toolbar calls getChildren(null) on every load. Fixed in 2025.1.1.
        var build = com.intellij.openapi.application.ApplicationInfo.getInstance().getBuild();
        return !"251.23774.444".equals(build.asStringWithoutProductCode());
    }

    interface Source {
        /** Called by the native diff loader on a background thread. */
        FileDiff load(Change file) throws IOException, InterruptedException;
        ReviewDiff.Actions actions(Change file);
        void selected(Change file);
        default void unavailable() {}
    }

    record Input(ReviewData data, List<Change> files, Change selected, boolean writable, Source source) {
        Input {
            files = List.copyOf(files);
            writable = writable && !data.changes().range();
        }
    }

    private static final Method CURRENT_BLOCK = PlatformApi.find(CombinedDiffComponentProcessor.class, "getCurrentBlock");
    final CombinedDiffComponentProcessor processor;
    private final Map<Change, CombinedBlockId> ids = new HashMap<>();
    private final Project project;
    private final Input input;

    ReviewCombined(Project project, Input input) {
        super(new BorderLayout());
        this.project = project;
        this.input = input;
        processor = createProcessor(CombinedDiffManager.Companion.getInstance(project));
        Disposer.register(this, processor.getDisposable());
        try {
            var blocks = new ArrayList<CombinedBlockProducer>();
            for (Change file : input.files()) {
                var producer = new Producer(file);
                var id = new CombinedPathBlockId(producer.getFilePath(), producer.getFileStatus(), null);
                ids.put(file, id);
                blocks.add(new CombinedBlockProducer(id, producer));
            }
            processor.getContext().putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true);
            processor.getContext().putUserData(CombinedDiffKeysKt.getCOMBINED_DIFF_SCROLL_TO_BLOCK(), ids.get(input.selected()));
            processor.setBlocks(blocks);
            processor.addListener(new DiffEditorViewerListener() {
                @Override public void onActiveFileChanged() {
                    var block = currentBlock();
                    if (block != null && block.getProducer() instanceof Producer p && p.actions.active())
                        input.source().selected(p.file);
                }
            }, processor.getDisposable());
            add(processor.getComponent());
        } catch (RuntimeException | LinkageError e) {
            Disposer.dispose(this);
            throw e;
        }
    }

    private static CombinedDiffComponentProcessor createProcessor(CombinedDiffManager manager) {
        // 2026.2 added two action lists and removed the single-argument overload.
        var factory = PlatformApi.find(CombinedDiffManager.class, "createProcessor", String.class, List.class, List.class);
        if (factory != null) return PlatformApi.call(factory, manager, DiffPlaces.CHANGES_VIEW, List.of(), List.of());
        return PlatformApi.call(PlatformApi.require(CombinedDiffManager.class, "createProcessor", String.class),
                manager, DiffPlaces.CHANGES_VIEW);
    }

    CombinedBlockProducer currentBlock() {
        if (CURRENT_BLOCK != null) return PlatformApi.call(CURRENT_BLOCK, processor);
        // 2025.1–2 only expose the selection through the native navigation state.
        if (processor.getState(FileEditorStateLevel.NAVIGATION) instanceof CombinedDiffEditorState state) {
            for (var block : processor.getBlocks()) if (block.getId().equals(state.getActiveBlockId())) return block;
        }
        return null;
    }

    boolean reuse(Input next) {
        if (!input.data().sameVersions(next.data()) || !Objects.equals(input.data().row().me(), next.data().row().me())
                || input.writable() != next.writable() || !input.files().equals(next.files())) return false;
        var current = currentBlock();
        if (current != null && current.getProducer() instanceof Producer p && !p.actions.active()) return false;
        var id = ids.get(next.selected());
        if (id != null) {
            processor.getContext().putUserData(CombinedDiffKeysKt.getCOMBINED_DIFF_SCROLL_TO_BLOCK(), id);
            processor.setState(new CombinedDiffEditorState(Set.copyOf(ids.values()), id, List.of()));
        }
        return true;
    }

    @Override public void dispose() { /* Disposer releases the processor and its background tasks. */ }

    private final class Producer implements DiffRequestProducer, PresentableChange {
        private final Change file;
        private final FilePath path;
        private final ReviewDiff.Actions actions;

        Producer(Change file) {
            this.file = file;
            path = new RemoteFilePath(file.path(), false);
            actions = input.source().actions(file);
        }

        @Override public String getName() { return file.path(); }
        @Override public FilePath getFilePath() { return path; }
        @Override public FileStatus getFileStatus() {
            return switch (file.type()) {
                case "ADD", "COPY" -> FileStatus.ADDED;
                case "DELETE" -> FileStatus.DELETED;
                default -> FileStatus.MODIFIED;
            };
        }

        private void check(ProgressIndicator indicator) {
            indicator.checkCanceled();
            if (processor.getDisposable().isDisposed() || project.isDisposed()) throw new ProcessCanceledException();
        }

        @Override public DiffRequest process(UserDataHolder context, ProgressIndicator indicator) {
            check(indicator);
            try {
                FileDiff result = input.source().load(file);
                check(indicator);
                if (!file.equals(result.file())) throw new IOException("Снимок изменился. Обновите PR.");
                return ReviewDiff.request(project, "#" + input.data().pull().id(), result,
                        input.data().forFile(file), null, input.writable(), actions);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new ProcessCanceledException();
            } catch (IOException | RuntimeException error) {
                if (error instanceof RuntimeException runtime && (runtime instanceof CancellationException
                        || runtime instanceof ControlFlowException)) throw runtime;
                check(indicator);
                return new ErrorDiffRequest(this, StringUtil.escapeXmlEntities(ReviewPanel.failure(error)));
            }
        }
    }
}
