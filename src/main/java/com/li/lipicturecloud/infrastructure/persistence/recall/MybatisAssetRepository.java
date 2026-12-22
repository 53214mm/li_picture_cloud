package com.li.lipicturecloud.infrastructure.persistence.recall;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.domain.recall.Asset;
import com.li.lipicturecloud.domain.recall.AssetContentListener;
import com.li.lipicturecloud.domain.recall.AssetKind;
import com.li.lipicturecloud.domain.recall.AssetOrigin;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.domain.recall.AssetSegment;
import com.li.lipicturecloud.domain.recall.AssetStatus;
import com.li.lipicturecloud.domain.recall.Understanding;
import com.li.lipicturecloud.mapper.AssetMapper;
import com.li.lipicturecloud.mapper.AssetSegmentMapper;
import com.li.lipicturecloud.model.entity.AssetEntity;
import com.li.lipicturecloud.model.entity.AssetSegmentEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor(onConstructor_ = @Autowired)
public class MybatisAssetRepository implements AssetRepository {
    private final AssetMapper assets;
    private final AssetSegmentMapper segments;
    private final ObjectMapper json;
    private final Clock clock;
    private final ObjectProvider<AssetContentListener> listeners;

    public MybatisAssetRepository(AssetMapper assets, AssetSegmentMapper segments, ObjectMapper json, Clock clock) {
        this(assets, segments, json, clock, null);
    }

    private void contentGone(Supplier<List<Long>> lockedIds) {
        if (listeners != null) listeners.ifAvailable(listener -> listener.contentGone(lockedIds.get()));
    }

    @Override
    public Optional<Asset> findDeviceAsset(long sourceId, String contentHash) {
        return Optional.ofNullable(assets.selectOne(new QueryWrapper<AssetEntity>()
                .eq("origin", "DEVICE").eq("sourceId", sourceId).eq("contentHash", contentHash))).map(this::asset);
    }

    @Override
    @Transactional
    public DeviceWrite createDeviceProcessing(long ownerUserId, long sourceId, String contentHash, String fileName,
                                              Instant capturedAt, int width, int height, Understanding u,
                                              String model, String promptVersion) {
        var asset = new AssetEntity();
        asset.setOrigin("DEVICE");
        asset.setKind("IMAGE");
        asset.setOwnerUserId(ownerUserId);
        asset.setSourceId(sourceId);
        asset.setContentHash(contentHash);
        asset.setFileName(fileName);
        asset.setCapturedAt(Date.from(capturedAt));
        asset.setWidth(width);
        asset.setHeight(height);
        // No lease and no PENDING state: the cloud worker cannot process a local file.
        asset.setStatus("PROCESSING");
        asset.setAttempts(0);
        asset.setNextAttemptAt(Date.from(clock.instant()));
        assets.insert(asset);
        var segment = row(asset.getId(), 1, u, model, promptVersion);
        segments.insert(segment);
        return new DeviceWrite(asset.getId(), segment.getId());
    }

    @Override
    public boolean markDeviceReady(long assetId) {
        return assets.update(null, transition("READY").eq("id", assetId).eq("origin", "DEVICE")
                .eq("status", "PROCESSING").isNull("leaseUntil").isNull("claimToken")) == 1;
    }

    @Override
    @Transactional
    public void deleteDeviceAsset(long assetId) {
        var pending = assets.selectOne(new QueryWrapper<AssetEntity>().select("id").eq("id", assetId)
                .eq("origin", "DEVICE").eq("status", "PROCESSING").last("FOR UPDATE"));
        if (pending == null) return;
        deleteSegments(assetId);
        assets.deleteById(assetId);
    }

    @Override
    public Map<String, Long> readyDeviceAssetsByHashes(long sourceId, Collection<String> hashes) {
        if (hashes.isEmpty()) return Map.of();
        return assets.selectList(new QueryWrapper<AssetEntity>().select("contentHash", "id")
                .eq("origin", "DEVICE").eq("sourceId", sourceId).eq("status", "READY")
                .in("contentHash", hashes)).stream().collect(Collectors.toMap(AssetEntity::getContentHash, AssetEntity::getId));
    }

