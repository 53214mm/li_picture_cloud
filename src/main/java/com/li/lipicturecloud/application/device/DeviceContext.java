package com.li.lipicturecloud.application.device;

public record DeviceContext(long deviceId, long userId, String deviceName) {
    public static final String ATTR = "com.li.lipicturecloud.deviceContext";
}
