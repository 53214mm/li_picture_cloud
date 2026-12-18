package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import java.util.List;

public final class RecallCandidates {
    /** 送给挑选、判定模型的内容。PDF 标文件名和页码；文本文档标文件名和所在标题（需求038 D-09）。 */
    public static Understanding of(Asset asset, String fileName, AssetSegment segment, String evidence) {
        Understanding u = segment.understanding();
        if (asset.kind() == AssetKind.IMAGE) return u;
        String text = evidence.isBlank() || u.text().startsWith(evidence) ? u.text() : evidence + "\n" + u.text();
        if (asset.kind() == AssetKind.TEXT) {
            return new Understanding(text, "", "", TextDocuments.label(fileName, u.summary()), List.of());
        }
        String label = "PDF 文档《" + fileName + "》第 " + segment.pageNo() + " 页";
        return new Understanding(text, "", u.visual(), u.summary().isEmpty() ? label : label + "：" + u.summary(), u.keywords());
    }
}
