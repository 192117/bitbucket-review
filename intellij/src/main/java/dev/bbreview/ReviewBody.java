package dev.bbreview;

import com.intellij.collaboration.ui.html.AsyncHtmlImageLoader;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.util.concurrency.AppExecutorUtil;
import kotlinx.coroutines.future.FutureKt;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import java.awt.BorderLayout;
import java.awt.Image;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Markdown shared by the timeline, drafts and diff inlays. Only the API builds network URLs. */
final class ReviewBody extends JPanel implements Disposable {
    private static final ExecutorService IO = AppExecutorUtil.createBoundedApplicationPoolExecutor("Bitbucket attachment IO",3);
    private static final Pattern ACTION = Pattern.compile("bbfile:(view|save)/([0-9]{1,6})");
    private static final Pattern PREVIEW = Pattern.compile("bbpic:([0-9]{1,6})");
    private final Map<String,CompletableFuture<Image>> previews = new ConcurrentHashMap<>();
    private final Project project;
    private final Connection connection;
    private volatile boolean disposed;
    private Future<?> rendering;
    private Future<?> download;

    static JComponent create(Project project,ReviewData data,String text,Disposable lifetime) {
        var body=new ReviewBody(project,data==null ? null : data.connection());
        Disposer.register(lifetime,body);
        body.add(Ui.text(text));
        if (!text.isBlank() && text.length()<=100_000) {
            long repository=data==null ? 0 : data.pull().repositoryId();
            body.rendering=ApplicationManager.getApplication().executeOnPooledThread(() -> {
                ReviewMarkdown.Content content;
                try { content=ReviewMarkdown.render(text,body.connection,repository); }
                catch (RuntimeException invalid) { return; } // retain the plain text
                body.later(() -> body.render(content));
            });
        }
        return body;
    }

    private ReviewBody(Project project,Connection connection) {
        super(new BorderLayout());
        this.project=project;
        this.connection=connection;
        setOpaque(false);
    }

    private void later(Runnable action) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!disposed && (project==null || !project.isDisposed())) action.run();
        },ModalityState.any());
    }

    private void render(ReviewMarkdown.Content content) {
        var files=content.files();
        var pane=ReviewMarkdown.pane(content.html(),files.isEmpty() ? null : loader(files));
        if (!files.isEmpty()) pane.addHyperlinkListener(e -> {
            if (disposed || e.getEventType()!=HyperlinkEvent.EventType.ACTIVATED || e.getDescription()==null) return;
            var link=ACTION.matcher(e.getDescription());
            if (!link.matches()) return;
            int index=Integer.parseInt(link.group(2));
            if (index<files.size()) open(files.get(index),link.group(1).equals("view"));
        });
        removeAll();
        add(pane);
        revalidate();
        repaint();
    }

    private AsyncHtmlImageLoader loader(List<Attachment> files) {
        return (url,src,continuation) -> {
            if (disposed || src==null) return null;
            var ref=PREVIEW.matcher(src);
            if (!ref.matches()) return null;
            int index=Integer.parseInt(ref.group(1));
            if (index>=files.size()) return null;
            var file=files.get(index);
            var future=previews.computeIfAbsent(file.id(),id -> CompletableFuture.supplyAsync(() -> {
                try { return AttachmentImages.decode(read(file),true); }
                catch (IOException | RuntimeException unavailable) { return null; }
            },IO));
            return FutureKt.await(future.copy(),continuation);
        };
    }

    private byte[] read(Attachment file) throws IOException {
        if (disposed || project==null || project.isDisposed() || connection==null ||
            !TrustedProjects.isProjectTrusted(project) || !Settings.connections(project).contains(connection))
            throw new IOException("Подключение изменилось. Обновите PR.");
        try (var api=ReviewPanel.client(connection)) { return api.attachment(file); }
    }

    private void open(Attachment file,boolean view) {
        if (download!=null && !download.isDone()) return;
        var progress=com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.LoadingLabel("Загрузка…");
        add(progress,BorderLayout.SOUTH);
        revalidate();
        download=IO.submit(() -> {
            try {
                byte[] bytes=read(file);
                var image=view ? AttachmentImages.decode(bytes,false) : null;
                later(() -> {
                    remove(progress);
                    revalidate();
                    if (image==null) save(file,bytes);
                    else AttachmentImages.show(project,file,image,() -> save(file,bytes));
                });
            } catch (Exception e) {
                later(() -> {
                    remove(progress);
                    revalidate();
                    Messages.showErrorDialog(project,ReviewPanel.failure(e),"Не удалось открыть вложение");
                });
            }
        });
    }

    private void save(Attachment file,byte[] bytes) {
        var spec=new FileSaverDescriptor("Сохранить вложение","Выберите новое имя файла");
        var target=FileChooserFactory.getInstance().createSaveFileDialog(spec,project).save(file.name());
        if (target==null || disposed) return;
        IO.submit(() -> {
            try { Files.write(target.getFile().toPath(),bytes,StandardOpenOption.CREATE_NEW); }
            catch (IOException ex) {
                String reason=ex instanceof FileAlreadyExistsException ? "Файл уже существует. Выберите другое имя." :
                    "Проверьте доступ к выбранной папке и свободное место.";
                later(() -> Messages.showErrorDialog(project,reason,"Не удалось сохранить вложение"));
            }
        });
    }

    @Override public void dispose() {
        disposed=true;
        if (rendering!=null) rendering.cancel(true);
        if (download!=null) download.cancel(true);
        previews.values().forEach(f -> f.cancel(true));
        previews.clear();
    }
}
