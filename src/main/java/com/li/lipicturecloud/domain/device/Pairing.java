package com.li.lipicturecloud.domain.device;

import java.time.Instant;

public record Pairing(String userCode, String pollSecretHash, String deviceName, Instant createdAt, Long approvedUserId) {
    public Pairing approvedBy(long userId) {
        return new Pairing(userCode, pollSecretHash, deviceName, createdAt, userId);
    }

    @Override public String toString() { return "Pairing[approved=" + (approvedUserId != null) + "]"; }
}
