package com.li.lipicturecloud.application.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.model.entity.Document;
import com.li.lipicturecloud.infrastructure.document.TextBlock;
import com.li.lipicturecloud.infrastructure.document.TextDocument;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

/** 文本文档的结构化正文侧车（需求038 D-04）：上传时写一次，整理和阅读都只读它。 */
public class DocumentContents {
    public static final int VERSION = 1;
    private final ObjectMapper json;

    public DocumentContents(ObjectMapper json) { this.json = json; }

    public static String keyOf(String cosKey) { return cosKey + ".blocks.json"; }

    public void write(TextDocument document, Path target) throws IOException {
        json.writeValue(target.toFile(), new Stored(VERSION, document.format().name(), document.blocks()));
    }

    public TextDocument read(InputStream in) throws IOException {
        Stored stored = json.readValue(in, Stored.class);
        if (stored == null || stored.version() != VERSION || stored.blocks() == null || stored.format() == null) {
            throw new IOException("unsupported document content");
        }
        for (int i = 0; i < stored.blocks().size(); i++) {
            var block = stored.blocks().get(i);
            if (block == null || block.no() != i + 1 || block.text() == null || block.type() == null) {
                throw new IOException("invalid document block");
            }
        }
        try {
            return new TextDocument(DocumentFormat.valueOf(stored.format()), stored.blocks());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid document format");
        }
    }

    /** 同一份块文件用于阅读和索引，损坏时不可展示或发布错位的段落。 */
    public TextDocument read(InputStream in, Document document) throws IOException {
        TextDocument text = read(in);
        if (!text.format().name().equals(document.getFormat()) || document.getPageCount() == null
                || text.blocks().size() != document.getPageCount()) {
            throw new IOException("document content mismatch");
        }
        return text;
    }

    public record Stored(int version, String format, List<TextBlock> blocks) { }
}
