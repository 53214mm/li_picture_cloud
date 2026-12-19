package com.li.lipicturecloud.infrastructure.document;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 测试用：拼一个只含 document.xml 和 styles.xml 的最小 docx。 */
public final class TestDocx {
    public static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    /** 两种常见写法：英文版 styleId=Heading1，中文版 styleId=1，样式名都是 heading N。 */
    public static final String STYLES = """
            <w:styles xmlns:w="%s">
              <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/></w:style>
              <w:style w:type="paragraph" w:styleId="2"><w:name w:val="heading 2"/><w:pPr><w:outlineLvl w:val="1"/></w:pPr></w:style>
              <w:style w:type="paragraph" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
            </w:styles>""".formatted(W);
    private TestDocx() { }

    public static String p(String text) { return "<w:p><w:r><w:t xml:space=\"preserve\">" + text + "</w:t></w:r></w:p>"; }
    public static String h(String styleId, String text) {
        return "<w:p><w:pPr><w:pStyle w:val=\"" + styleId + "\"/></w:pPr><w:r><w:t>" + text + "</w:t></w:r></w:p>";
    }

    public static byte[] bytes(String bodyXml) { return bytes(bodyXml, STYLES); }

    public static byte[] bytes(String bodyXml, String stylesXml) {
        try (var out = new ByteArrayOutputStream(); var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(("<w:document xmlns:w=\"" + W + "\" xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\">"
                    + "<w:body>" + bodyXml + "</w:body></w:document>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (stylesXml != null) {
                zip.putNextEntry(new ZipEntry("word/styles.xml"));
                zip.write(stylesXml.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.finish();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Path write(Path dir, String name, byte[] data) throws IOException {
        return Files.write(dir.resolve(name), data);
    }
}
