package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import com.li.lipicturecloud.model.vo.UserVO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static com.li.lipicturecloud.constant.UserConstant.SESSION_USER_KEY;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// No ambient test transaction: revocation must be visible on a separate connection before purge.
@SpringBootTest(properties = {"app.device.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:device_lifecycle;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"})
@ActiveProfiles("test")
class DeviceLifecycleIntegrationTest {
    @TestConfiguration
    static class IndexConfig {
        @Bean InMemoryRecallIndex memoryIndex() { return spy(new InMemoryRecallIndex()); }
    }

    @MockitoBean UnderstandingModel model;
    @MockitoBean RecallEmbedder embedder;
    @MockitoBean RecallQuota quota;
    @Autowired InMemoryRecallIndex index;
    @Autowired DeviceRepository devices;
    @Autowired AssetRepository assets;
    @Autowired DeviceSourceService sources;
    @Autowired DeviceAssetIngestService ingest;
    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;
    DeviceContext device;
    long source;
    String header;
    final long owner = com.baomidou.mybatisplus.core.toolkit.IdWorker.getId();
    static final Understanding TEXT = new Understanding("", "editor", "blue", "test", List.of("one"));
    static final List<float[]> VECTORS = List.of(new float[]{1}, new float[]{2});

    @BeforeEach void setup() {
        reset(index);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String fixture = UUID.randomUUID().toString();
        header = "Device " + fixture;
        var saved = devices.insert(owner, "test", DeviceTokens.sha256Hex(fixture));
        device = new DeviceContext(saved.id(), owner, "test");
        source = sources.authorize(device, "D:/Shots", 3).sourceId();
        when(quota.forCurrentDay()).thenReturn(quota);
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND, owner)).thenReturn(true);
        when(model.understandBrief(any())).thenReturn(new UnderstandingModel.Result(TEXT,"flash","brief",10,20));
        when(embedder.embedAll(anyList())).thenReturn(VECTORS);
    }

    private long upload(int n) {
        return ingest.ingest(device,new DeviceAssetUpload("%064x".formatted(n), "test.png",
                Instant.now(),80,60,"text",new byte[]{-1,-40,0})).assetId();
    }

    private UserVO user(long id) {
        var u = new UserVO();
        u.setId(id);
        return u;
    }

    private List<Long> indexed() {
        return index.search(new RecallScope(owner,List.of()), new float[]{1}, Set.of("one"), 20)
                .stream().map(RecallHit::assetId).toList();
    }

    private void removeSource() throws Exception {
        mvc.perform(delete("/device/source").header("Authorization",header))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    @Test void cloudAssetIs404() throws Exception {
        long cloud = assets.upsertCloudPending(owner, 10, owner, Instant.now(), 80, 60).assetId();
        mvc.perform(delete("/device/assets/{id}",cloud).header("Authorization",header))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("NOT_FOUND"));
        assertThat(assets.findById(cloud)).isPresent();
    }

    @Test void removeSourcePurgesAllAssetsAndIndex() throws Exception {
        var ids = List.of(upload(1), upload(2), upload(3));
        long cloud = assets.upsertCloudPending(owner, 10, owner, Instant.now(), 80, 60).assetId();
        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(ids);
        removeSource();
        removeSource();
        assertThat(assets.findByIds(ids)).isEmpty();
        for (long id : ids) assertThat(assets.findSegment(id,1)).isEmpty();
        assertThat(indexed()).isEmpty();
        assertThat(assets.findById(cloud)).isPresent();
        assertThat(devices.findById(device.deviceId()).orElseThrow().status()).isEqualTo(DeviceStatus.ACTIVE);
    }

    @Test void removeDeviceFromWebPurgesAndRevokesToken() throws Exception {
        long id = upload(1);
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/devices/{id}", device.deviceId()).sessionAttr(SESSION_USER_KEY,user(owner)))
                    .andExpect(status().isNoContent()).andExpect(content().string(""));
        }
        mvc.perform(get("/device/me").header("Authorization",header))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").value("DEVICE_REVOKED"));
        assertThat(assets.findById(id)).isEmpty();
        assertThat(indexed()).isEmpty();
    }

    @Test void otherAccountCannotRemoveDevice() throws Exception {
        long id = upload(1);
        mvc.perform(delete("/devices/{id}", device.deviceId()).header("Authorization",header))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/devices/{id}", device.deviceId()).sessionAttr(SESSION_USER_KEY,user(owner+1)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("NOT_FOUND"));
        assertThat(devices.activeSource(device.deviceId())).isPresent();
        assertThat(assets.findById(id)).isPresent();
        assertThat(indexed()).containsExactly(id);
    }

    @Test void lateUploadAfterRevokeIsRejected() throws Exception {
        long first = upload(1);
        var embedding = new CountDownLatch(1);
        var releaseUpload = new CountDownLatch(1);
        var purging = new CountDownLatch(1);
        var releasePurge = new CountDownLatch(1);
        when(embedder.embedAll(anyList())).thenAnswer(call -> {
            embedding.countDown();
            assertThat(releaseUpload.await(20,TimeUnit.SECONDS)).isTrue();
            return VECTORS;
        });
        doAnswer(call -> {
            purging.countDown();
            assertThat(releasePurge.await(20,TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).doCallRealMethod().when(index).removeSegments(anyCollection());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var late = pool.submit(() -> catchThrowableOfType(DeviceApiException.class, () -> upload(2)));
            try {
                assertThat(embedding.await(10,TimeUnit.SECONDS)).isTrue();
                var purge = pool.submit(() -> { removeSource(); return null; });
                assertThat(purging.await(10,TimeUnit.SECONDS)).isTrue();
                assertThat(devices.activeSource(device.deviceId())).isEmpty();
                releaseUpload.countDown();
                assertThat(late.get(10,TimeUnit.SECONDS).status().value()).isEqualTo(409);
                assertThat(assets.findDeviceAsset(source,"%064x".formatted(2))).isEmpty();
                assertThat(indexed()).containsExactly(first);
                releasePurge.countDown();
                purge.get(10,TimeUnit.SECONDS);
            } finally {
                releasePurge.countDown();
                releaseUpload.countDown();
            }
        }
        assertThat(assets.deviceAssetRefsOfSource(source,10)).isEmpty();
        assertThat(indexed()).isEmpty();
    }

    @Test void lateIndexWriteAfterPurgeIsCompensated() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            writing.countDown();
            assertThat(release.await(20,TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).when(index).upsert(anyList());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var late = pool.submit(() -> catchThrowableOfType(DeviceApiException.class, () -> upload(1)));
            try {
                assertThat(writing.await(10,TimeUnit.SECONDS)).isTrue();
                assertThat(assets.deviceAssetRefsOfSource(source,10)).hasSize(1);
                removeSource();
                assertThat(assets.deviceAssetRefsOfSource(source,10)).isEmpty();
            } finally {
                release.countDown();
            }
            assertThat(late.get(10,TimeUnit.SECONDS).status().value()).isEqualTo(409);
        }
        assertThat(assets.deviceAssetRefsOfSource(source,10)).isEmpty();
        assertThat(indexed()).isEmpty();
    }

    @Test void purgeFailureStillReturns204AndSourceIsRevoked() throws Exception {
        for (int i=0; i<201; i++) {
            assets.createDeviceProcessing(owner,source,"%064x".formatted(i),"image.png",Instant.now(),
                    80,60,TEXT,"flash","brief");
        }
        doCallRealMethod().doThrow(new IllegalStateException("second batch")).when(index).removeSegments(anyCollection());
        removeSource();
        assertThat(jdbc.queryForObject("SELECT status FROM asset_source WHERE id=?",String.class,source))
                .isEqualTo("REVOKED");
        assertThat(assets.deviceAssetRefsOfSource(source,200)).hasSize(1);
        verify(index).removeSegments(argThat(ids -> ids.size() == 200));
        verify(index).removeSegments(argThat(ids -> ids.size() == 1));
    }
}
