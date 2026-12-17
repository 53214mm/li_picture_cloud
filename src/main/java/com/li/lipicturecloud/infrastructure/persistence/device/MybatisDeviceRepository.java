package com.li.lipicturecloud.infrastructure.persistence.device;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.mapper.AssetSourceMapper;
import com.li.lipicturecloud.mapper.DeviceMapper;
import com.li.lipicturecloud.model.entity.AssetSourceEntity;
import com.li.lipicturecloud.model.entity.DeviceEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class MybatisDeviceRepository implements DeviceRepository {
    private final DeviceMapper devices;
    private final AssetSourceMapper sources;
    private final JdbcTemplate jdbc;

    @Override public Device insert(long userId, String name, String tokenHash) {
        var row = new DeviceEntity();
        row.setUserId(userId);
        row.setName(name);
        row.setTokenHash(tokenHash);
        row.setStatus(DeviceStatus.ACTIVE.name());
        devices.insert(row);
        return findById(row.getId()).orElseThrow();
    }

    @Override public Optional<Device> findByTokenHash(String hash) {
        return Optional.ofNullable(devices.selectOne(new QueryWrapper<DeviceEntity>().eq("tokenHash", hash)))
                .map(this::device);
    }

    @Override public Optional<Device> findById(long id) {
        return Optional.ofNullable(devices.selectById(id)).map(this::device);
    }

    @Override public List<Device> listByUser(long userId) {
        return devices.selectList(new QueryWrapper<DeviceEntity>().eq("userId", userId)
                .orderByDesc("createTime", "id")).stream().map(this::device).toList();
    }

    @Override public void touch(long deviceId, Instant now) {
        devices.update(null, new UpdateWrapper<DeviceEntity>().set("lastSeenAt", now).eq("id", deviceId)
                .and(w -> w.isNull("lastSeenAt").or().lt("lastSeenAt", now.minusSeconds(300))));
    }

    @Override public Optional<AssetSource> activeSource(long deviceId) {
        return Optional.ofNullable(sources.selectOne(new QueryWrapper<AssetSourceEntity>()
                .eq("deviceId", deviceId).ne("status", SourceStatus.REVOKED.name())))
                .map(s -> new AssetSource(s.getId(), s.getUserId(), s.getDeviceId(), s.getFolderPath(),
                        SourceStatus.valueOf(s.getStatus()), s.getFileCountHint(), s.getCreateTime(),
                        s.getUpdateTime(), s.getRevokedAt()));
    }

    @Override public Set<Long> liveSources(Collection<Long> sourceIds) {
        if (sourceIds.isEmpty()) return Set.of();
        return Set.copyOf(sources.selectList(new QueryWrapper<AssetSourceEntity>().select("id")
                        .in("id", sourceIds).ne("status", SourceStatus.REVOKED.name()))
                .stream().map(AssetSourceEntity::getId).toList());
    }

    @Override public List<SourceDevice> describeSources(long userId, Collection<Long> sourceIds) {
        if (sourceIds.isEmpty()) return List.of();
        var query = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        return query.query("""
                SELECT s.id, d.id, d.name, s.status
                FROM asset_source s JOIN device d ON d.id = s.deviceId
                WHERE s.id IN (:ids) AND s.userId = :owner AND d.userId = :owner
                  AND d.status = 'ACTIVE' AND s.status IN ('ACTIVE','PAUSED','UNAVAILABLE')
                """, Map.of("ids", sourceIds, "owner", userId),
                (rs, i) -> new SourceDevice(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        SourceStatus.valueOf(rs.getString(4))));
    }

    @Override public List<Long> revokedSourcesWithAssets(int limit) {
        if (limit <= 0) return List.of();
        return jdbc.queryForList("""
                SELECT s.id FROM asset_source s
                WHERE s.status='REVOKED' AND EXISTS
                    (SELECT 1 FROM asset a WHERE a.origin='DEVICE' AND a.sourceId=s.id)
                ORDER BY s.id LIMIT ?
                """, Long.class, limit);
    }

    @Override public boolean lockActiveSource(long sourceId) {
        var row = sources.selectOne(new QueryWrapper<AssetSourceEntity>().select("status")
                .eq("id", sourceId).last("FOR UPDATE"));
        return row != null && SourceStatus.ACTIVE.name().equals(row.getStatus());
    }

    @Override public Optional<Device> lockDevice(long deviceId) {
        return Optional.ofNullable(devices.selectOne(new QueryWrapper<DeviceEntity>()
                .eq("id", deviceId).last("FOR UPDATE"))).map(this::device);
    }

    @Override public void revokeDevice(long deviceId, Instant now) {
        devices.update(null, new UpdateWrapper<DeviceEntity>().eq("id", deviceId)
                .ne("status", DeviceStatus.REVOKED.name())
                .set("status", DeviceStatus.REVOKED.name()).set("revokedAt", now));
    }

    @Override public List<Long> sourceIdsOfDevice(long deviceId) {
        return sources.selectList(new QueryWrapper<AssetSourceEntity>().select("id")
                        .eq("deviceId", deviceId).orderByAsc("id"))
                .stream().map(AssetSourceEntity::getId).toList();
    }

    @Override public AssetSource createSource(long deviceId, long owner, String folderPath, Integer fileCount) {
        var row = new AssetSourceEntity();
        row.setUserId(owner);
        row.setDeviceId(deviceId);
        row.setActiveKey(deviceId);
        row.setFolderPath(folderPath);
        row.setFileCountHint(fileCount);
        row.setStatus(SourceStatus.ACTIVE.name());
        sources.insert(row);
        return activeSource(deviceId).orElseThrow();
    }

    @Override public void updateSource(long sourceId, SourceStatus status, Instant now) {
        var change = new UpdateWrapper<AssetSourceEntity>().eq("id", sourceId)
                .set("status", status.name()).set("updateTime", now);
        if (status == SourceStatus.REVOKED) change.set("activeKey", null).set("revokedAt", now);
        sources.update(null, change);
    }

    @Override public Map<Long, SourceSummary> sourceSummaries(long owner, Long deviceId) {
        // One query for the device list, including sources that have no ready assets yet.
        String sql = """
                SELECT s.deviceId, s.id, s.folderPath, s.status, COUNT(a.id) AS readyCount
                FROM asset_source s
                LEFT JOIN asset a ON a.sourceId = s.id AND a.ownerUserId = s.userId
                    AND a.origin = 'DEVICE' AND a.status = 'READY'
                WHERE s.userId = ? AND s.status <> 'REVOKED'
                """ + (deviceId == null ? "" : " AND s.deviceId = ?")
                + " GROUP BY s.deviceId, s.id, s.folderPath, s.status";
        Object[] args = deviceId == null ? new Object[]{owner} : new Object[]{owner, deviceId};
        var result = new HashMap<Long, SourceSummary>();
        jdbc.query(sql, rs -> {
            result.put(rs.getLong("deviceId"), new SourceSummary(rs.getLong("id"), rs.getString("folderPath"),
                    SourceStatus.valueOf(rs.getString("status")), rs.getLong("readyCount")));
        }, args);
        return result;
    }

    private Device device(DeviceEntity e) {
        return new Device(e.getId(), e.getUserId(), e.getName(), DeviceStatus.valueOf(e.getStatus()),
                e.getLastSeenAt(), e.getCreateTime());
    }
}
