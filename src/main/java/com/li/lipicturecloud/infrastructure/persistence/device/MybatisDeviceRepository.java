package com.li.lipicturecloud.infrastructure.persistence.device;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.mapper.AssetSourceMapper;
import com.li.lipicturecloud.mapper.DeviceMapper;
import com.li.lipicturecloud.model.entity.AssetSourceEntity;
import com.li.lipicturecloud.model.entity.DeviceEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class MybatisDeviceRepository implements DeviceRepository {
    private final DeviceMapper devices;
    private final AssetSourceMapper sources;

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

    private Device device(DeviceEntity e) {
        return new Device(e.getId(), e.getUserId(), e.getName(), DeviceStatus.valueOf(e.getStatus()),
                e.getLastSeenAt(), e.getCreateTime());
    }
}
