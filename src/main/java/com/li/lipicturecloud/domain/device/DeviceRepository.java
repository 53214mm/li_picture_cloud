package com.li.lipicturecloud.domain.device;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DeviceRepository {
    Device insert(long userId, String name, String tokenHash);
    Optional<Device> findByTokenHash(String tokenHash);
    Optional<Device> findById(long id);
    List<Device> listByUser(long userId);
    void touch(long deviceId, Instant now);
    Optional<AssetSource> activeSource(long deviceId);
}
