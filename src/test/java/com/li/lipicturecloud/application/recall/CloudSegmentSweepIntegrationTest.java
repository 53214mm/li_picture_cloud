package com.li.lipicturecloud.application.recall;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
import com.li.lipicturecloud.infrastructure.recall.PgCloudSegments;
import com.li.lipicturecloud.infrastructure.recall.PgRecallIndex;
import com.li.lipicturecloud.infrastructure.recall.PgRecallSchema;
import com.li.lipicturecloud.manager.CosManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Two disposable loopback databases. No model, image store or shared database is used. */
@EnabledIfEnvironmentVariable(named = "KEEP_IT_SWEEP_MYSQL_URL", matches = ".+")
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
        "spring.liquibase.change-log=classpath:/keep/master.xml",
        "spring.datasource.hikari.maximum-pool-size=3"})
@ActiveProfiles("test")
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CloudSegmentSweepIntegrationTest {
    static DataSource pool;
    static JdbcTemplate vectors;
    static PgRecallIndex index;
    static final Understanding CONTENT = new Understanding("", "", "", "fixture", List.of());
    static final float[] VECTOR = new float[1024];
    @Autowired AssetRepository assets;
    @Autowired RecallAssets off;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean CosManager storage;
    final long picture = IdWorker.getId();

    static String setting(String key) {
        return Objects.requireNonNull(System.getenv("KEEP_IT_SWEEP_" + key), key);
    }

    static String isolated(String name, String driver) {
        String url = setting(name + "_URL");
        if (!url.matches("jdbc:" + driver + "://127[.]0[.]0[.]1:[0-9]{4,5}/[a-z0-9_]+_keep_it")
                || url.contains(":3306/") || url.contains(":5433/"))
            throw new IllegalArgumentException("Expected an isolated loopback _keep_it database");
        return url;
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String url = isolated("MYSQL", "mysql");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> setting("MYSQL_USER"));
        properties.add("spring.datasource.password", () -> setting("MYSQL_PASSWORD"));
    }

    @BeforeAll static void preparePg() {
        VECTOR[0] = 1;
        pool = new DriverManagerDataSource(isolated("PG", "postgresql"), setting("PG_USER"), setting("PG_PASSWORD"));
        PgRecallSchema.migrate(pool);
        vectors = new JdbcTemplate(pool);
        index = new PgRecallIndex(vectors);
    }

    void sweep() {
        try (var job = new CloudSegmentSweeper(new PgCloudSegments(pool), assets, index)) {
            assertThat(job.runOnce()).isTrue();
        }
    }

    void expect(long segment, int count) {
        assertThat(vectors.queryForObject("SELECT COUNT(*) FROM recall_segment_index WHERE segment_id=?",
                Integer.class, segment)).isEqualTo(count);
    }

    long image() { return assets.upsertCloudPending(picture, 4, 7, Instant.now(), 20, 10).assetId(); }

    void claim(long asset) {
        Instant now = Instant.now().plusSeconds(10);
        assertThat(assets.claim(asset, "work", now, now.plusSeconds(90))).isTrue();
    }

    void put(long asset, long segment, AssetOrigin origin) {
        index.upsert(List.of(new IndexedSegment(segment, asset, origin,
                origin == AssetOrigin.DEVICE ? 7L : null, origin == AssetOrigin.CLOUD ? 4L : null,
                Instant.EPOCH, Set.of("fixture"), VECTOR, VECTOR)));
    }

    long publish(long asset, boolean ready) {
        claim(asset);
        long segment = assets.replaceSegmentIfClaimed(asset, "work", CONTENT, "stub", "v").orElseThrow().segmentId();
        put(asset, segment, AssetOrigin.CLOUD);
        if (ready) assertThat(assets.markReady(asset, "work")).isTrue();
        return segment;
    }

    void replace(RecallAssets hooks) {
        new TransactionTemplate(manager).executeWithoutResult(status ->
                hooks.pictureStored(picture, 4L, 7, Instant.now(), 30, 40, true));
    }

    @Test @Order(1) void emptyMySqlDoesNotWipePg() {
        var keys = LongStream.rangeClosed(1, 21).boxed().toList();
        assertThat(assets.existingSegmentIds(keys)).isEmpty();
        keys.forEach(key -> put(key, key, AssetOrigin.CLOUD));
        sweep();
        assertThat(new PgCloudSegments(pool).page(0, 500)).containsExactlyElementsOf(keys);
        long live = publish(image(), true);
        sweep();
        assertThat(new PgCloudSegments(pool).page(0, 500)).containsExactly(live);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void restartAfterReplacementWhileOff(boolean cleanFirst) {
        long asset = image();
        long old = publish(asset, true);
        replace(off);
        expect(old, 1);
        assertThat(assets.existingSegmentIds(List.of(old))).isEmpty();
        if (cleanFirst) {
            sweep();
            expect(old, 0);
        }
        long latest = publish(asset, true);
        sweep();
        expect(old, 0);
        expect(latest, 1);
    }

    @Test void twoReplacementsLeaveOnlyTheLastSegment() {
        long asset = image();
        long first = publish(asset, true);
        replace(off);
        long second = publish(asset, true);
        replace(off);
        long latest = publish(asset, true);
        expect(first, 1);
        expect(second, 1);
        sweep();
        expect(first, 0);
        expect(second, 0);
        expect(latest, 1);
    }

    RecallIndex failingDelete(long old) {
        var unavailable = spy(index);
        doThrow(new IllegalStateException()).when(unavailable).removeSegments(List.of(old));
        return unavailable;
    }

    @Test void postCommitCleanupFailureWhileOn() {
        long asset = image();
        long old = publish(asset, true);
        var failure = failingDelete(old);
        replace(new DefaultRecallAssets(assets, failure, mock(RecallWorker.class), Clock.systemUTC()));
        verify(failure).removeSegments(List.of(old));
        expect(old, 1);
        long latest = publish(asset, true);
        sweep();
        expect(old, 0);
        expect(latest, 1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void reprocessingWithFailedPgDelete(boolean pdf) {
        long asset = pdf ? assets.createDocumentPending(IdWorker.getId(), 4, 7, "sample.pdf", Instant.now()) : image();
        long old = publish(asset, false);
        assertThat(assets.markRetry(asset, "work", "INDEX_ERROR", Instant.now())).isTrue();
        claim(asset);
        var failure = failingDelete(old);
        var quota = mock(RecallQuota.class);
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND, 7)).thenReturn(true);
        var usage = mock(ModelUsageService.class);
        UnderstandingModel model = bytes -> new UnderstandingModel.Result(CONTENT, "stub", "v", 1, 1);
        RecallEmbedder embed = texts -> Collections.nCopies(texts.size(), VECTOR);
        if (pdf) {
            DocumentPages pages = (a, sink) -> sink.accept(new PdfPageReader.Page(1, "page", null));
            new DocumentUnderstandingService(assets, pages, model, embed, failure, quota, usage, Clock.systemUTC(),
                    "stub", duration -> {}).process(asset, "work");
        } else {
            new AssetUnderstandingService(assets, a -> new byte[]{1}, model, embed, failure, quota, usage,
                    Clock.systemUTC(), "stub").process(asset, "work");
        }
        verify(failure).removeSegments(List.of(old));
        assertThat(assets.findById(asset).orElseThrow().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(assets.existingSegmentIds(List.of(old))).isEmpty();
        expect(old, 1);
        sweep();
        expect(old, 0);
    }

    @Test void protectsInFlightSegmentUntilReplacementInvalidatesIt() {
        long asset = image();
        long staged = publish(asset, false);
        sweep();
        expect(staged, 1);
        replace(off);
        assertThat(assets.markReady(asset, "work")).isFalse();
        expect(staged, 1);
        sweep();
        expect(staged, 0);
    }

    @Test void pgWriteArrivingAfterReplacement() {
        long asset = image();
        claim(asset);
        long stale = assets.replaceSegmentIfClaimed(asset, "work", CONTENT, "stub", "v").orElseThrow().segmentId();
        replace(off);
        put(asset, stale, AssetOrigin.CLOUD);
        sweep();
        expect(stale, 0);
    }

    @Test void retainsCloudDocumentsAndEveryDeviceRow() {
        long current = publish(image(), true);
        long pdf = publish(assets.createDocumentPending(IdWorker.getId(), 4, 7, "sample.pdf", Instant.now()), true);
        long text = publish(assets.createTextDocumentPending(IdWorker.getId(), 4, 7, "sample.txt", Instant.now()), true);
        var local = assets.createDeviceProcessing(7, IdWorker.getId(), "1".repeat(64), "sample.png",
                Instant.now(), 40, 20, CONTENT, "stub", "v");
        put(local.assetId(), local.segmentId(), AssetOrigin.DEVICE);
        assertThat(assets.markDeviceReady(local.assetId())).isTrue();
        long orphan = IdWorker.getId();
        put(IdWorker.getId(), orphan, AssetOrigin.DEVICE);
        long stale = IdWorker.getId();
        put(IdWorker.getId(), stale, AssetOrigin.CLOUD);
        sweep();
        for (long id : List.of(current, pdf, text, local.segmentId(), orphan)) expect(id, 1);
        expect(stale, 0);
    }

    @Test void pgConnectionLossThenRecovery() throws Exception {
        long old = publish(image(), true);
        replace(off);
        var source = new DelegatingDataSource(pool);
        try (var job = new CloudSegmentSweeper(new PgCloudSegments(source), assets, index)) {
            try (var connection = pool.getConnection()) {
                source.setTargetDataSource(new SingleConnectionDataSource(connection, true));
            }
            assertThat(job.runOnce()).isFalse();
            expect(old, 1);
            source.setTargetDataSource(pool);
            assertThat(job.runOnce()).isTrue();
            expect(old, 0);
        }
    }
}
