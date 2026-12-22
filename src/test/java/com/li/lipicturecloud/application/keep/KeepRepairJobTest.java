package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.application.recall.RecallEmbedder;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.infrastructure.persistence.keep.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.boot.test.system.*;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class KeepRepairJobTest extends KeepImageFixture {
    final KeepIndex pg = spy(new InMemoryKeepIndex());
    final List<String> sent = new ArrayList<>();
    final float[] vector = {1,0};
    final Clock fixed = Clock.fixed(Instant.parse("2026-12-21T19:00:00Z"),ZoneOffset.UTC);
    RecallEmbedder embed = input -> {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        sent.addAll(input);
        return List.of(vector);
    };
    KeepRepository selections;
    JdbcKeepRepairStore store;

    @BeforeEach void initRepair() {
        selections = rows;
        store = new JdbcKeepRepairStore(db);
        // Each test simulates a clean installation in the same class-private H2.
        db.update("DELETE FROM asset_keep");
        db.update("DELETE FROM keep_repair_cursor");
        db.update("DELETE FROM keep_op");
        db.update("DELETE FROM keep_quota_day");
        db.update("DELETE FROM keep_cleanup");
    }

    boolean run(int limit, Duration age) {
        try (var job = new KeepRepairJob(selections, queue, store, pg, embed, manager, fixed, limit, age)) {
            return job.runOnce();
        }
    }
    boolean run() { return run(50, Duration.ZERO); }
    KeepRow key(Keep k) { return new KeepRow(k.id(),k.rev()); }
    void index(KeepRow row) {
        pg.add(row.keepId(),row.rev(),owner,Set.of("test"),vector);
    }
    boolean exists(KeepRow row) { return pg.existing(List.of(row)).contains(row); }
    long cursor(String name) {
        return db.queryForObject("SELECT keepId FROM keep_repair_cursor WHERE name=?",Long.class,name);
    }

    @Test void removesRolledBackRow() {
        tx.executeWithoutResult(s -> {
            index(key(save(owner,cloud().id())));
            s.setRollbackOnly();
        });
        assertThat(run()).isTrue();
        verify(pg).remove(anyLong(),anyLong());
        assertThat(pg.pageOlderThan(null,500,Duration.ZERO)).isEmpty();
    }

    @Test void keepsCurrentRow() {
        var live = key(save(owner,cloud().id()));
        index(live);
        index(new KeepRow(live.keepId(),live.rev()+1));
        run();
        assertThat(pg.pageOlderThan(null,500,Duration.ZERO)).containsExactly(live);
        assertThat(sent).isEmpty();
    }

    @Test void skipsYoungRows() {
        var key = new KeepRow(2,3);
        index(key);
        run(50, Duration.ofMinutes(10));
        assertThat(exists(key)).isTrue();
        verify(pg,never()).remove(anyLong(),anyLong());
    }

    @Test void rebuildsMissingWithSameRev() {
        var k = save(owner,cloud().id());
        run();
        unchanged(List.of(k));
        assertThat(sent).containsExactly("original\npurpose");
        assertThat(exists(key(k))).isTrue();
        run();
        assertThat(sent).hasSize(1);
    }

    @ParameterizedTest @ValueSource(strings={"edit","cancel","rekeep","revoke","device","deleted","deleting","owner","asset"})
    void checksImmediatelyBeforeEmbedding(String race) {
        var l = local();
        var k = save(owner,l.id());
        doAnswer(call -> {
            switch (race) {
                case "edit" -> rows.update(k.id(),k.rev(),k.queryText(),"changed",k.keptAt(),k.rev()+1);
                case "cancel" -> rows.delete(k.id(),k.rev());
                case "rekeep" -> { rows.delete(k.id(),k.rev()); save(owner,l.id()); }
                case "revoke" -> db.update("UPDATE asset_source SET status='REVOKED' WHERE id=?", l.source());
                case "device" -> db.update("UPDATE device SET status='REVOKED' WHERE id=?",l.device().deviceId());
                case "deleted" -> db.update("DELETE FROM asset WHERE id=?",l.id());
                case "deleting" -> db.update("UPDATE asset SET status='DELETING' WHERE id=?",l.id());
                case "owner" -> db.update("UPDATE asset_keep SET userId=? WHERE id=?",member,k.id());
                case "asset" -> db.update("UPDATE asset_keep SET assetId=? WHERE id=?",cloud().id(),k.id());
            }
            return Set.of();
        }).when(pg).existing(anyCollection());
        run();
        assertThat(sent).isEmpty();
        verify(pg,never()).add(anyLong(),anyLong(),anyLong(),any(),any());
    }

    @Test void readsFreshTextForEachRow() {
        save(owner,cloud().id());
        var second = save(owner,cloud().id());
        embed = input -> {
            sent.addAll(input);
            rows.delete(second.id(),second.rev());
            return List.of(vector);
        };
        run();
        assertThat(sent).hasSize(1);
        assertThat(exists(key(second))).isFalse();
    }

    @ParameterizedTest @ValueSource(strings={"edit","cancel","replace","remove","revoke","lostDevice"})
    void neverResurrectsDeletedOrReplaced(String race) {
        var l = local();
        var c = cloud();
        var k = save(owner,race.equals("replace") ? c.id() : l.id());
        embed = input -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            sent.addAll(input);
            switch (race) {
                case "edit" -> rows.update(k.id(),k.rev(),"new",null,k.keptAt(),k.rev()+1);
                case "cancel" -> rows.delete(k.id(),k.rev());
                case "replace" -> assets.resetCloudIfPresent(c.picture(),space,owner,clock.instant(),5,6);
                case "remove" -> db.update("UPDATE asset SET status='DELETING' WHERE id=?",l.id());
                case "revoke" -> db.update("UPDATE asset_source SET status='REVOKED' WHERE id=?",l.source());
                case "lostDevice" -> db.update("UPDATE device SET status='REVOKED' WHERE id=?",l.device().deviceId());
            }
            return List.of(vector);
        };
        run();
        assertThat(sent).hasSize(1);
        assertThat(exists(key(k))).isFalse();
        verify(pg,never()).add(anyLong(),anyLong(),anyLong(),any(),any());
    }

    @Test void rebuildsPausedAndLeftSpace() {
        var paused = local();
        var away = local();
        db.update("UPDATE asset_source SET status='PAUSED' WHERE id=?",paused.source());
        db.update("UPDATE asset_source SET status='UNAVAILABLE' WHERE id=?",away.source());
        inSpace = false;
        var expected = List.of(key(save(owner,paused.id())),key(save(owner,away.id())),key(save(member,cloud().id())));
        run();
        assertThat(pg.existing(expected)).containsExactlyInAnyOrderElementsOf(expected);
    }

    List<Keep> many(int count) {
        long a = cloud().id();
        return LongStream.rangeClosed(1,count).mapToObj(u -> save(u,a)).toList();
    }
    @Test void rebuildLimitAndZero() {
        var batch = many(51);
        run(0,Duration.ZERO);
        assertThat(sent).isEmpty();
        assertThat(run(100,Duration.ZERO)).isFalse();
        assertThat(sent).hasSize(50);
        assertThat(cursor("MISSING")).isEqualTo(batch.get(49).id());
        assertThat(run()).isTrue();
        assertThat(sent).hasSize(51);
        assertThat(cursor("MISSING")).isZero();
    }
    @Test void rebuildCursorStopsAtLastDone() {
        var batch = many(5);
        index(key(batch.getFirst()));
        embed = input -> { sent.addAll(input); throw new IllegalStateException("private text"); };
        assertThat(run(2,Duration.ZERO)).isFalse();
        assertThat(cursor("MISSING")).isEqualTo(batch.get(2).id());
        assertThat(sent).hasSize(2);
        assertThat(run(2,Duration.ZERO)).isTrue();
        assertThat(sent).hasSize(4);
        assertThat(cursor("MISSING")).isZero();
    }

    @Test void removesKeepWithoutAsset() {
        var orphan = save(owner,77L);
        var live = save(owner,cloud().id());
        run();
        cleared(List.of(orphan));
        unchanged(List.of(live));
        assertThat(sent).hasSize(1);
    }

    @Test void reachesRow10001AndCursorSurvivesRestart() {
        // Simulate 20 full pages of valid rows. Only the final stale key requires a lock and removal.
        selections = mock(KeepRepository.class);
        when(selections.revs(anyCollection())).thenAnswer(i -> {
            var valid = new HashMap<Long,Long>();
            for (long id : i.<Collection<Long>>getArgument(0)) if (id <= 10000) valid.put(id,1L);
            return valid;
        });
        doAnswer(i -> {
            KeepRow after = i.getArgument(0);
            long first = after == null ? 1 : after.keepId()+1;
            return LongStream.range(first,Math.min(first+500,10002)).mapToObj(id -> new KeepRow(id,1)).toList();
        }).when(pg).pageOlderThan(any(),eq(500),eq(Duration.ZERO));
        index(new KeepRow(10001,1));
        assertThat(run()).isFalse();
        assertThat(cursor("STALE")).isEqualTo(10000);
        verify(selections,times(1)).page(0,500);
        store = new JdbcKeepRepairStore(db);
        assertThat(run()).isTrue();
        assertThat(cursor("STALE")).isZero();
        assertThat(cursor("MISSING")).isZero();
        verify(pg).remove(10001,1);
        verify(selections,times(1)).page(0,500);
        run();
        verify(selections,times(2)).page(0,500);
    }

    @Test void cursorAdvancesOnlyAfterPage() {
        for (int i=1; i<=503; i++) index(new KeepRow(i,1));
        doThrow(new IllegalStateException()).doCallRealMethod().when(pg).remove(502,1);
        assertThat(run()).isFalse();
        assertThat(cursor("STALE")).isEqualTo(500);
        assertThat(exists(new KeepRow(503,1))).isTrue();
        assertThat(run()).isTrue();
        assertThat(cursor("STALE")).isZero();
        assertThat(exists(new KeepRow(502,1))).isFalse();
    }

    @Test void missingWriteOutageStopsWithoutSkipping() {
        var batch = many(4);
        assertThat(run(2,Duration.ZERO)).isFalse();
        var k = batch.get(2);
        doThrow(new CannotAcquireLockException("pg")).doCallRealMethod()
                .when(pg).add(eq(k.id()),eq(k.rev()),anyLong(),any(),any());
        assertThat(run()).isFalse();
        assertThat(cursor("MISSING")).isEqualTo(batch.get(1).id());
        assertThat(sent).hasSize(3);
        assertThat(run()).isTrue();
        assertThat(pg.existing(batch.stream().map(this::key).toList())).hasSize(4);
    }

    @Test void lockedRowSkippedNotBlocking() {
        selections = mock(KeepRepository.class);
        when(selections.lockRev(1)).thenThrow(new CannotAcquireLockException("mysql"));
        index(new KeepRow(1,1));
        index(new KeepRow(2,1));
        assertThat(run()).isTrue();
        assertThat(exists(new KeepRow(1,1))).isTrue();
        assertThat(exists(new KeepRow(2,1))).isFalse();
    }

    @Test void expiredOpsDeleted() {
        LocalDate today = LocalDate.of(2026,12,22);
        for (int days : List.of(2,4,7,8)) {
            var at = Timestamp.from(fixed.instant().minus(Duration.ofDays(days)));
            db.update("INSERT INTO keep_op(id,userId,quotaDay,status,expiresAt,createTime) VALUES(?,?,?,'DONE',?,?)",
                    days,owner,today.minusDays(days),at,at);
            db.update("INSERT INTO keep_quota_day(userId,quotaDay) VALUES(?,?)",owner,today.minusDays(days));
        }
        run();
        assertThat(db.queryForList("SELECT id FROM keep_op",Long.class)).containsExactly(2L);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM keep_quota_day",Integer.class)).isEqualTo(3);
    }

    @Test void nextRunIs0440Shanghai() {
        assertThat(KeepRepairJob.nextRun(fixed.instant(),true)).isEqualTo(Instant.parse("2026-12-21T20:40:00Z"));
        assertThat(KeepRepairJob.nextRun(Instant.parse("2026-12-21T20:40:00Z"),true))
                .isEqualTo(Instant.parse("2026-12-22T20:40:00Z"));
        assertThat(KeepRepairJob.nextRun(fixed.instant(),false)).isEqualTo(fixed.instant().plusSeconds(600));
    }
    @Test void logsOnlyCounts(CapturedOutput output) {
        save(owner,cloud().id());
        embed = in -> { throw new IllegalStateException("do-not-print"); };
        run();
        assertThat(output.getAll()).contains("keep_repair removed=0 rebuilt=0 orphan=0 deferred=1 wrapped=1")
                .doesNotContain("do-not-print","original\npurpose");
    }
}
