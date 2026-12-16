package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

public interface RecallAssets {
    /** 在图片入库的事务里调用。spaceId 为空（公共图库）时什么都不做（需求024 D-13）。 */
    void pictureStored(long pictureId, Long spaceId, long ownerUserId, Instant capturedAt,
                       Integer width, Integer height, boolean contentReplaced);
    /** 在图片删除的事务里调用。 */
    void pictureRemoved(long pictureId);
    /** 空间删除后调用。 */
    void spaceRemoved(long spaceId);
    /** 每张图片的找回状态（给 VO 用）：PROCESSING / READY / FAILED；没有素材的不在返回值里。 */
    Map<Long, String> statusByPictureIds(Collection<Long> pictureIds);
    /** 失败后手动重试。只有 FAILED 能重试，其他状态返回 false。 */
    boolean retry(long pictureId);

    /** 在文档入库的事务里调用。 */
    void documentStored(long documentId, long spaceId, long ownerUserId, String fileName, Instant capturedAt);
    /** 在文档删除的事务里调用。 */
    void documentRemoved(long documentId);
    /** PROCESSING / READY / FAILED，规则同 statusByPictureIds。 */
    Map<Long, String> statusByDocumentIds(Collection<Long> documentIds);
    /** 每份可找回文档的已整理页数。 */
    Map<Long, Integer> readyPagesByDocumentIds(Collection<Long> documentIds);
    /** 只有 FAILED 能重试。 */
    boolean retryDocument(long documentId);
}
