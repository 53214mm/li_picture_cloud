package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;
import java.util.Locale;

/** 文本文档的标签和向量说明（需求038 D-07、D-09）。 */
public final class TextDocuments {
    private TextDocuments() { }

    public static String kindLabel(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".docx")) return "Word 文档";
        if (lower.endsWith(".md")) return "Markdown 文档";
        return "文本文件";
    }

    /** 例：Word 文档《会议纪要.docx》「现场记录」；没有标题时不加书名号后的部分。 */
    public static String label(String fileName, String heading) {
        String base = kindLabel(fileName) + "《" + (fileName == null ? "" : fileName) + "》";
        return heading == null || heading.isBlank() ? base : base + "「" + heading + "」";
    }

    /** desc 向量的输入：标签 + 正文前 500 字。 */
    public static String describe(String fileName, Understanding u) {
        String text = u.text();
        String head = text.codePointCount(0, text.length()) <= 500 ? text : text.substring(0, text.offsetByCodePoints(0, 500));
        return label(fileName, u.summary()) + "\n" + head;
    }
}
