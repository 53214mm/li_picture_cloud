package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.DeviceRepository.SourceSummary;
import com.li.lipicturecloud.domain.device.DeviceStatus;
import com.li.lipicturecloud.domain.device.SourceStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Locale;
import java.util.Map;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
public class DeviceSourceService {
    private final DeviceRepository devices;
    private final Clock clock;

    public record Authorization(long sourceId, SourceStatus status, boolean adopted) {}

    @Transactional
    public Authorization authorize(DeviceContext device, String folderPath, Integer fileCount) {
        if (folderPath == null || folderPath.isBlank() || folderPath.codePointCount(0, folderPath.length()) > 512
                || fileCount != null && fileCount < 0) throw badSource();
        lock(device);
        var current = devices.activeSource(device.deviceId());
        if (current.isPresent()) {
            var source = current.get();
            if (!normalized(source.folderPath()).equals(normalized(folderPath)))
                throw new DeviceApiException(CONFLICT, "SOURCE_EXISTS");
            return new Authorization(source.id(), source.status(), true);
        }
        var source = devices.createSource(device.deviceId(), device.userId(), folderPath, fileCount);
        return new Authorization(source.id(), source.status(), false);
    }

    @Transactional
    public void changeStatus(DeviceContext device, String status) {
        if (status == null) throw badSource();
        SourceStatus next = switch (status) {
            case "ACTIVE", "PAUSED", "UNAVAILABLE" -> SourceStatus.valueOf(status);
            default -> throw badSource();
        };
        lock(device);
        var source = devices.activeSource(device.deviceId())
                .orElseThrow(() -> new DeviceApiException(NOT_FOUND, "NO_SOURCE"));
        devices.updateSource(source.id(), next, clock.instant());
    }

    @Transactional
    public Optional<Long> revoke(DeviceContext device) {
        lock(device);
        return devices.activeSource(device.deviceId()).map(source -> {
            devices.updateSource(source.id(), SourceStatus.REVOKED, clock.instant());
            return source.id();
        });
    }

    @Transactional
    public Optional<List<Long>> removeDevice(long owner, long deviceId) {
        var device = devices.lockDevice(deviceId).filter(d -> d.userId() == owner);
        if (device.isEmpty()) return Optional.empty();
        var now = clock.instant();
        devices.revokeDevice(deviceId, now);
        devices.activeSource(deviceId)
                .ifPresent(source -> devices.updateSource(source.id(), SourceStatus.REVOKED, now));
        return Optional.of(devices.sourceIdsOfDevice(deviceId));
    }

    public SourceSummary current(DeviceContext device) {
        return devices.sourceSummaries(device.userId(), device.deviceId()).get(device.deviceId());
    }

    public Map<Long, SourceSummary> list(long owner) {
        return devices.sourceSummaries(owner, null);
    }

    private void lock(DeviceContext device) {
        var locked = devices.lockDevice(device.deviceId()).filter(d -> d.userId() == device.userId())
                .orElseThrow(() -> new DeviceApiException(UNAUTHORIZED, "DEVICE_UNAUTHORIZED"));
        if (locked.status() != DeviceStatus.ACTIVE) throw new DeviceApiException(UNAUTHORIZED, "DEVICE_REVOKED");
    }

    private static String normalized(String path) {
        int end = path.length();
        while (end > 0 && (path.charAt(end - 1) == '\\' || path.charAt(end - 1) == '/')) end--;
        return path.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private static DeviceApiException badSource() { return new DeviceApiException(BAD_REQUEST, "BAD_SOURCE"); }
}
