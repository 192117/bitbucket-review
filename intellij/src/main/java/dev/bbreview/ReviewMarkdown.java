package dev.bbreview;

import com.intellij.ide.BrowserUtil;
import org.intellij.markdown.MarkdownElementTypes;
import org.intellij.markdown.html.HtmlGenerator;
import org.intellij.markdown.parser.MarkdownParser;
import com.intellij.collaboration.ui.HtmlEditorPaneUtilKt;
import com.intellij.collaboration.ui.html.AsyncHtmlImageLoader;
import com.intellij.openapi.util.text.StringUtil;
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor;
import org.intellij.markdown.flavours.gfm.GFMTokenTypes;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Safelist;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class ReviewMarkdown {
    // Never pass user-supplied image sources or styles to Swing. Only our own attachment
    // references are expanded after sanitization. External HTTPS links require a click.
    private static final Safelist ALLOWED = new Safelist()
        .addTags("p","br","h1","h2","h3","h4","h5","h6","strong","b","i","em","ul","ol","li","pre","code",
            "blockquote","s","del","table","thead","tbody","tr","th","td","hr","a")
        .addAttributes("a","href").addProtocols("a","href","https");

    record Content(String html,List<Attachment> files) {}

    static String render(String source) { return render(source,null,0).html(); }

    static Content render(String source,Connection connection,long repositoryId) {
        var dialect = new GFMFlavourDescriptor();
        var tree = new MarkdownParser(dialect,true,() -> {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
        }).buildMarkdownTreeFromString(source);
        var html = new HtmlGenerator(source, tree, dialect, false).generateHtml(
            new HtmlGenerator.DefaultTagRenderer((node,tag,attributes) -> {
                // Older Markdown renderers strip non-ASCII letters and punctuation from image alt text.
                // Use the parsed label for attachment names, including Markdown-escaped brackets.
                if (node.getType() == MarkdownElementTypes.IMAGE) {
                    for (var link : node.getChildren()) for (var part : link.getChildren()) {
                        if (part.getType() != MarkdownElementTypes.LINK_TEXT) continue;
                        var label = source.substring(part.getStartOffset()+1,part.getEndOffset()-1)
                            .replaceAll("\\\\(\\p{Punct})","$1");
                        if (!Attachment.validName(label)) break;
                        var fixed = new ArrayList<CharSequence>();
                        for (var attr : attributes) {
                            if (attr != null && !attr.toString().startsWith("alt=")) fixed.add(attr);
                        }
                        fixed.add("alt=\""+StringUtil.escapeXmlEntities(label)+"\"");
                        return fixed;
                    }
                }
                // Only parser-generated autolinks, never [labels](urls) or code.
                if (node.getType() != GFMTokenTypes.GFM_AUTOLINK && node.getType() != MarkdownElementTypes.AUTOLINK)
                    return attributes;
                var marked = new ArrayList<CharSequence>();
                attributes.forEach(marked::add);
                marked.add("data-auto");
                return marked;
            },false));
        var document = Jsoup.parseBodyFragment(html);
        document.outputSettings().prettyPrint(false);
        for (var input : document.select("input[type=checkbox]"))
            input.replaceWith(new TextNode(input.hasAttr("checked") ? "☑ " : "☐ "));
        var files = new ArrayList<Attachment>();
        var embeds = new ArrayList<String>();
        int previews = 0;
        String prefix = "BB"+UUID.randomUUID()+"-";
        for (var element : document.select("img, a[href]")) {
            boolean image = element.tagName().equals("img");
            String src = element.attr(image ? "src" : "href");
            Attachment file = Attachment.parse(connection,repositoryId,src);
            if (!image && element.selectFirst("img")!=null) {
                element.unwrap();
                continue;
            }
            String label = (image ? element.attr("alt") : element.text()).strip();
            if (file==null) {
                if (src.startsWith("attachment:")) {
                    element.replaceWith(new TextNode("Вложение недоступно · "+label));
                } else if (image) element.replaceWith(new TextNode(label));
                continue;
            }
            String name = file.name();
            if (name.isEmpty()) name = Attachment.validName(label) ? label : "attachment-"+file.id();
            int number = files.size();
            files.add(new Attachment(file.id(),name));
            if (!image) image = AttachmentImages.imageName(name);
            String link = "<a href=\"bbfile:save/"+number+"\">Скачать</a>";
            String caption = StringUtil.escapeXmlEntities(name);
            if (image) {
                String open = "<a href=\"bbfile:view/"+number+"\">";
                String preview = previews++<4 ? open+"<img src=\"bbpic:"+number+"\" alt=\"Изображение\"></a><br>" : "";
                link = "<br>"+preview+open+caption+"</a> &nbsp; "+link+"<br>";
            } else {
                link = "<a href=\"bbfile:save/"+number+"\">Скачать · "+caption+"</a>";
            }
            embeds.add(link);
            element.replaceWith(new TextNode(prefix+number+"!"));
        }
        for (var link : document.select("a[data-auto][href]")) {
            String text = link.text();
            if (text.length() <= 64 || !text.regionMatches(true, 0, "https://", 0, 8)) continue;
            URI uri = https(link.attr("href"));
            if (uri != null) link.text(compact(uri));
        }
        String safe = Jsoup.clean(document.body().html(),"",ALLOWED,new Document.OutputSettings().prettyPrint(false));
        if (!embeds.isEmpty()) {
            var marker = java.util.regex.Pattern.compile(prefix+"([0-9]+)!").matcher(safe);
            safe = marker.replaceAll(m -> java.util.regex.Matcher.quoteReplacement(embeds.get(Integer.parseInt(m.group(1)))));
        }
        return new Content(safe,List.copyOf(files));
    }

    static URI https(String value) {
        if (value == null) return null;
        try {
            URI uri = URI.create(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost()!=null && uri.getUserInfo()==null) return uri;
        } catch (IllegalArgumentException ignored) { /* A malformed URL remains inert. */ }
        return null;
    }

    private static String compact(URI uri) {
        String host = uri.getRawAuthority();
        if (host.length() > 34) host = host.substring(0, 20) + "…" + host.substring(host.length() - 13);
        String path = uri.getPath();
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') end--;
        if (end == 0) return host + "/…";
        int start = path.lastIndexOf('/', end - 1) + 1;
        if (path.codePointCount(start, end) > 16) start = path.offsetByCodePoints(end, -16);
        return host + "/…/" + path.substring(start, end);
    }

    static JEditorPane pane(String safe) { return pane(safe,null); }

    static JEditorPane pane(String safe,AsyncHtmlImageLoader loader) {
        var view = HtmlEditorPaneUtilKt.SimpleHtmlPane(null,false,loader,null,ReviewMarkdown.class);
        view.addHyperlinkListener(e -> {
            URI uri = https(e.getDescription());
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                if (uri != null) BrowserUtil.browse(uri.toASCIIString());
            } else {
                view.setToolTipText(e.getEventType() == HyperlinkEvent.EventType.ENTERED && uri != null
                        ? uri.toString() : null);
            }
        });
        HtmlEditorPaneUtilKt.setHtmlBody(view,safe);
        view.setCaretPosition(0);
        return view;
    }
}
