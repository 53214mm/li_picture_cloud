package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class KeepRepositoryIntegrationTest {
    static final Instant TIME = Instant.parse("2026-12-19T01:00:00Z");
    @Autowired KeepRepository repo;
    @Autowired AssetRepository assets;
    @Autowired JdbcTemplate jdbc;

    static Keep row(long id, long user, long asset) {
        return new Keep(id, user, asset, "private query", "private note", id + 100, TIME);
    }

    @Test void uniquePerUserAndAsset() {
        repo.insert(row(1, 7, 3));
        assertThatThrownBy(() -> repo.insert(row(2, 7, 3))).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void twoUsersIndependent() {
        repo.insert(row(1, 7, 3));
        repo.insert(row(2, 8, 3));
        assertThat(repo.find(7, 3)).contains(row(1, 7, 3));
        assertThat(repo.lock(8, 3)).contains(row(2, 8, 3));
        assertThat(repo.lockRev(1)).contains(101L);
        assertThat(repo.lockRev(9)).isEmpty();
    }

    @Test void findByIdsOnlyOwn() {
        repo.insert(row(1, 7, 3));
        repo.insert(row(2, 8, 3));
        assertThat(repo.findByIds(7, List.of(1L, 2L))).containsExactly(row(1, 7, 3));
        assertThat(repo.findByIds(7, List.of())).isEmpty();
        assertThat(repo.revs(List.of(1L, 2L, 3L))).containsExactlyInAnyOrderEntriesOf(Map.of(1L,101L,2L,102L));
        assertThat(repo.page(1, 1)).containsExactly(row(2, 8, 3));
    }

    @Test void updateWithStaleRevAffectsZeroRows() {
        repo.insert(row(1, 7, 3));
        assertThat(repo.update(1, 100, "q", null, TIME, 102)).isZero();
        assertThat(repo.update(1, 101, "q", null, TIME, 99)).isOne();
        assertThat(repo.delete(1, 101)).isZero();
        assertThat(repo.find(7, 3)).contains(new Keep(1, 7, 3, "q", null, 99, TIME));
        assertThat(repo.delete(1, 99)).isOne();
    }

    @Test void deleteByAssetsCoversAllUsersAndReturnsRows() {
        repo.insert(row(1, 7, 1));
        repo.insert(row(2, 8, 1));
        repo.insert(row(3, 8, 501));
        repo.insert(row(4, 8, 502));
        assertThat(repo.deleteByAssets(List.of())).isEmpty();
        assertThat(repo.deleteByAssets(LongStream.rangeClosed(1,501).boxed().toList()))
                .containsExactlyInAnyOrder(new KeepRow(1,101), new KeepRow(2,102), new KeepRow(3,103));
        assertThat(repo.page(0, 10)).containsExactly(row(4, 8, 502));
    }

    @Test void note256EmojiFits() {
        var keep = new Keep(1, 7, 3, "q", "🌿".repeat(256), 100, TIME);
        repo.insert(keep);
        assertThat(repo.find(7, 3)).contains(keep);
    }

    @Test void toStringHidesText() {
        assertThat(row(1, 7, 3).toString()).doesNotContain("private", "query", "note");
    }

    @Test void onlyReadyImagesLockAndOnlyMissingAssetsAreOrphans() {
        KeepChangelogTest.seed(jdbc);
        repo.insert(row(1, 7, 93));
        repo.insert(row(2, 7, 94));
        assertThat(assets.lockReadyImage(93)).isTrue();
        assertThat(assets.lockReadyImage(91)).isFalse();
        assertThat(assets.lockReadyImage(92)).isFalse();
        assertThat(assets.lockReadyImage(94)).isFalse();
        jdbc.update("update asset set status='DELETING' where id=93");
        assertThat(assets.lockReadyImage(93)).isFalse();
        assertThat(repo.withoutAsset(5)).containsExactly(row(2, 7, 94));
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void locksRequireCallerTransaction() {
        assertThatThrownBy(() -> repo.lockRev(1)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> repo.lock(1,2)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> assets.lockReadyImage(1)).isInstanceOf(IllegalTransactionStateException.class);
    }
}
