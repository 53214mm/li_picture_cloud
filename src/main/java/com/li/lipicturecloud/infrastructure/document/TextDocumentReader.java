package com.li.lipicturecloud.infrastructure.document;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 把 .docx / .md / .txt 解析成块列表（需求038 D-04～D-06）。只用 JDK，不读 docx 里的图片。 */
public class TextDocumentReader {
    /** maxChars：全文字数上限（D-15 已定 20 万）；maxBlockChars：单块上限（D-17 定 1800，给切段前导留位），超出切成相邻块；
     *  maxXmlBytes：docx 内 XML 解压上限。 */
    public record Limits(long maxBytes, int maxChars, int maxBlockChars, long maxXmlBytes) {
        public static Limits defaults() { return new Limits(20L * 1024 * 1024, 200_000, 1800, 64L * 1024 * 1024); }
    }

    /** code：TOO_LARGE、TOO_MANY_CHARS、NOT_DOCX、LEGACY_OR_ENCRYPTED、UNSUPPORTED_ENCODING、UNKNOWN_ENCODING、NO_TEXT。 */
    public static final class InvalidTextDocumentException extends RuntimeException {
        private final String code;
        public InvalidTextDocumentException(String code) { super(code, null, false, false); this.code = code; }
        public String code() { return code; }
    }

    private final Limits limits;

    public TextDocumentReader(Limits limits) { this.limits = limits; }

    public TextDocument read(Path file, DocumentFormat format) {
        if (format == null || format == DocumentFormat.PDF) throw new IllegalArgumentException("not a text document");
        try {
            if (Files.size(file) > limits.maxBytes()) throw new InvalidTextDocumentException("TOO_LARGE");
            var out = new BlockCollector(limits.maxChars(), limits.maxBlockChars());
            switch (format) {
                case DOCX -> DocxText.read(file, limits.maxXmlBytes(), out);
                case MD -> MarkdownText.read(TextDecoding.decode(file, limits.maxChars()), out);
                case TXT -> PlainText.read(TextDecoding.decode(file, limits.maxChars()), out);
                default -> throw new IllegalArgumentException(format.name());
            }
            if (out.blocks().isEmpty()) throw new InvalidTextDocumentException("NO_TEXT");
            return new TextDocument(format, out.blocks());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
