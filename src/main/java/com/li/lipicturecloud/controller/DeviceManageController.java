package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.DeviceSourceService;
import com.li.lipicturecloud.application.device.DeviceApiException;
import com.li.lipicturecloud.application.device.DeviceAssetDeletionService;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.DeviceStatus;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
public class DeviceManageController {
    private final DeviceRepository devices;
    private final UserService users;
    private final DeviceSourceService sources;
    private final DeviceAssetDeletionService deletion;

    @DeleteMapping("/devices/{deviceId}")
    public ResponseEntity<Void> remove(@PathVariable long deviceId, HttpServletRequest request) {
        var sourceIds = sources.removeDevice(users.getLoginUser(request).getId(), deviceId)
                .orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        sourceIds.forEach(deletion::purgeAfterRevocation);
        return ResponseEntity.noContent().build();
    }

    public record Item(long id, String name, DeviceStatus status, Instant lastSeenAt, Instant createdAt,
                       DeviceRepository.SourceSummary source) {}

    @GetMapping(value = "/devices", produces = "application/json")
    public BaseResponse<List<Item>> list(HttpServletRequest request) {
        long owner = users.getLoginUser(request).getId();
        var summaries = sources.list(owner);
        return ResultUtils.success(devices.listByUser(owner).stream()
                .map(d -> new Item(d.id(), d.name(), d.status(), d.lastSeenAt(), d.createdAt(), summaries.get(d.id())))
                .toList());
    }
}
