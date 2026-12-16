package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.Pairing;
import java.time.Duration;
import java.util.Optional;

public interface PairingStore {
    boolean allowCreate(String ip);
    boolean save(String id, Pairing value, Duration ttl);
    Optional<Pairing> find(String id);
    Optional<String> idByCode(String userCode);
    boolean approve(String id, Pairing expected, long userId);
    boolean consume(String id);
}
