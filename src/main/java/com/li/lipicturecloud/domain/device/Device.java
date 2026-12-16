package com.li.lipicturecloud.domain.device;

import java.time.Instant;

public record Device(long id, long userId, String name, DeviceStatus status, Instant lastSeenAt, Instant createdAt) {}
