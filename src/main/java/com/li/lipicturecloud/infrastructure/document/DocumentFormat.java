package com.li.lipicturecloud.infrastructure.document;

import java.util.Locale;

/** 文档格式。只按扩展名（不分大小写）判断；不在表里的一律不支持，包括 .doc、.ppt、.pptx。 */
public enum DocumentFormat {
    PDF(".pdf", "application/pdf"),
    DOCX(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    MD(".md", "text/markdown"),
    TXT(".txt", "text/plain");

    private final String extension;
    private final String contentType;

    DocumentFormat(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    public String extension() { return extension; }
    public String contentType() { return contentType; }

    public static DocumentFormat ofFileName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (DocumentFormat format : values()) if (lower.endsWith(format.extension)) return format;
        return null;
    }
}
