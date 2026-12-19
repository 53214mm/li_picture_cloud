package com.li.lipicturecloud.application.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.domain.device.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.li.lipicturecloud.application.recall.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.device.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:device_source;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"})
@ActiveProfiles("test")
@Transactional
class DeviceSourceServiceIntegrationTest {
    @Test void describeJoinsDeviceNameAndSkipsRevoked() {
        var details = (DeviceSourceLookup.Detailed) lookup;
        long old = service.authorize(device,FOLDER,1).sourceId();
        service.revoke(device);
        long current = service.authorize(device,FOLDER,1).sourceId();
        var ids = java.util.List.of(old,current,-1L);
        for (String status : java.util.List.of("ACTIVE","PAUSED","UNAVAILABLE")) {
            service.changeStatus(device,status);
            assertThat(details.describe(7,ids)).containsExactly(
                    entry(current,new DeviceSourceView(current,device.deviceId(),"test",status)));
        }
        assertThat(details.describe(8,ids)).isEmpty();
        assertThat(details.describe(7,java.util.List.of())).isEmpty();
        jdbc.update("UPDATE asset_source SET userId=8 WHERE id=?",current);
        assertThat(details.describe(7,ids)).isEmpty();
        assertThat(details.describe(8,ids)).isEmpty();
        jdbc.update("UPDATE asset_source SET userId=7 WHERE id=?",current);
        jdbc.update("UPDATE device SET status='REVOKED' WHERE id=?",device.deviceId());
        assertThat(details.describe(7,ids)).isEmpty();
    }
    @MockitoBean UnderstandingModel model;
    @MockitoBean RecallEmbedder embedder;
    @MockitoBean RecallQuota quota;
    @MockitoBean RecallIndex index;
    @Autowired DeviceRepository devices;
    @Autowired DeviceSourceService service;
    @Autowired DeviceSourceLookup lookup;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper json;
    private DeviceContext device;
    private static final String FOLDER = "D:\\Shots";
    private static final String HEADER = "Device source-fixture";

    @BeforeEach void setUp() {
        var d = devices.insert(7, "test", DeviceTokens.sha256Hex("source-fixture"));
        device = new DeviceContext(d.id(), d.userId(), d.name());
    }

    @Test void removeDeviceRevokesDeviceAndSource() {
        long source = service.authorize(device, FOLDER, 1).sourceId();
        assertThat(service.removeDevice(7, device.deviceId())).contains(java.util.List.of(source));
        assertThat(devices.findById(device.deviceId()).orElseThrow().status()).isEqualTo(DeviceStatus.REVOKED);
        assertThat(devices.activeSource(device.deviceId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device WHERE id=? AND revokedAt IS NOT NULL",
                Integer.class, device.deviceId())).isOne();
    }

    @Test void removeOtherUsersDeviceReturnsEmpty() {
        service.authorize(device, FOLDER, 1);
        assertThat(service.removeDevice(42, device.deviceId())).isEmpty();
        assertThat(service.removeDevice(7, -1)).isEmpty();
        assertThat(devices.activeSource(device.deviceId())).isPresent();
        assertThat(devices.findById(device.deviceId()).orElseThrow().status()).isEqualTo(DeviceStatus.ACTIVE);
    }

    @Test void removeRevokedDeviceStillReturnsSources() {
        long old = service.authorize(device, FOLDER, 1).sourceId();
        assertThat(service.revoke(device)).contains(old);
        assertThat(service.revoke(device)).isEmpty();
        long current = service.authorize(device, FOLDER, 1).sourceId();
        service.removeDevice(7, device.deviceId());
        assertThat(service.removeDevice(7, device.deviceId())).contains(java.util.List.of(old, current));
    }

    @Test void liveLookupExcludesRevokedAndMissingAndRetainsPausedAndOffline() {
        long old = service.authorize(device, FOLDER, 1).sourceId();
        service.revoke(device);
        long current = service.authorize(device, FOLDER, 1).sourceId();
        for (String status : java.util.List.of("ACTIVE","PAUSED","UNAVAILABLE")) {
            service.changeStatus(device, status);
            assertThat(lookup.liveSources(java.util.List.of(old,current,-1L))).containsExactly(current);
        }
        assertThat(lookup.liveSources(java.util.List.of())).isEmpty();
    }

    @Test void cleanupOnlyFindsRevokedSourcesWithDeviceRows() {
        long old = service.authorize(device,FOLDER,1).sourceId();
        jdbc.update("""
                INSERT INTO asset(id,kind,origin,ownerUserId,sourceId,contentHash,capturedAt,status)
                VALUES (19,'IMAGE','DEVICE',7,?,?,CURRENT_TIMESTAMP,'READY')
                """,old,"c".repeat(64));
        assertThat(devices.revokedSourcesWithAssets(20)).isEmpty();
        service.revoke(device);
        service.authorize(device,FOLDER,1);
        service.revoke(device);
        assertThat(devices.revokedSourcesWithAssets(20)).containsExactly(old);
    }

