package dev.bbreview;

import org.jsoup.Jsoup;
import javax.swing.event.HyperlinkEvent;

public final class MarkdownTest {
    public static void main(String[] args) throws Exception {
        String html = ReviewMarkdown.render("""
            ## Что поменялось

            - [x] **Готово**
            - [ ] \u0060тест\u0060

            [DEMO-123](https://example.invalid/DEMO-123)

            <img src="https://example.invalid/no.png">
            <iframe src="https://example.invalid/no"></iframe>
            <script>alert('message')</script>
            <a href="javascript:alert(0)">Bad</a>
            <a href="file:///tmp">No file</a>
            <style>body{background:url(https://example.invalid/bg)}</style>
            """);
        for (String word : new String[]{"<h2>", "<strong>Готово", "☑", "☐", "<code>тест", "href=\"https://example.invalid/DEMO-123\""})
            if (!html.contains(word)) throw new AssertionError(word + " missing in " + html);
        for (String word : new String[]{"<img","<script","<style","<iframe","file:","javascript:","src="})
            if (html.contains(word)) throw new AssertionError("Unsafe markdown: " + html);
        String url = "https://ci.example.invalid/job/" + "pipeline/".repeat(12) + "testReport/?a=1&b=2#result";
        String shortUrl = "https://example.invalid/build/42";
        String label = "Полная подпись ".repeat(6).strip();
        String rendered = ReviewMarkdown.render("До " + url + " после\n\n<" + url + ">\n\n"
                + "[" + label + "](" + url + ")\n\n[" + url + "](" + url + ")\n\n"
                + shortUrl + "\n\n`" + url + "`\n\n" + "plain".repeat(30));
        var doc = Jsoup.parseBodyFragment(rendered);
        var links = doc.select("a[href]");
        if (links.size() != 5 || rendered.contains("data-auto")) throw new AssertionError(rendered);
        for (int i = 0; i < 4; i++) {
            if (!links.get(i).attr("href").equals(url)) throw new AssertionError(rendered);
        }
        if (!links.get(0).text().equals("ci.example.invalid/…/testReport")
                || !links.get(1).text().equals(links.get(0).text()) || !links.get(2).text().equals(label)
                || !links.get(3).text().equals(url) || !links.get(4).text().equals(shortUrl)
                || !doc.select("code").text().equals(url) || !doc.text().contains("plain".repeat(30)))
            throw new AssertionError(rendered);
        String huge = "https://" + "runner-".repeat(7) + "ci.example.invalid:8443/" + "x".repeat(120) + "end";
        var link = Jsoup.parseBodyFragment(ReviewMarkdown.render(huge)).selectFirst("a[href]");
        if (link == null || !link.attr("href").equals(huge) || link.text().length() > 54
                || !link.text().startsWith("runner-") || !link.text().endsWith("end"))
            throw new AssertionError("Long URL did not fit");
        var result=attachments();
        var body=Jsoup.parseBodyFragment(result.html());
        if (!result.files().equals(java.util.List.of(PHOTO,DOC))
            || body.select("img").size()!=1 || !body.select("img").attr("src").equals("bbpic:0")
            || body.select("a[href=bbfile:save/1]").size()!=1 || body.select("a[href=bbfile:view/0]").size()!=2
            || result.html().contains("file:////") || result.html().contains("malicious"))
            throw new AssertionError(result);
        var many=ReviewMarkdown.render("[doc](attachment:19/1) ".repeat(5)+"![img](attachment:19/2) ".repeat(6),
            new Connection("https://example.invalid","TEST","repo","alice",false,"",""),19);
        if (Jsoup.parseBodyFragment(many.html()).select("img").size()!=4 || many.files().size()!=11)
            throw new AssertionError("Preview limit lost links or counted documents");
        var png=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1230,630,2),"png",png);
        var bytes=png.toByteArray();
        if (AttachmentImages.decode(bytes,false).getWidth()!=1230 || AttachmentImages.decode(bytes,true).getWidth()!=360)
            throw new AssertionError("Full image or thumbnail size");
        try {
            AttachmentImages.decode("<svg/>".getBytes(),true);
            throw new AssertionError("Invalid image decoded");
        } catch (java.io.IOException expected) {}
        System.out.println("MarkdownTest OK");
    }

    private static final Attachment PHOTO=new Attachment("5","снимок[1]_v2.png");
    private static final Attachment DOC=new Attachment("9","отчёт.txt");
    private static ReviewMarkdown.Content attachments() {
        var connection=new Connection("https://example.invalid","TEST","demo-service","alice",false,"","");
        return ReviewMarkdown.render("![снимок\\[1\\]\\_v2.png](attachment:123/5)"
            +"\n\n[отчёт.txt](https://example.invalid/projects/TEST/repos/demo-service/attachments/9)"
            +"\n\n![](attachment:122/6) ![](file:////tmp) ![](https://malicious.invalid/f)"
            +"\n\n[bad](bbfile:save/1) <img src='bbpic:0'>",connection,123);
    }

    private static volatile String requested;
    static javax.swing.JEditorPane preview;
    // The native HTML pane needs the IDE platform and its runtime options.
    static void checkPane() throws Exception {
        String url = "https://ci.example.invalid/job/" + "pipeline/".repeat(12) + "testReport/?a=1&b=2#result";
        String rendered = ReviewMarkdown.render("До "+url+" после");
        var pane = ReviewMarkdown.pane(rendered);
        if (pane.getHyperlinkListeners().length == 0) throw new AssertionError("Missing listener");

        pane.fireHyperlinkUpdate(new HyperlinkEvent(pane, HyperlinkEvent.EventType.ENTERED, null, url));
        if (!url.equals(pane.getToolTipText())) throw new AssertionError("Missing full URL tooltip");
        pane.fireHyperlinkUpdate(new HyperlinkEvent(pane, HyperlinkEvent.EventType.EXITED, null, url));
        if (pane.getToolTipText() != null) throw new AssertionError("Stale tooltip");
        for (String invalid : new String[]{"file:///tmp", "https://login@example.invalid/", "https://["}) {
            pane.fireHyperlinkUpdate(new HyperlinkEvent(pane, HyperlinkEvent.EventType.ENTERED, null, invalid));
            if (pane.getToolTipText() != null) throw new AssertionError("Invalid tooltip");
        }
        var picture=new java.awt.image.BufferedImage(165,72,2);
        var g=picture.createGraphics();
        g.setColor(java.awt.Color.BLUE);
        g.fillRect(0,0,165,72);
        g.dispose();
        preview=ReviewMarkdown.pane(attachments().html(),(base,src,continuation) -> {
            requested=src;
            return picture;
        });
        preview.addNotify();
        WindowSmoke.snapshot(preview,"loading",380,170);
        System.out.println("MarkdownTest | native pane, links and tooltips OK");
    }

    static void verifyPreview() throws Exception {
        WindowSmoke.snapshot(preview,"attachment",380,170);
        preview.removeNotify();
        if (!"bbpic:0".equals(requested)) throw new AssertionError("Unexpected image callback: "+requested);
        System.out.println("MarkdownTest | native image loader OK");
    }
}
