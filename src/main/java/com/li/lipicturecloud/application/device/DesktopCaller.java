package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.*;
import lombok.RequiredArgsConstructor;
import java.util.Optional;

@RequiredArgsConstructor
public class DesktopCaller {
    private final DeviceRepository devices;

    public Optional<DesktopContext> resolve(String token, long userId) {
        if (token == null || token.length() > 128 || token.isBlank()) return Optional.empty();
        return devices.findByTokenHash(DeviceTokens.sha256Hex(token))
                .filter(d -> active(d,userId)).map(d -> new DesktopContext(userId,d.id()));
    }

    public boolean stillActive(DesktopContext who) {
        return devices.findById(who.deviceId()).filter(d -> active(d,who.userId())).isPresent();
    }

    public boolean lockActive(DesktopContext who) {
        return devices.lockDevice(who.deviceId()).filter(d -> active(d,who.userId())).isPresent();
    }

    private boolean active(Device device, long userId) {
        return device.userId() == userId && device.status() == DeviceStatus.ACTIVE;
    }
}
