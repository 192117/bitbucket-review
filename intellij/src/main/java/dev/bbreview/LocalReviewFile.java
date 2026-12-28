package dev.bbreview;

import com.intellij.diff.tools.fragmented.UnifiedDiffViewer;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.tools.util.side.OnesideTextDiffViewer;
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer;
import com.intellij.diff.util.LineCol;
import com.intellij.diff.util.Side;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.util.diff.Diff;
import com.intellij.util.diff.FilesTooBigForDiffException;

import java.io.IOException;
import java.nio.file.*;

/** Navigation from a read-only PR snapshot to the selected repository's working copy. */
record LocalReviewFile(Side side, Document source, LineCol position) {
    static LocalReviewFile atCaret(DiffViewerBase viewer) {
        if (viewer instanceof UnifiedDiffViewer unified) {
            var caret = LineCol.fromCaret(unified.getEditor());
            var mapped = unified.transferLineFromOneside(caret.line);
            Side side = mapped.second;
            return new LocalReviewFile(side,unified.getContent(side).getDocument(),
                new LineCol(side.select(mapped.first),caret.column));
        }
        if (viewer instanceof TwosideTextDiffViewer pair)
            return new LocalReviewFile(pair.getCurrentSide(),pair.getCurrentEditor().getDocument(),LineCol.fromCaret(pair.getCurrentEditor()));
        var single = (OnesideTextDiffViewer)viewer;
        return new LocalReviewFile(single.getSide(),single.getEditor().getDocument(),LineCol.fromCaret(single.getEditor()));
    }

    record Target(Path file, boolean alternate) {
        boolean unchanged() {
            try { return file.equals(file.toRealPath()) && Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS); }
            catch (IOException ignored) { return false; }
        }
    }

    static Target resolve(String root,Change change,Side side) throws IOException {
        Path base = Path.of(root);
        if (root.isBlank() || !base.isAbsolute() || Files.isSymbolicLink(base) || !Files.isDirectory(base))
            throw new IOException("Локальный Git-репозиторий недоступен.");
        base = base.toRealPath();
        String old = change.oldPath()==null || change.oldPath().isBlank() ? change.path() : change.oldPath();
        Path file = checked(base,side.select(old,change.path()));
        if (Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return new Target(file,false);
        if (!old.equals(change.path()) && ("MOVE".equals(change.type()) || "RENAME".equals(change.type()))) {
            Path alternate = checked(base,side.select(change.path(),old));
            if (Files.isRegularFile(alternate,LinkOption.NOFOLLOW_LINKS)) return new Target(alternate,true);
        }
        throw new IOException("Файла нет в текущей рабочей копии. Проверьте ветку и путь в репозитории.");
    }

    private static Path checked(Path root,String relative) throws IOException {
        Path target = root;
        for (String part : relative.split("/",-1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.equalsIgnoreCase(".git")
                || part.contains("\\") || part.contains(":") || part.indexOf(0)>=0)
                throw new IOException("Недопустимый путь к файлу в pull request.");
            target = target.resolve(part);
            if (Files.isSymbolicLink(target)) throw new IOException("Переход по символической ссылке недоступен.");
        }
        if (Files.exists(target) && !target.toRealPath().equals(target))
            throw new IOException("Не удалось подтвердить путь внутри выбранного репозитория.");
        return target;
    }

    // Same line mapping as DocumentContentBase, against the IDE buffer including unsaved edits.
    int lineIn(CharSequence workingCopy) {
        if (workingCopy.length()>Bitbucket.MAX_FILE_BYTES) return position.line;
        try { return Math.max(0,Diff.translateLine(source.getImmutableCharSequence(),workingCopy,position.line,true)); }
        catch (FilesTooBigForDiffException ignored) { return position.line; }
    }

    void open(DiffViewerBase viewer,ReviewDiff.Session session) {
        var project = viewer.getProject();
        var actions = session.actions();
        if (project==null || project.isDisposed() || !actions.active() || actions.data()==null) return;
        var connection = actions.data().connection();
        var repo = ReviewCheckout.repository(project,connection);
        String branch = repo==null ? null : repo.getCurrentBranchName();
        String revision = repo==null ? null : repo.getCurrentRevision();
        java.util.function.BooleanSupplier current = () -> !viewer.isDisposed() && !project.isDisposed()
            && actions.active() && actions.data()!=null && connection.equals(actions.data().connection())
            && repo!=null && repo==ReviewCheckout.repository(project,connection)
            && ReviewCheckout.unchanged(repo,branch,revision) && Settings.connections(project).contains(connection);
        String title = "Рабочая копия Bitbucket";
        if (!current.getAsBoolean()) {
            Messages.showInfoMessage(project,"Обновите PR и проверьте привязку локального репозитория.",title);
            return;
        }
        var app = ApplicationManager.getApplication();
        app.executeOnPooledThread(() -> {
            try {
                var target = resolve(connection.root(),session.file(),side);
                var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target.file());
                if (file==null || !target.unchanged()) throw new IOException("Нет локального текстового файла.");
                var doc = ReadAction.computeBlocking(() -> !file.isValid() || file.getFileType().isBinary()
                    ? null : FileDocumentManager.getInstance().getDocument(file));
                if (doc==null) throw new IOException("Не удалось прочитать локальный файл.");
                int line = lineIn(doc.getImmutableCharSequence());
                app.invokeLater(() -> {
                    if (!current.getAsBoolean()) return;
                    if (target.alternate() && Messages.showYesNoDialog(project,
                        "Файл переименован. Открыть его по другому пути в рабочей копии?\n"+target.file(),
                        title,Messages.getQuestionIcon())!=Messages.YES) return;
                    if (!current.getAsBoolean()) return;
                    if (!file.isValid() || !target.file().equals(file.toNioPath()) || !target.unchanged()) {
                        Messages.showInfoMessage(project,"Локальный путь изменился. Обновите PR.",title);
                        return;
                    }
                    int row = Math.min(line,doc.getLineCount()-1);
                    int column = Math.min(position.column,doc.getLineEndOffset(row)-doc.getLineStartOffset(row));
                    var descriptor = new OpenFileDescriptor(project,file,row,column);
                    if (!descriptor.navigateInEditor(project,true))
                        Messages.showInfoMessage(project,"PyCharm не смог открыть файл в редакторе.",title);
                });
            } catch (IOException | InvalidPathException failure) {
                app.invokeLater(() -> {
                    if (current.getAsBoolean()) Messages.showInfoMessage(project,
                        failure instanceof InvalidPathException ? "Недопустимый путь к файлу." : failure.getMessage(),title);
                });
            }
        });
    }
}
