package com.li.lipicturecloud.application.recall;

/** 结果页只需要设备标识和状态，不传递授权目录。 */
public record DeviceSourceView(long sourceId, long deviceId, String deviceName, String status) { }
