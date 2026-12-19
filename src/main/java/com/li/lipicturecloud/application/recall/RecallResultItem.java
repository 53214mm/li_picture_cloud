package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;

public record RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                               Integer height, Instant capturedAt, String fileName, String reason,
                               String kind, Long documentId, List<PageHit> pages, int morePages,
                               Long deviceId, String deviceName, String sourceStatus,
                               String format, List<SectionHit> sections) {
    public RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                            Integer height, Instant capturedAt, String fileName, String reason,
                            String kind, Long documentId, List<PageHit> pages, int morePages) {
        this(assetId, origin, pictureId, thumbnailUrl, width, height, capturedAt, fileName, reason, kind, documentId,
                pages, morePages, null, null, null, null, List.of());
    }
    /** 桌面 T5-1 的设备结果用（需求033）。 */
    public RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                            Integer height, Instant capturedAt, String fileName, String reason,
                            String kind, Long documentId, List<PageHit> pages, int morePages,
                            Long deviceId, String deviceName, String sourceStatus) {
        this(assetId, origin, pictureId, thumbnailUrl, width, height, capturedAt, fileName, reason, kind, documentId,
                pages, morePages, deviceId, deviceName, sourceStatus, null, List.of());
    }
    public record PageHit(int pageNo, String evidence) { }
    /** 文本文档命中处（需求038 D-08）：blockNo 与阅读视图块号一致；heading 为空串表示无标题。
     *  exact 为 true 时 offset、length 是原文短语在该块里的 UTF-16 位置（offset 可为负，表示从上一块末尾开始）；
     *  exact 为 false 表示相关段落，offset、length 为 0，前端不高亮。 */
    public record SectionHit(int blockNo, String heading, String evidence, boolean exact, int offset, int length) { }
}
