package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.DeviceStatus;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
public class DeviceManageController {
    private final DeviceRepository devices;
    private final UserService users;

    public record Item(long id, String name, DeviceStatus status, Instant lastSeenAt, Instant createdAt, Object source) {}

    @GetMapping(value = "/devices", produces = "application/json")
    public BaseResponse<List<Item>> list(HttpServletRequest request) {
        long owner = users.getLoginUser(request).getId();
        return ResultUtils.success(devices.listByUser(owner).stream()
                .map(d -> new Item(d.id(), d.name(), d.status(), d.lastSeenAt(), d.createdAt(), null)).toList());
    }
}