    @Override
    public Optional<Asset> findById(long id) {
        return Optional.ofNullable(assets.selectById(id)).map(this::asset);
    }

    @Override
    public Optional<Asset> findByPictureId(long pictureId) {
        return Optional.ofNullable(assets.selectOne(new QueryWrapper<AssetEntity>().eq("pictureId", pictureId)))
                .map(this::asset);
    }

    @Override
    public Optional<Asset> findByDocumentId(long documentId) {
        return Optional.ofNullable(assets.selectOne(new QueryWrapper<AssetEntity>().eq("documentId", documentId)))
                .map(this::asset);
    }

    @Override
    public List<Asset> findByIds(Collection<Long> ids) {
        return ids.isEmpty() ? List.of() : assets.selectByIds(ids).stream().map(this::asset).toList();
    }

    @Override
    public Map<Long, AssetStatus> statusByPictureIds(Collection<Long> pictureIds) {
        if (pictureIds.isEmpty()) return Map.of();
        return assets.selectList(new QueryWrapper<AssetEntity>().select("pictureId", "status")
                        .in("pictureId", pictureIds)).stream()
                .collect(Collectors.toMap(AssetEntity::getPictureId, row -> AssetStatus.valueOf(row.getStatus())));
    }

    @Override
    public Map<Long, AssetStatus> statusByDocumentIds(Collection<Long> documentIds) {
        if (documentIds.isEmpty()) return Map.of();
        return assets.selectList(new QueryWrapper<AssetEntity>().select("documentId", "status")
                        .in("documentId", documentIds)).stream()
                .collect(Collectors.toMap(AssetEntity::getDocumentId, row -> AssetStatus.valueOf(row.getStatus())));
    }

    @Override
    public Map<Long, Integer> readyPagesByDocumentIds(Collection<Long> documentIds) {
        if (documentIds.isEmpty()) return Map.of();
        return segments.countReadyPages(documentIds).stream().collect(Collectors.toMap(
                AssetSegmentMapper.ReadyPageCount::documentId, AssetSegmentMapper.ReadyPageCount::readyPages));
    }

    @Override
    @Transactional
    public CloudUpsert upsertCloudPending(long pictureId, long spaceId, long ownerUserId, Instant capturedAt,
                                          Integer width, Integer height) {
        long candidate = IdWorker.getId();
        Instant now = clock.instant();
        assets.ensureCloud(candidate, ownerUserId, spaceId, pictureId, capturedAt, now);
        long id = assets.selectOne(new QueryWrapper<AssetEntity>().select("id")
                .eq("pictureId", pictureId).last("FOR UPDATE")).getId();
        return resetCloud(id, id == candidate, spaceId, ownerUserId, capturedAt, width, height, now);
    }

    @Override
    @Transactional
    public void resetCloudIfPresent(long pictureId, long spaceId, long ownerUserId, Instant capturedAt,
                                    Integer width, Integer height) {
        var existing = assets.selectOne(new QueryWrapper<AssetEntity>().select("id")
                .eq("pictureId", pictureId).eq("origin", "CLOUD").eq("kind", "IMAGE").last("FOR UPDATE"));
        if (existing != null) {
            resetCloud(existing.getId(), false, spaceId, ownerUserId, capturedAt, width, height, clock.instant());
        }
    }

    private CloudUpsert resetCloud(long id, boolean created, long spaceId, long ownerUserId, Instant capturedAt,
                                   Integer width, Integer height, Instant now) {
        if (!created) contentGone(() -> List.of(id));
        List<Long> removed = created ? List.of() : deleteSegments(id);
        assets.update(null, transition("PENDING").eq("id", id).set("attempts", 0).set("failCode", null)
                .set("ownerUserId", ownerUserId).set("spaceId", spaceId).set("capturedAt", Date.from(capturedAt))
                .set("width", width).set("height", height).set("nextAttemptAt", Date.from(now)));
        return new CloudUpsert(id, created, removed);
    }

