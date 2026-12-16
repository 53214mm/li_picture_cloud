package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DevicePairingServiceTest {
    final Clock clock = mock(Clock.class);
    final Instant now = Instant.parse("2026-12-16T00:00:00Z");
    final DeviceRepository devices = mock(DeviceRepository.class);
    final InMemoryPairingStore store = new InMemoryPairingStore();
    final DevicePairingService service = new DevicePairingService(store, devices, clock, Duration.ofMinutes(10));

    DevicePairingServiceTest() { when(clock.instant()).thenReturn(now); }

    private static class InMemoryPairingStore implements PairingStore {
        final Map<String, Pairing> data = new HashMap<>();
        int requests;
        public boolean allowCreate(String ip) { return ++requests <= 20; }
        public boolean save(String id, Pairing value, Duration ttl) { return data.putIfAbsent(id,value) == null; }
        public Optional<Pairing> find(String id) { return Optional.ofNullable(data.get(id)); }
        public Optional<String> idByCode(String code) {
            return data.keySet().stream().filter(k -> data.get(k).userCode().equals(code)).findFirst();
        }
        public boolean approve(String id, Pairing expected, long userId) {
            return data.replace(id, expected, expected.approvedBy(userId));
        }
        public boolean consume(String id) { return data.remove(id) != null; }
    }

    private DevicePairingService.Created create() { return service.create(" DESKTOP-A ", "local"); }
    private void fails(Runnable call, HttpStatus status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(DeviceApiException.class, ex -> {
            assertThat(ex.status()).isEqualTo(status);
            assertThat(ex.code()).isEqualTo(code);
        });
    }

    @Test void createReturnsEightCharCodeAndSecret() {
        var c = create();
        assertThat(c.userCode().matches("[A-HJ-NP-Z2-9]{8}")).isTrue();
        assertThat(Base64.getUrlDecoder().decode(c.pollSecret()).length).isEqualTo(32);
        assertThat(c.expiresIn()).isEqualTo(600);
        assertThat(store.find(c.pairingId()).orElseThrow().pollSecretHash().equals(DeviceTokens.sha256Hex(c.pollSecret()))).isTrue();
    }

    @Test void pollBeforeApprovalIsPending() {
        var c = create();
        assertThat(service.poll(c.pairingId(), c.pollSecret())).isEmpty();
    }

    @Test void wrongSecretLooksGone() {
        var c = create();
        fails(() -> service.poll(c.pairingId(), "invalid"), HttpStatus.GONE, "PAIRING_GONE");
        fails(() -> service.poll("unknown", "invalid"), HttpStatus.GONE, "PAIRING_GONE");
        assertThat(service.poll(c.pairingId(), c.pollSecret())).isEmpty();
    }

    @Test void approvedPairingIssuesTokenOnce() {
        var c = create();
        service.approve(c.userCode(), 7);
        when(devices.insert(eq(7L), eq("DESKTOP-A"), anyString()))
                .thenReturn(new Device(5,7,"DESKTOP-A",DeviceStatus.ACTIVE,null,now));
        var token = service.poll(c.pairingId(), c.pollSecret()).orElseThrow();
        assertThat(token.boundUserId()).isEqualTo(7);
        assertThat(token.deviceId()).isEqualTo(5);
        verify(devices).insert(7,"DESKTOP-A",DeviceTokens.sha256Hex(token.deviceToken()));
        fails(() -> service.poll(c.pairingId(), c.pollSecret()), HttpStatus.GONE, "PAIRING_GONE");
    }

    @Test void failedInsertConsumesPairing() {
        var c = create();
        service.approve(c.userCode(),7);
        when(devices.insert(anyLong(), anyString(), anyString())).thenThrow(new IllegalStateException());
        fails(() -> service.poll(c.pairingId(), c.pollSecret()), HttpStatus.GONE, "PAIRING_GONE");
        fails(() -> service.poll(c.pairingId(), c.pollSecret()), HttpStatus.GONE, "PAIRING_GONE");
        verify(devices, times(1)).insert(anyLong(),anyString(),anyString());
    }

    @Test void expiredPairingIsGone() {
        var c = create();
        when(clock.instant()).thenReturn(now.plusSeconds(601));
        fails(() -> service.poll(c.pairingId(), c.pollSecret()), HttpStatus.GONE, "PAIRING_GONE");
        fails(() -> service.approve(c.userCode(),7), HttpStatus.NOT_FOUND, "PAIRING_NOT_FOUND");
    }

    @Test void secondApprovalIsRejected() {
        var c = create();
        service.approve(c.userCode(),7);
        fails(() -> service.approve(c.userCode(),8), HttpStatus.CONFLICT, "PAIRING_USED");
    }

    @Test void unknownCodeNotFound() {
        fails(() -> service.approve("unknown",7), HttpStatus.NOT_FOUND, "PAIRING_NOT_FOUND");
    }

    @Test void deviceNameIsTrimmedAndLimited() {
        assertThat(service.approve(create().userCode(),7).deviceName()).isEqualTo("DESKTOP-A");
        assertThat(service.approve(service.create(" ", "local").userCode(),7).deviceName()).isEqualTo("Windows 电脑");
        assertThat(service.approve(service.create("机".repeat(70), "local").userCode(),7).deviceName()).hasSize(64);
    }

    @Test void limitsAnonymousCreation() {
        for (int i=0;i<20;i++) create();
        fails(this::create, HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_PAIRINGS");
    }
}
