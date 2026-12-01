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

    List<Long> findDue(Instant now, int limit);
    List<Long> findDeleting(int limit);
    Optional<AssetSegment> findSegment(long assetId, int pageNo);
    Map<Long, AssetSegment> findFirstSegments(Collection<Long> assetIds);
    long countUnready(long ownerUserId, Collection<Long> spaceIds);

    /** worker 发现源图消失时，只有当前领取者可以请求删除。 */
    boolean markDeletingIfClaimed(long id, String token);
}
