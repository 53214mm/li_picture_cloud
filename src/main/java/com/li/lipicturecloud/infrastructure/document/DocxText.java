package com.li.lipicturecloud.infrastructure.document;

import com.li.lipicturecloud.infrastructure.document.TextDocumentReader.InvalidTextDocumentException;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** 只流式读 word/styles.xml 和 word/document.xml，不读 word/media（需求038 D-05，侦查 §4）。 */
final class DocxText {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String MC = "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private static final byte[] OLE2 = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
    private static final Pattern HEADING = Pattern.compile("heading ([1-9])");

    private DocxText() { }

    static void read(Path file, long maxXmlBytes, BlockCollector out) throws IOException {
        if (TextDecoding.startsWith(TextDecoding.head(file, OLE2.length), OLE2)) {
            throw new InvalidTextDocumentException("LEGACY_OR_ENCRYPTED");
        }
        try (var zip = new ZipFile(file.toFile())) {
            var document = zip.getEntry("word/document.xml");
            if (document == null) throw new InvalidTextDocumentException("NOT_DOCX");
            Map<String, Integer> styles = styles(zip, maxXmlBytes);
            try (var in = new LimitedInputStream(zip.getInputStream(document), maxXmlBytes)) {
                body(in, styles, out);
            }
        } catch (LimitedInputStream.LimitExceeded e) {
            throw new InvalidTextDocumentException("TOO_LARGE");
        } catch (ZipException e) {
            throw new InvalidTextDocumentException("NOT_DOCX");
        } catch (XMLStreamException e) {
            throw new InvalidTextDocumentException(LimitedInputStream.causedBy(e) ? "TOO_LARGE" : "NOT_DOCX");
        }
    }

    private static void body(InputStream in, Map<String, Integer> styles, BlockCollector out) throws XMLStreamException {
        XMLStreamReader r = factory().createXMLStreamReader(in);
        int skip = 0, level = 0;
        boolean inParagraph = false, inRun = false, inText = false;
        var text = new StringBuilder();
        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String ns = r.getNamespaceURI(), name = r.getLocalName();
                // 文本框正文和 mc:Fallback（同一内容的旧格式副本）整段跳过
                if (skip > 0 || (W.equals(ns) && name.equals("txbxContent")) || (MC.equals(ns) && name.equals("Fallback"))) {
                    skip++;
                    continue;
                }
                if (!W.equals(ns)) continue;
                switch (name) {
                    case "p" -> { inParagraph = true; level = 0; text.setLength(0); }
                    case "pStyle" -> { if (inParagraph) level = styles.getOrDefault(r.getAttributeValue(W, "val"), 0); }
                    case "outlineLvl" -> { if (inParagraph && !inRun) level = outline(r.getAttributeValue(W, "val")); }
                    case "r" -> inRun = true;
                    case "t" -> inText = inRun;
                    case "tab" -> { if (inParagraph && inRun) text.append('\t'); }      // pPr/tabs 里的制表位定义不算
                    case "br", "cr" -> { if (inParagraph && inRun) text.append('\n'); }
                    case "noBreakHyphen" -> { if (inParagraph && inRun) text.append('-'); }
                    default -> { }
                }
                if (inParagraph) out.checkPending(text.length());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (skip > 0) { skip--; continue; }
                if (!W.equals(r.getNamespaceURI())) continue;
                switch (r.getLocalName()) {
                    case "t" -> inText = false;
                    case "r" -> inRun = false;
                    case "p" -> {
                        if (!inParagraph) break;
                        inParagraph = false;
                        if (level > 0) out.heading(level, text.toString());
                        else out.paragraph(text.toString());
                    }
                    default -> { }
                }
            } else if ((event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)
                    && skip == 0 && inParagraph && inText) {
                text.append(r.getText());
                out.checkPending(text.length());     // StAX 把长文本分成约 5000 字一块交付，这里逐块检查（D-05）
            }
        }
    }

    private static Map<String, Integer> styles(ZipFile zip, long maxXmlBytes) throws IOException, XMLStreamException {
        Map<String, Integer> levels = new HashMap<>();
        var entry = zip.getEntry("word/styles.xml");
        if (entry == null) return levels;
        try (var in = new LimitedInputStream(zip.getInputStream(entry), maxXmlBytes)) {
            XMLStreamReader r = factory().createXMLStreamReader(in);
            String id = null;
            int level = 0;
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT && W.equals(r.getNamespaceURI())) {
                    switch (r.getLocalName()) {
                        case "style" -> {
                            id = "paragraph".equals(r.getAttributeValue(W, "type")) ? r.getAttributeValue(W, "styleId") : null;
                            level = 0;
                        }
                        case "name" -> { if (id != null) level = nameLevel(r.getAttributeValue(W, "val")); }
                        case "outlineLvl" -> { if (id != null && level == 0) level = outline(r.getAttributeValue(W, "val")); }
                        default -> { }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT && W.equals(r.getNamespaceURI())
                        && "style".equals(r.getLocalName())) {
                    if (id != null && level > 0) levels.put(id, level);
                    id = null;
                }
            }
        }
        return levels;
    }

    /** 样式名 heading 1～6 → 1～6 级；title → 1 级；其余（含 heading 7～9、toc heading）为正文。 */
    private static int nameLevel(String value) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (v.equals("title")) return 1;
        Matcher m = HEADING.matcher(v);
        if (!m.matches()) return 0;
        int n = Integer.parseInt(m.group(1));
        return n <= 6 ? n : 0;
    }

    /** outlineLvl 0～5 → 1～6 级标题；6～9（9 表示正文）返回 0。 */
    private static int outline(String value) {
        try {
            int v = Integer.parseInt(value);
            return v >= 0 && v <= 5 ? v + 1 : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static XMLInputFactory factory() {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);                       // 防 XXE
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return f;
    }
}
