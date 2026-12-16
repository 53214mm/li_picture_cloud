package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;

public final class PdfPageDocuments {
    private PdfPageDocuments() { }
    /** desc 向量的输入：带上文件名和页码，便于"开题报告里讲 X 的那页"这类说法。 */
    public static String describe(String fileName, int pageNo, Understanding u) {
        String head = "PDF 文档《" + (fileName == null ? "" : fileName) + "》第 " + pageNo + " 页\n";
        boolean scanned = !u.summary().isEmpty() || !u.app().isEmpty() || !u.visual().isEmpty();
        return head + (scanned ? RecallDocuments.describe(u) : u.text().substring(0, u.text().offsetByCodePoints(0, Math.min(500, u.text().codePointCount(0, u.text().length())))));
    }
}
