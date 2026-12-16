package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.Pairing;
import lombok.RequiredArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.li.lipicturecloud.application.device.DeviceTokens.*;
import static org.springframework.http.HttpStatus.*;

@RequiredArgsConstructor
public class DevicePairingService {
    private final PairingStore store;
    private final DeviceRepository devices;
    private final Clock clock;
    private final Duration ttl;

    public record Created(String pairingId, String userCode, String pollSecret, int expiresIn) {
        @Override public String toString() { return "Created[redacted]"; }
    }
    public record Approved(String deviceName, Instant createdAt) {}
    public record Issued(long deviceId, String deviceToken, long boundUserId) {
        @Override public String toString() { return "Issued[deviceId=" + deviceId + "]"; }
    }

    public Created create(String name, String ip) {
        if (!store.allowCreate(ip)) throw new DeviceApiException(TOO_MANY_REQUESTS, "TOO_MANY_PAIRINGS");
        String label = name == null || name.isBlank() ? "Windows 电脑" : name.strip();
        if (label.codePointCount(0, label.length()) > 64) label = label.substring(0, label.offsetByCodePoints(0, 64));
        for (int attempt = 0; attempt < 5; attempt++) {
            String id = UUID.randomUUID().toString();
            String secret = random32();
            var value = new Pairing(userCode(), sha256Hex(secret), label, clock.instant(), null);
            if (store.save(id, value, ttl))
                return new Created(id, value.userCode(), secret, Math.toIntExact(ttl.toSeconds()));
        }
        throw new DeviceApiException(SERVICE_UNAVAILABLE, "PAIRING_UNAVAILABLE");
    }

    public Approved approve(String code, long userId) {
        String id = store.idByCode(code).orElseThrow(this::notFound);
        var value = store.find(id).filter(this::valid).filter(p -> code.equals(p.userCode())).orElseThrow(this::notFound);
        if (value.approvedUserId() != null || !store.approve(id, value, userId)) {
            if (store.find(id).filter(this::valid).isEmpty()) throw notFound();
            throw new DeviceApiException(CONFLICT, "PAIRING_USED");
        }
        return new Approved(value.deviceName(), value.createdAt());
    }

    public Optional<Issued> poll(String id, String secret) {
        if (secret == null || id.contains(":")) throw gone();
        var value = store.find(id).filter(this::valid).orElseThrow(this::gone);
        if (!MessageDigest.isEqual(value.pollSecretHash().getBytes(StandardCharsets.US_ASCII),
                sha256Hex(secret).getBytes(StandardCharsets.US_ASCII))) throw gone();
        if (value.approvedUserId() == null) return Optional.empty();
        if (!store.consume(id)) throw gone();
        String token = random32();
        try {
            var device = devices.insert(value.approvedUserId(), value.deviceName(), sha256Hex(token));
            return Optional.of(new Issued(device.id(), token, device.userId()));
        } catch (RuntimeException ex) {
            // The pairing is spent even when the database write fails.
            throw gone();
        }
    }

    private boolean valid(Pairing p) { return clock.instant().isBefore(p.createdAt().plus(ttl)); }
    private DeviceApiException gone() { return new DeviceApiException(GONE, "PAIRING_GONE"); }
    private DeviceApiException notFound() { return new DeviceApiException(NOT_FOUND, "PAIRING_NOT_FOUND"); }
}
