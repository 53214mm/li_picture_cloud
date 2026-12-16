package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.DeviceContext;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
public class DeviceController {
    public record Me(long deviceId, String deviceName, long boundUserId, Object source) {}

    @GetMapping(value = "/device/me", produces = "application/json")
    public BaseResponse<Me> me(@RequestAttribute(DeviceContext.ATTR) DeviceContext context) {
        return ResultUtils.success(new Me(context.deviceId(), context.deviceName(), context.userId(), null));
    }
}