    @Override
    public List<Long> findDue(Instant now, int limit, AssetKind kind) {
        return ids(new QueryWrapper<AssetEntity>().eq("kind", kind.name()).eq("status", "PENDING").le("nextAttemptAt", Date.from(now))
                .orderByAsc("nextAttemptAt", "id"), limit);
    }

    @Override
    public boolean claim(long id, String token, Instant now, Instant lease) {
        Objects.requireNonNull(token);
        return assets.update(null, new UpdateWrapper<AssetEntity>().eq("id", id).eq("status", "PENDING")
                .le("nextAttemptAt", Date.from(now)).set("status", "PROCESSING").set("claimToken", token)
                .set("leaseUntil", Date.from(lease)).set("updateTime", Date.from(now))
                .setSql("attempts = attempts + 1")) == 1;
    }

    @Override
    public int releaseExpiredLeases(Instant now) {
        return assets.update(null, transition("PENDING").eq("status", "PROCESSING")
                .lt("leaseUntil", Date.from(now)).set("nextAttemptAt", Date.from(now)));
    }

    @Override
    // 两个不同素材首次写段时，避免 InnoDB 在空段索引上互持间隙锁。
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<SegmentWrite> replaceSegmentIfClaimed(long assetId, String token, Understanding u,
                                                         String model, String promptVersion) {
        return replaceSegmentsIfClaimed(assetId, token, List.of(new SegmentDraft(1, u, model, promptVersion)))
                .map(write -> new SegmentWrite(write.segmentIds().getFirst(), write.replacedSegmentIds()));
    }

    private AssetSegmentEntity row(long assetId, int pageNo, Understanding u, String model, String promptVersion) {
        AssetSegmentEntity row = new AssetSegmentEntity();
        row.setAssetId(assetId);
        row.setPageNo(pageNo);
        row.setOcrText(u.text());
        row.setApp(u.app());
        row.setVisual(u.visual());
        row.setSummary(u.summary());
        try {
            row.setKeywords(json.writeValueAsString(u.keywords()));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid keywords", e);
        }
        row.setModel(model);
        row.setPromptVersion(promptVersion);
        return row;
    }

    private List<Long> deleteSegments(long id) {
        var query = new QueryWrapper<AssetSegmentEntity>().eq("assetId", id);
        List<Long> removed = segments.selectList(query.select("id").last("FOR UPDATE")).stream()
                .map(AssetSegmentEntity::getId).toList();
        if (!removed.isEmpty()) segments.deleteByIds(removed);
        return removed;
    }

    @Override
    public Optional<AssetSegment> findSegment(long assetId, int pageNo) {
        return Optional.ofNullable(segments.selectOne(new QueryWrapper<AssetSegmentEntity>()
                .eq("assetId", assetId).eq("pageNo", pageNo))).map(this::segment);
    }

    private UpdateWrapper<AssetEntity> transition(String status) {
        return new UpdateWrapper<AssetEntity>().set("status", status).set("claimToken", null)
                .set("leaseUntil", null).set("updateTime", Date.from(clock.instant()));
    }

    private UpdateWrapper<AssetEntity> claimed(long id, String token, String status) {
        return transition(status).eq("id", id).eq("status", "PROCESSING").eq("claimToken", token);
    }

    @Override
    public boolean markReady(long id, String token) {
        return assets.update(null, claimed(id, token, "READY").set("failCode", null)) == 1;
    }

    @Override
    public boolean markRetry(long id, String token, String failCode, Instant nextAttemptAt) {
        return assets.update(null, claimed(id, token, "PENDING").set("failCode", failCode)
                .set("nextAttemptAt", Date.from(nextAttemptAt))) == 1;
    }

