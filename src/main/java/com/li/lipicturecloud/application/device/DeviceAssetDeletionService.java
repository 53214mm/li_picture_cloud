package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.recall.RecallIndex;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.SourceStatus;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

import static org.springframework.http.HttpStatus.*;

@Slf4j
@RequiredArgsConstructor
public class DeviceAssetDeletionService {
    private final DeviceRepository devices;
    private final AssetRepository assets;
    private final RecallIndex index;

    public void deleteOne(DeviceContext device, long assetId) {
        String stage = "write";
        try {
            var source = devices.activeSource(device.deviceId())
                    .filter(s -> s.deviceId() == device.deviceId() && s.userId() == device.userId()
                            && s.status() != SourceStatus.REVOKED)
                    .orElseThrow(() -> new DeviceApiException(CONFLICT, "SOURCE_NOT_ACTIVE"));
            var ref = assets.findDeviceAssetRef(assetId).filter(a -> a.sourceId() == source.id())
                    .orElseThrow(() -> new DeviceApiException(NOT_FOUND, "NOT_FOUND"));
            stage = "index";
            index.removeSegments(ref.segmentIds());
            stage = "write";
            assets.deleteDeviceAssets(List.of(assetId));
            log.info("device_asset_deleted deviceId={} assetId={}", device.deviceId(), assetId);
        } catch (DeviceApiException error) {
            throw error;
        } catch (RuntimeException failure) {
            log.warn("device_asset_delete_failed deviceId={} assetId={} stage={} exception={}",
                    device.deviceId(), assetId, stage, failure.getClass().getSimpleName());
            throw new DeviceApiException(SERVICE_UNAVAILABLE, "RETRY_LATER", 60L);
        }
    }
}