    @Test void authorizeCreatesActiveSource() {
        var result = service.authorize(device, FOLDER, 3);
        assertThat(result.adopted()).isFalse();
        assertThat(result.status()).isEqualTo(SourceStatus.ACTIVE);
        var row = devices.activeSource(device.deviceId()).orElseThrow();
        assertThat(row.id()).isEqualTo(result.sourceId());
        assertThat(row.folderPath()).isEqualTo(FOLDER);
        assertThat(row.fileCountHint()).isEqualTo(3);
        assertThat(row.userId()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT activeKey FROM asset_source WHERE id=?", Long.class, row.id()))
                .isEqualTo(device.deviceId());
    }

    @Test void sameFolderIsAdopted() {
        var original = service.authorize(device, FOLDER, 3);
        service.changeStatus(device, "PAUSED");
        var result = service.authorize(device, "d:\\shots\\", 4);
        assertThat(result.adopted()).isTrue();
        assertThat(result.sourceId()).isEqualTo(original.sourceId());
        assertThat(result.status()).isEqualTo(SourceStatus.PAUSED);
        assertThat(devices.activeSource(device.deviceId()).orElseThrow().folderPath()).isEqualTo(FOLDER);
    }

    @Test void differentFolderConflicts() {
        service.authorize(device, FOLDER, 3);
        rejects(() -> service.authorize(device, "D:\\Other", 1), 409, "SOURCE_EXISTS");
    }

    @Test void pauseResumeAndUnavailable() {
        service.authorize(device, FOLDER, 3);
        for (String value : new String[]{"PAUSED","UNAVAILABLE","ACTIVE","UNAVAILABLE","PAUSED","ACTIVE"}) {
            service.changeStatus(device, value);
            assertThat(devices.activeSource(device.deviceId()).orElseThrow().status().name()).isEqualTo(value);
        }
    }

    @Test void revokeFreesTheSlot() {
        var original = service.authorize(device, FOLDER, 1);
        service.revoke(device);
        assertThat(devices.activeSource(device.deviceId())).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM asset_source WHERE id=? AND activeKey IS NULL
                AND revokedAt IS NOT NULL AND status='REVOKED'
                """, Integer.class, original.sourceId())).isEqualTo(1);
        assertThat(service.authorize(device, "D:\\Other", 2).sourceId()).isNotEqualTo(original.sourceId());
    }

    @Test void patchWithoutSourceIs404() {
        rejects(() -> service.changeStatus(device, "ACTIVE"), 404, "NO_SOURCE");
    }

    @Test void folderPathTooLongIsRejected() {
        rejects(() -> service.authorize(device, "x".repeat(513), 0), 400, "BAD_SOURCE");
    }

    @Test void invalidAuthorizationsAndPatchRevokeAreRejected() {
        rejects(() -> service.authorize(device, " ", 1), 400, "BAD_SOURCE");
        rejects(() -> service.authorize(device, FOLDER, -1), 400, "BAD_SOURCE");
        service.authorize(device, FOLDER, 0);
        rejects(() -> service.changeStatus(device, "REVOKED"), 400, "BAD_SOURCE");
        assertThat(devices.activeSource(device.deviceId())).isPresent();
    }

    @Test void cannotWriteOnBehalfOfAnotherOwner() {
        var other = new DeviceContext(device.deviceId(), 42, "other");
        rejects(() -> service.authorize(other, FOLDER, 1), 401, "DEVICE_UNAUTHORIZED");
        assertThat(devices.activeSource(device.deviceId())).isEmpty();
    }

    @Test void meShowsReadyCount() throws Exception {
        long id = service.authorize(device, FOLDER, 3).sourceId();
        for (int i = 1; i <= 4; i++) {
            jdbc.update("""
                    INSERT INTO asset(id,kind,origin,ownerUserId,sourceId,contentHash,capturedAt,status)
                    VALUES (?, 'IMAGE','DEVICE',7,?,?,CURRENT_TIMESTAMP,?)
                    """, i, i == 4 ? id + 1 : id, String.valueOf(i).repeat(64), i == 3 ? "PROCESSING" : "READY");
        }
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        mvc.perform(get("/device/me").header("Authorization", HEADER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.source.folderPath").value(FOLDER))
                .andExpect(jsonPath("$.data.source.readyCount").value(2))
                .andExpect(jsonPath("$.data.source.activeKey").doesNotHaveJsonPath());
        assertThat(service.list(7).get(device.deviceId()).readyCount()).isEqualTo(2);
        assertThat(service.list(8)).isEmpty();
    }

    @Test void httpLifecycleUsesOnlyTheAuthenticatedDevice() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String body = json.writeValueAsString(java.util.Map.of("folderPath", FOLDER, "fileCount", 0, "deviceId", 2));
        mvc.perform(put("/device/source").contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/device/source").header("Authorization", HEADER).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.adopted").value(false))
                .andExpect(jsonPath("$.data.sourceId").exists()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mvc.perform(patch("/device/source").header("Authorization", HEADER)
                .contentType("application/json").content("{\"status\":\"PAUSED\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/device/source").header("Authorization", HEADER)).andExpect(status().isNoContent());
        assertThat(devices.activeSource(device.deviceId())).isEmpty();
    }

    private void rejects(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DeviceApiException.class, ex -> {
            assertThat(ex.status().value()).isEqualTo(status);
            assertThat(ex.code()).isEqualTo(code);
        });
    }
}
