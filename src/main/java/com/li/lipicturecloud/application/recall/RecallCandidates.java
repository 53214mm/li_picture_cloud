package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;

public final class RecallCandidates {
    /** 送给挑选、判定模型的内容。PDF 在说明前面标上文件名和页码。 */
    public static Understanding of(Asset asset, String fileName, AssetSegment segment, String evidence) {
        Understanding u = segment.understanding();
        if (asset.kind() != AssetKind.PDF) return u;
        String label = "PDF 文档《" + fileName + "》第 " + segment.pageNo() + " 页";
        String text = evidence.isBlank() || u.text().startsWith(evidence) ? u.text() : evidence + "\n" + u.text();
        return new Understanding(text, "", u.visual(), u.summary().isEmpty() ? label : label + "：" + u.summary(), u.keywords());
    }
}
