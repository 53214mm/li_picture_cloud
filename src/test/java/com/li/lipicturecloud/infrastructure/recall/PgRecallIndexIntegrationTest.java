package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetOrigin;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@EnabledIfSystemProperty(named = "pgvector.integration.enabled", matches = "true")
class PgRecallIndexIntegrationTest {
    private static final HikariDataSource pool = new HikariDataSource();
    private static final RecallScope SCOPE = new RecallScope(-7, List.of(-1L));
    private Connection transaction;
    private PgRecallIndex pg;
    private final InMemoryRecallIndex reference = new InMemoryRecallIndex();

    @BeforeAll static void migrate() {
        pool.setJdbcUrl(System.getProperty("pgvector.test.url", "jdbc:postgresql://localhost:5433/picture"));
        pool.setUsername(System.getProperty("pgvector.test.username", "postgres"));
        pool.setPassword(System.getProperty("pgvector.test.password", System.getenv("PGVECTOR_PASSWORD")));
        PgRecallSchema.migrate(pool);
    }

    @BeforeEach void begin() throws Exception {
        transaction = pool.getConnection();
        transaction.setAutoCommit(false);
        pg = new PgRecallIndex(new JdbcTemplate(new SingleConnectionDataSource(transaction, true)));
    }

    @AfterEach void rollback() throws Exception {
        if (transaction != null) {
            try { transaction.rollback(); } finally { transaction.close(); }
        }
    }
    @AfterAll static void close() { pool.close(); }

    private float[] vector(Random random) {
        float[] out = new float[1024];
        for (int i = 0; i < out.length; i++) out[i] = random.nextFloat() - 0.5f;
        return out;
    }

    private IndexedSegment segment(int i, Random random) {
        boolean device = i % 2 == 0;
        return new IndexedSegment(-1000L-i, -300, device ? AssetOrigin.DEVICE : AssetOrigin.CLOUD,
                device ? Long.valueOf(i % 4 == 0 ? -7 : -8) : null,
                device ? null : Long.valueOf(i % 4 == 1 ? -1 : -2),
                Instant.EPOCH, Set.of("图", "词"+i%3), vector(random), vector(random));
    }

    @Test void ranksLikeJavaReferenceForFiveQueries() {
        Random random = new Random(19422);
        List<IndexedSegment> input = new ArrayList<>();
        for (int i=0; i<50; i++) input.add(segment(i, random));
        pg.upsert(input);
        reference.upsert(input);
        for (int i=0; i<5; i++) {
            float[] q = vector(random);
            Set<String> terms = Set.of("词"+i%3);
            var expected = reference.search(SCOPE, q, terms, 20);
            var actual = pg.search(SCOPE, q, terms, 20);
            assertThat(actual).extracting(RecallHit::segmentId).containsExactlyElementsOf(
                    expected.stream().map(RecallHit::segmentId).toList());
            for (int j=0; j<actual.size(); j++) {
                assertThat(actual.get(j).score()).isCloseTo(expected.get(j).score(), within(1e-5));
            }
        }
    }

    @Test void emptyCloudScopeOnlySeesOwnDevice() {
        Random r = new Random(7);
        pg.upsert(List.of(segment(0,r),segment(1,r),segment(2,r)));
        assertThat(pg.search(new RecallScope(-8,List.of()), vector(r), Set.of(), 10))
                .extracting(RecallHit::segmentId).containsExactly(-1002L);
    }

    @Test void upsertReplacesVectorsAndTerms() {
        Random r = new Random(7);
        pg.upsert(List.of(segment(0,r)));
        var replacement = segment(0,r);
        pg.upsert(List.of(replacement));
        var hits = pg.search(SCOPE,replacement.descVector(),Set.of(),10);
        assertThat(hits).hasSize(1);
        assertThat(hits.getFirst().descSimilarity()).isCloseTo(1,within(1e-5));
    }

    @Test void removeByAssetDropsAllVersions() {
        Random r = new Random(7);
        pg.upsert(List.of(segment(0,r),segment(1,r)));
        pg.removeByAsset(-300);
        assertThat(pg.search(SCOPE, vector(r), Set.of(),10)).isEmpty();
    }

    @Test void removingOldSegmentDoesNotDeleteReplacement() {
        Random r = new Random(7);
        pg.upsert(List.of(segment(0,r),segment(1,r)));
        pg.removeSegments(List.of(-1000L));
        assertThat(pg.search(SCOPE, vector(r), Set.of(),10)).extracting(RecallHit::segmentId).containsExactly(-1001L);
    }

    @Test void migrationIsRepeatable() {
        PgRecallSchema.migrate(pool);
    }

    @Test void fiveSegmentsPerAssetLeaveRoomForOtherAssets() {
        var vector=vector(new Random(71));
        for(int i=0;i<8;i++) pg.upsert(List.of(new IndexedSegment(-6001-i,-601,AssetOrigin.CLOUD,null,-1L,Instant.EPOCH,Set.of("命中"),vector,vector)));
        pg.upsert(List.of(new IndexedSegment(-7001,-701,AssetOrigin.CLOUD,null,-1L,Instant.EPOCH,Set.of(),vector,vector)));
        var hits=pg.search(SCOPE,vector,Set.of("命中"),1000);
        assertThat(hits.stream().filter(h->h.assetId()==-601)).hasSize(5);
        assertThat(hits).extracting(RecallHit::assetId).contains(-701L);
    }

    @Test void supplementaryCountOnlyIncludesRequestedAssetsAndQualifyingTerms() {
        Random r=new Random(17);
        var input=List.of(segment(0,r),segment(1,r),segment(2,r));
        pg.upsert(input);
        reference.upsert(input);
        var words=Set.of("图","词1");
        var vector=vector(r);
        var result=pg.documentPageScores(SCOPE,vector,words,Set.of(-300L));
        assertThat(result).extracting(RecallHit::segmentId).contains(-1001L);
        assertThat(pg.documentPageScores(SCOPE,vector,words,Set.of(-301L))).isEmpty();
        assertThat(pg.documentPageScores(new RecallScope(0,List.of()),vector,words,Set.of(-300L))).isEmpty();
    }
}
