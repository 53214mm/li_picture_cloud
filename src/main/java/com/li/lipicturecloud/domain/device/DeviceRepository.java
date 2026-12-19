package com.li.lipicturecloud.domain.device;

import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface DeviceRepository {
    Device insert(long userId, String name, String tokenHash);
    Optional<Device> findByTokenHash(String tokenHash);
    Optional<Device> findById(long id);
    List<Device> listByUser(long userId);
    void touch(long deviceId, Instant now);
    Optional<AssetSource> activeSource(long deviceId);
    boolean lockActiveSource(long sourceId);
    Optional<Device> lockDevice(long deviceId);
    void revokeDevice(long deviceId, Instant now);
    List<Long> sourceIdsOfDevice(long deviceId);
    Set<Long> liveSources(Collection<Long> sourceIds);
    record SourceDevice(long sourceId, long deviceId, String name, SourceStatus status) {}
    List<SourceDevice> describeSources(long userId, Collection<Long> sourceIds);
    List<Long> revokedSourcesWithAssets(int limit);
    AssetSource createSource(long deviceId, long owner, String folderPath, Integer fileCount);
    void updateSource(long sourceId, SourceStatus status, Instant now);

    record SourceSummary(long id, String folderPath, SourceStatus status, long readyCount) {
        @Override public String toString() { return "SourceSummary[id=" + id + ", status=" + status + "]"; }
    }

    Map<Long, SourceSummary> sourceSummaries(long owner, Long deviceId);
}