    @Override
    public boolean deferForQuota(long id, String token, Instant nextAttemptAt) {
        return assets.update(null, claimed(id, token, "PENDING").set("failCode", "QUOTA")
                .set("nextAttemptAt", Date.from(nextAttemptAt)).setSql("attempts = attempts - 1")) == 1;
    }

    @Override
    public boolean markFailed(long id, String token, String failCode) {
        return assets.update(null, claimed(id, token, "FAILED").set("failCode", failCode)) == 1;
    }

    @Override
    public boolean resetFailed(long id, Instant now) {
        return assets.update(null, transition("PENDING").eq("id", id).eq("status", "FAILED")
                .set("attempts", 0).set("failCode", null).set("nextAttemptAt", Date.from(now))) == 1;
    }

    @Override
    public boolean markDeletingIfClaimed(long id, String token) {
        return assets.update(null, claimed(id, token, "DELETING")) == 1;
    }

    @Override
    @Transactional
    public void markDeletingByPicture(long pictureId) {
        markDeleting("pictureId", pictureId);
    }

    @Override
    public void markDeletingByDocument(long documentId) {
        assets.update(null, transition("DELETING").eq("documentId", documentId));
    }

    @Override
    @Transactional
    public void markDeletingBySpace(long spaceId) {
        markDeleting("spaceId", spaceId);
    }

    private void markDeleting(String column, long value) {
        assets.update(null, transition("DELETING").eq(column, value));
        // Use a current read even if the caller already established an older repeatable-read snapshot.
        contentGone(() -> assets.selectList(new QueryWrapper<AssetEntity>().select("id")
                        .eq(column, value).eq("status", "DELETING").orderByAsc("id").last("FOR UPDATE"))
                .stream().map(AssetEntity::getId).toList());
    }

    @Override
    public List<Long> findDeleting(int limit) {
        return ids(new QueryWrapper<AssetEntity>().eq("status", "DELETING").orderByAsc("id"), limit);
    }

    private List<Long> ids(QueryWrapper<AssetEntity> query, int limit) {
        if (limit <= 0) return List.of();
        return assets.selectList(query.select("id").last("LIMIT " + limit)).stream().map(AssetEntity::getId).toList();
    }

    @Override
    @Transactional
    public boolean deleteIfDeleting(long id) {
        return deleteIfDeleting(id, () -> {});
    }

    @Override
    @Transactional
    public boolean deleteIfDeleting(long id, Runnable removeIndex) {
        if (assets.selectOne(new QueryWrapper<AssetEntity>().eq("id", id)
                .eq("status", "DELETING").last("FOR UPDATE")) == null) return false;
        removeIndex.run();
        contentGone(() -> List.of(id));
        deleteSegments(id);
        return assets.deleteById(id) == 1;
    }

    @Override
    public Set<Long> existingReadySegments(Collection<Long> segmentIds) {
        return segmentIds.isEmpty() ? Set.of() : Set.copyOf(segments.readyIds(segmentIds));
    }

    @Override
    public long countUnready(long ownerUserId, Collection<Long> spaceIds) {
        return assets.selectCount(new QueryWrapper<AssetEntity>().in("status", "PENDING", "PROCESSING")
                .and(scope -> {
                    scope.and(device -> device.eq("origin", "DEVICE").eq("ownerUserId", ownerUserId));
                    if (!spaceIds.isEmpty()) scope.or(cloud -> cloud.eq("origin", "CLOUD").in("spaceId", spaceIds));
                }));
    }

