package dev.bbreview;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;

final class AttachmentImages {
    static boolean imageName(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g|gif|bmp)");
    }

    static BufferedImage decode(byte[] bytes,boolean thumbnail) throws IOException {
        try (var in=new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers=ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("Нет предпросмотра для этого формата. Скачайте файл.");
            var reader=readers.next();
            try {
                if (!Set.of("png","jpeg","gif","bmp").contains(reader.getFormatName().toLowerCase(Locale.ROOT)))
                    throw new IOException("Формат недоступен для предпросмотра.");
                reader.setInput(in,true,true);
                int w=reader.getWidth(0), h=reader.getHeight(0);
                if (w<1 || h<1 || w>16384 || h>16384 || (long)w*h>20_000_000L)
                    throw new IOException("Слишком большое изображение для просмотра. Скачайте оригинал.");
                var params=reader.getDefaultReadParam();
                if (thumbnail) {
                    int sample=Math.max(1,Math.max(w/360,h/200));
                    params.setSourceSubsampling(sample,sample,0,0);
                }
                var image=reader.read(0,params);
                if (!thumbnail) return image;
                int width=image.getWidth(),height=image.getHeight();
                double scale=Math.min(1.0,Math.min(360.0/width,200.0/height));
                if (scale==1.0) return image;
                var small=new BufferedImage(Math.max(1,(int)(width*scale)),Math.max(1,(int)(height*scale)),BufferedImage.TYPE_INT_ARGB);
                var graphics=small.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(image,0,0,small.getWidth(),small.getHeight(),null);
                } finally { graphics.dispose(); }
                return small;
            } finally { reader.dispose(); }
        }
    }

    static void show(Project project,Attachment file,BufferedImage image,Runnable save) {
        new DialogWrapper(project,true) {
            {
                setTitle(file.name()+"  ·  "+image.getWidth()+" × "+image.getHeight());
                setOKButtonText("Скачать…");
                setCancelButtonText("Закрыть");
                init();
            }
            @Override protected void doOKAction() { save.run(); }
            @Override protected JComponent createCenterPanel() {
                var fit=new JBCheckBox("По размеру окна",true);
                var picture=new JBLabel(new ImageIcon(image));
                picture.setHorizontalAlignment(SwingConstants.CENTER);
                var scroll=new JBScrollPane(picture);
                scroll.setPreferredSize(JBUI.size(800,520));
                Runnable resize=() -> {
                    var viewport=scroll.getViewport().getExtentSize();
                    if (viewport.width<=0 || viewport.height<=0) return;
                    double factor=fit.isSelected() ? Math.min((double)viewport.width/image.getWidth(),
                        (double)viewport.height/image.getHeight()) : 1;
                    picture.setIcon(new ImageIcon(image) {
                        @Override public int getIconWidth() { return Math.max(1,(int)(image.getWidth()*factor)); }
                        @Override public int getIconHeight() { return Math.max(1,(int)(image.getHeight()*factor)); }
                        @Override public void paintIcon(Component c,Graphics g,int x,int y) {
                            g.drawImage(image,x,y,getIconWidth(),getIconHeight(),c);
                        }
                    });
                };
                scroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
                    @Override public void componentResized(java.awt.event.ComponentEvent e) { resize.run(); }
                });
                fit.addActionListener(e -> resize.run());
                return Ui.box(null,scroll,fit);
            }
        }.show();
    }
}
