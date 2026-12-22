package com.li.lipicturecloud.domain.recall;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface AssetRepository {
    Optional<Asset> findById(long id);
    Optional<Asset> findByPictureId(long pictureId);
    List<Asset> findByIds(Collection<Long> ids);
    Map<Long, AssetStatus> statusByPictureIds(Collection<Long> pictureIds);

    /** 新增或重置云端素材。重置时清空令牌、删除旧段，返回被删段的 id（调用方提交后从 PG 删除）。 */
    CloudUpsert upsertCloudPending(long pictureId, long spaceId, long ownerUserId, Instant capturedAt,
                                   Integer width, Integer height);
    record CloudUpsert(long assetId, boolean created, List<Long> removedSegmentIds) { }

    /** 找回关闭时，换图只使已经登记的素材失效，不补登记。 */
    void resetCloudIfPresent(long pictureId, long spaceId, long ownerUserId, Instant capturedAt,
                             Integer width, Integer height);

    /** 条件更新领取：PENDING 且到期才成功，写入 token、attempts+1、leaseUntil。 */
    boolean claim(long id, String token, Instant now, Instant lease);

    /**
     * 事务内：SELECT … FOR UPDATE 锁住素材行，确认 status=PROCESSING 且 claimToken=token；
     * 删除该素材的全部旧段，插入新的第 1 段。令牌不对返回 Optional.empty()，什么都不改。
     */
    Optional<SegmentWrite> replaceSegmentIfClaimed(long assetId, String token, Understanding understanding,
                                                    String model, String promptVersion);
    record SegmentWrite(long segmentId, List<Long> replacedSegmentIds) { }

    boolean markReady(long id, String token);                                   // PROCESSING + token → READY，清空 token
    boolean markRetry(long id, String token, String failCode, Instant nextAttemptAt); // → PENDING，清空 token
    boolean deferForQuota(long id, String token, Instant nextAttemptAt);
    boolean markFailed(long id, String token, String failCode);                 // → FAILED，清空 token

    boolean resetFailed(long id, Instant now);          // FAILED → PENDING，attempts=0，清空 token
    void markDeletingByPicture(long pictureId);          // 清空 token
    void markDeletingBySpace(long spaceId);              // 清空 token
    int releaseExpiredLeases(Instant now);               // PROCESSING 且过期 → PENDING，清空 token

    /** 只有 status=DELETING 时才删除素材和全部段，返回是否删除。 */
    boolean deleteIfDeleting(long id);
    /** 锁内复核 DELETING 后清索引，成功才删除素材。 */
    boolean deleteIfDeleting(long id, Runnable removeIndex);

    /** 给检索兜底：返回"段存在、所属素材 READY"的那些段 id。 */
    Set<Long> existingReadySegments(Collection<Long> segmentIds);

    List<Long> findDeleting(int limit);
    Optional<AssetSegment> findSegment(long assetId, int pageNo);
    long countUnready(long ownerUserId, Collection<Long> spaceIds);

    /** worker 发现源图消失时，只有当前领取者可以请求删除。 */
    boolean markDeletingIfClaimed(long id, String token);

    /** 新建文本文档素材（kind=TEXT，PENDING）。同一份文档重复调用会抛 DuplicateKeyException（需求038）。 */
    long createTextDocumentPending(long documentId, long spaceId, long ownerUserId, String fileName, Instant capturedAt);
    /** 文档 id → 整理失败代码，只含 FAILED 且有代码的；供文档列表批量显示失败原因（需求038 D-19）。 */
    Map<Long, String> failCodesByDocumentIds(Collection<Long> documentIds);

    /** 新建 PDF 素材（PENDING）。同一份文档重复调用会抛 DuplicateKeyException。 */
    long createDocumentPending(long documentId, long spaceId, long ownerUserId, String fileName, Instant capturedAt);
    Optional<Asset> findByDocumentId(long documentId);
    Map<Long, AssetStatus> statusByDocumentIds(Collection<Long> documentIds);
    /** 仅统计 READY 文档已有的页段，页码允许不连续。 */
    Map<Long, Integer> readyPagesByDocumentIds(Collection<Long> documentIds);
    void markDeletingByDocument(long documentId);                       // 清空 token
    /** 只领取指定类型的到期素材。取代原来的 findDue(now, limit)。 */
    List<Long> findDue(Instant now, int limit, AssetKind kind);
    /** PROCESSING 且 token 一致时把租约延到 until，返回是否成功。 */
    boolean extendLease(long id, String token, Instant until);
    record SegmentDraft(int pageNo, Understanding understanding, String model, String promptVersion) { }
    record SegmentsWrite(List<Long> segmentIds, List<Long> replacedSegmentIds) { }   // segmentIds 与 drafts 同序
    /** 事务内锁住素材行并确认令牌，删除全部旧段，按 drafts 插入新段。令牌不对返回 empty，什么都不改。 */
    Optional<SegmentsWrite> replaceSegmentsIfClaimed(long assetId, String token, List<SegmentDraft> drafts);
    /** 按段 id 取段（任何页），key 为段 id；不存在的 id 不在结果里。 */
    Map<Long, AssetSegment> findSegmentsByIds(Collection<Long> segmentIds);

    record DeviceWrite(long assetId, long segmentId) {}
    Optional<Asset> findDeviceAsset(long sourceId, String contentHash);
    DeviceWrite createDeviceProcessing(long ownerUserId, long sourceId, String contentHash, String fileName,
                                       Instant capturedAt, int width, int height, Understanding u,
                                       String model, String promptVersion);
    boolean markDeviceReady(long assetId);
    /** Only remove an unfinished device write. The caller cleans its vector first. */
    void deleteDeviceAsset(long assetId);
    Map<String, Long> readyDeviceAssetsByHashes(long sourceId, Collection<String> hashes);

    record DeviceAssetRef(long assetId, long sourceId, List<Long> segmentIds) {}
    Optional<DeviceAssetRef> findDeviceAssetRef(long assetId);
    List<DeviceAssetRef> deviceAssetRefsOfSource(long sourceId, int limit);
    /** 调用方先删除 PG 索引。仅删除设备素材及其全部段，不限状态。 */
    int deleteDeviceAssets(Collection<Long> assetIds);
    List<DeviceAssetRef> staleDeviceProcessing(Instant before, int limit);
    boolean deleteStaleDeviceProcessing(long assetId, Instant before,
                                        java.util.function.Consumer<List<Long>> removeIndex);
    Set<Long> existingSegmentIds(Collection<Long> ids);
    List<Long> readyDeviceSegmentIdsAfter(long afterId, int limit);

    /** 在调用方事务中锁住当前就绪的图片。 */
    boolean lockReadyImage(long assetId);

    /** 本批素材的第 1 段编号，缺少第 1 段的素材不返回。可见性与就绪状态由调用方另行核对。 */
    Map<Long, Long> firstSegmentIds(Collection<Long> assetIds);
}