    private Asset asset(AssetEntity row) {
        return new Asset(row.getId(), AssetKind.valueOf(row.getKind()), AssetOrigin.valueOf(row.getOrigin()),
                row.getOwnerUserId(), row.getSpaceId(), row.getPictureId(), row.getSourceId(), row.getContentHash(),
                row.getFileName(), row.getCapturedAt().toInstant(), row.getWidth(), row.getHeight(),
                AssetStatus.valueOf(row.getStatus()), row.getFailCode(), row.getAttempts(),
                row.getNextAttemptAt().toInstant(), row.getLeaseUntil() == null ? null : row.getLeaseUntil().toInstant(),
                row.getClaimToken() == null ? null : row.getClaimToken().stripTrailing(), row.getDocumentId());
    }

    private AssetSegment segment(AssetSegmentEntity row) {
        try {
            List<String> keywords = row.getKeywords() == null ? List.of() :
                    json.readValue(row.getKeywords(), new TypeReference<List<String>>() {});
            return new AssetSegment(row.getId(), row.getAssetId(), row.getPageNo(),
                    new Understanding(row.getOcrText(), row.getApp(), row.getVisual(), row.getSummary(), keywords),
                    row.getModel(), row.getPromptVersion());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored keywords", e);
        }
    }

    @Override
    public long createTextDocumentPending(long documentId, long spaceId, long ownerUserId, String fileName, Instant capturedAt) {
        long id = IdWorker.getId();
        assets.insertTextDocument(id, ownerUserId, spaceId, documentId, fileName, capturedAt, clock.instant());
        return id;
    }

    @Override
    public Map<Long, String> failCodesByDocumentIds(Collection<Long> documentIds) {
        if (documentIds.isEmpty()) return Map.of();
        return assets.selectList(new QueryWrapper<AssetEntity>().select("documentId", "failCode")
                        .in("documentId", documentIds).eq("status", "FAILED").isNotNull("failCode")).stream()
                .collect(Collectors.toMap(AssetEntity::getDocumentId, AssetEntity::getFailCode));
    }

    @Override
    public long createDocumentPending(long documentId, long spaceId, long ownerUserId, String fileName, Instant capturedAt) {
        long id = IdWorker.getId();
        assets.insertDocument(id, ownerUserId, spaceId, documentId, fileName, capturedAt, clock.instant());
        return id;
    }

