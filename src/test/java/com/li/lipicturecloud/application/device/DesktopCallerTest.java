package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.*;
import org.junit.jupiter.api.Test;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DesktopCallerTest {
    final DeviceRepository devices = mock(DeviceRepository.class);
    final DesktopCaller caller = new DesktopCaller(devices);
    final String key = DeviceTokens.random32();
    final DesktopContext who = new DesktopContext(7, 9);

    void given(long user, DeviceStatus status) {
        var d = Optional.of(new Device(9, user, "", status, null, null));
        when(devices.findByTokenHash(DeviceTokens.sha256Hex(key))).thenReturn(d);
        when(devices.findById(9)).thenReturn(d);
        when(devices.lockDevice(9)).thenReturn(d);
    }

    @Test void ownActiveAccepted() {
        given(7, DeviceStatus.ACTIVE);
        assertThat(caller.resolve(key,7)).contains(who);
        assertThat(caller.stillActive(who)).isTrue();
        assertThat(caller.lockActive(who)).isTrue();
        verify(devices).lockDevice(9);
    }
    @Test void missingOrBlank() {
        assertThat(caller.resolve(null,7)).isEmpty();
        assertThat(caller.resolve(" ",7)).isEmpty();
        verifyNoInteractions(devices);
    }
    @Test void unknownToken() { assertThat(caller.resolve(key,7)).isEmpty(); }
    @Test void revoked() { given(7, DeviceStatus.REVOKED); rejected(); }
    @Test void otherUsersDevice() { given(8, DeviceStatus.ACTIVE); rejected(); }
    @Test void overlongRejected() {
        assertThat(caller.resolve("x".repeat(129),7)).isEmpty();
        verifyNoInteractions(devices);
    }
    void rejected() {
        assertThat(caller.resolve(key,7)).isEmpty();
        assertThat(caller.stillActive(who)).isFalse();
        assertThat(caller.lockActive(who)).isFalse();
    }
}
