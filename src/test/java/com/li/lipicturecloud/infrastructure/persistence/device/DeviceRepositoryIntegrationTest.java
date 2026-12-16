package com.li.lipicturecloud.infrastructure.persistence.device;

import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.mapper.AssetSourceMapper;
import com.li.lipicturecloud.model.entity.AssetSourceEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DeviceRepositoryIntegrationTest {
    @Autowired DeviceRepository devices;
    @Autowired AssetSourceMapper sources;
    @Autowired JdbcTemplate jdbc;
    private static final String HASH = "a".repeat(64);

    @Test void insertsAndFindsByTokenHash() {
        var device = devices.insert(7, "DESKTOP-A", HASH);
        assertThat(devices.findByTokenHash(HASH)).contains(device);
        assertThat(device.userId()).isEqualTo(7);
        assertThat(device.status()).isEqualTo(DeviceStatus.ACTIVE);
        assertThat(device.createdAt()).isNotNull();
        assertThat(device.lastSeenAt()).isNull();
    }

    @Test void duplicateTokenHashIsRejected() {
        devices.insert(7, "A", HASH);
        assertThatThrownBy(() -> devices.insert(8, "B", HASH)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void listsOnlyOwnDevices() {
        var first = devices.insert(7, "A", HASH);
        var second = devices.insert(7, "B", "b".repeat(64));
        devices.insert(8, "C", "c".repeat(64));
        assertThat(devices.listByUser(7)).containsExactly(second, first);
    }

    private long source(long deviceId) {
        var row = new AssetSourceEntity();
        row.setDeviceId(deviceId);
        row.setActiveKey(deviceId);
        row.setUserId(7L);
        row.setFolderPath("demo");
        row.setStatus("ACTIVE");
        sources.insert(row);
        return row.getId();
    }

    @Test void oneActiveSourcePerDevice() {
        long id = devices.insert(7, "A", HASH).id();
        source(id);
        assertThatThrownBy(() -> source(id)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void revokedSourceFreesTheSlot() {
        long id = devices.insert(7, "A", HASH).id();
        long old = source(id);
        jdbc.update("UPDATE asset_source SET status='REVOKED', activeKey=NULL WHERE id=?", old);
        assertThat(devices.activeSource(id)).isEmpty();
        long replacement = source(id);
        assertThat(devices.activeSource(id).orElseThrow().id()).isEqualTo(replacement);
    }

    @Test void touchUpdatesLastSeenOnlyWhenOlderThanFiveMinutes() {
        long id = devices.insert(7, "A", HASH).id();
        Instant now = Instant.parse("2026-12-16T00:00:00Z");
        devices.touch(id, now);
        devices.touch(id, now.plusSeconds(300));
        assertThat(devices.findById(id).orElseThrow().lastSeenAt()).isEqualTo(now);
        devices.touch(id, now.plusSeconds(301));
        assertThat(devices.findById(id).orElseThrow().lastSeenAt()).isEqualTo(now.plusSeconds(301));
    }
}