    @Override
    public boolean extendLease(long id, String token, Instant until) {
        return assets.update(null, new UpdateWrapper<AssetEntity>().set("leaseUntil", Date.from(until))
                .eq("id", id).eq("status", "PROCESSING").eq("claimToken", token)) == 1;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<SegmentsWrite> replaceSegmentsIfClaimed(long assetId, String token, List<SegmentDraft> drafts) {
        if (assets.selectOne(new QueryWrapper<AssetEntity>().select("id").eq("id", assetId)
                .eq("status", "PROCESSING").eq("claimToken", token).last("FOR UPDATE")) == null) {
            return Optional.empty();
        }
        List<Long> removed = deleteSegments(assetId);
        List<Long> ids = new ArrayList<>(drafts.size());
        for (SegmentDraft d : drafts) {
            AssetSegmentEntity row = row(assetId, d.pageNo(), d.understanding(), d.model(), d.promptVersion());
            segments.insert(row);
            ids.add(row.getId());
        }
        return Optional.of(new SegmentsWrite(List.copyOf(ids), removed));
    }

    @Override
    public Map<Long, AssetSegment> findSegmentsByIds(Collection<Long> segmentIds) {
        if (segmentIds.isEmpty()) return Map.of();
        return segments.selectByIds(segmentIds).stream().map(this::segment)
                .collect(Collectors.toMap(AssetSegment::id, Function.identity()));
    }

    @Override
    public Optional<DeviceAssetRef> findDeviceAssetRef(long assetId) {
        return deviceRefs(new QueryWrapper<AssetEntity>().eq("id", assetId)).stream().findFirst();
    }

    @Override
    public List<DeviceAssetRef> deviceAssetRefsOfSource(long sourceId, int limit) {
        if (limit <= 0) return List.of();
        return deviceRefs(new QueryWrapper<AssetEntity>().eq("sourceId", sourceId)
                .orderByAsc("id").last("LIMIT " + limit));
    }

    private List<DeviceAssetRef> deviceRefs(QueryWrapper<AssetEntity> query) {
        var rows = assets.selectList(query.select("id", "sourceId").eq("origin", "DEVICE"));
        if (rows.isEmpty()) return List.of();
        var ids = rows.stream().map(AssetEntity::getId).toList();
        var byAsset = segments.selectList(new QueryWrapper<AssetSegmentEntity>().select("id", "assetId")
                        .in("assetId", ids).orderByAsc("id")).stream()
                .collect(Collectors.groupingBy(AssetSegmentEntity::getAssetId,
                        Collectors.mapping(AssetSegmentEntity::getId, Collectors.toList())));
        return rows.stream().map(row -> new DeviceAssetRef(row.getId(), row.getSourceId(),
                byAsset.getOrDefault(row.getId(), List.of()))).toList();
    }

    @Override
    @Transactional
    public int deleteDeviceAssets(Collection<Long> assetIds) {
        if (assetIds.isEmpty()) return 0;
        var deviceIds = assets.selectList(new QueryWrapper<AssetEntity>().select("id")
                        .eq("origin", "DEVICE").in("id", assetIds).orderByAsc("id").last("FOR UPDATE"))
                .stream().map(AssetEntity::getId).toList();
        if (deviceIds.isEmpty()) return 0;
        contentGone(() -> deviceIds);
        segments.delete(new QueryWrapper<AssetSegmentEntity>().in("assetId", deviceIds));
        return assets.delete(new QueryWrapper<AssetEntity>().eq("origin", "DEVICE").in("id", deviceIds));
    }

    @Override
    public List<DeviceAssetRef> staleDeviceProcessing(Instant before, int limit) {
        if (limit <= 0) return List.of();
        return deviceRefs(new QueryWrapper<AssetEntity>().eq("status", "PROCESSING")
                .lt("updateTime", Date.from(before)).orderByAsc("id").last("LIMIT " + limit));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean deleteStaleDeviceProcessing(long assetId, Instant before,
                                               java.util.function.Consumer<List<Long>> removeIndex) {
        // Recheck under the row lock before touching the index. The candidate may now be READY.
        var locked = assets.selectOne(new QueryWrapper<AssetEntity>().select("id").eq("id", assetId)
                .eq("origin", "DEVICE").eq("status", "PROCESSING").lt("updateTime", Date.from(before))
                .last("FOR UPDATE"));
        if (locked == null) return false;
        var ids = segments.selectList(new QueryWrapper<AssetSegmentEntity>().select("id").eq("assetId", assetId))
                .stream().map(AssetSegmentEntity::getId).toList();
        removeIndex.accept(ids);
        return deleteDeviceAssets(List.of(assetId)) == 1;
    }

    @Override
    public Set<Long> existingSegmentIds(Collection<Long> ids) {
        if (ids.isEmpty()) return Set.of();
        return segments.selectList(new QueryWrapper<AssetSegmentEntity>().select("id").in("id", ids))
                .stream().map(AssetSegmentEntity::getId).collect(Collectors.toSet());
    }

    @Override
    public List<Long> readyDeviceSegmentIdsAfter(long afterId, int limit) {
        return limit <= 0 ? List.of() : segments.readyDeviceSegmentIdsAfter(afterId, limit);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean lockReadyImage(long assetId) {
        return assets.lockReadyImage(assetId) != null;
    }

    @Override
    public Map<Long, Long> firstSegmentIds(Collection<Long> assetIds) {
        if (assetIds.isEmpty()) return Map.of();
        return segments.selectList(new QueryWrapper<AssetSegmentEntity>().select("assetId", "id")
                        .eq("pageNo", 1).in("assetId", assetIds))
                .stream().collect(Collectors.toMap(AssetSegmentEntity::getAssetId, AssetSegmentEntity::getId));
    }
}
