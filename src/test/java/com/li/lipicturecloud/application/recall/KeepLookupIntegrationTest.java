package com.li.lipicturecloud.application.recall;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.config.KeepProperties;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.persistence.keep.InMemoryKeepIndex;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepLookupIntegrationTest extends KeepDatabaseFixture {
    @Autowired KeepRepository rows;
    @Autowired AssetRepository assets;
    @Autowired PlatformTransactionManager tx;
    @Autowired JdbcTemplate db;

    final long user = IdWorker.getId();
    final DesktopContext who = new DesktopContext(user, 72);
    final DesktopCaller caller = mock(DesktopCaller.class);
    final PictureMapper pictures = mock(PictureMapper.class);
    final DeviceSourceLookup.Detailed devices = mock(DeviceSourceLookup.Detailed.class);
    final KeepIndex pg = spy(new InMemoryKeepIndex());
    final KeepHits cache = spy(new LookupSearchFixture.Cache());
    final KeepOps ops = mock(KeepOps.class);
    final Clock clock = mock(Clock.class);
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-19T04:00:00Z"));
    final AtomicBoolean member = new AtomicBoolean(true);
    final float[] query = {1, 0};
    // .75 * .60 alone is below .55. Only the matching original query or note can raise it above threshold.
    final float[] lexical = {.6f, .8f};
    final Map<Long,Picture> images = new HashMap<>();
    final KeepProperties config = new KeepProperties(300, .55, 3, 50);
    LookupSearchFixture fixture;
    KeepAssets visible;
    KeepLookupService lookup;
    KeepService writes;
    RecallSearchService search;
    long asset;

    @BeforeEach void setUp() {
        when(clock.instant()).thenAnswer(i -> now.get());
        when(caller.stillActive(who)).thenAnswer(i -> {
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                    .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            return true;
        });
        when(caller.lockActive(who)).thenReturn(true);
        when(pictures.selectByIds(anyCollection())).thenAnswer(i -> i.<Collection<Long>>getArgument(0)
                .stream().map(images::get).filter(Objects::nonNull).toList());
        var visibility = new RecallVisibility(assets, pictures, null, devices);
        RecallScopeResolver scopes = id -> new RecallScope(id, member.get() ? List.of(user) : List.of());
        visible = new KeepAssets(assets, scopes, visibility);
        lookup = new KeepLookupService(rows, visible, caller, cache, pg, tx, clock, config);
        fixture = new LookupSearchFixture(assets, scopes, visibility, lookup, clock, tx, query);
        search = fixture.service;
        writes = new KeepService(rows, assets, visible, caller, fixture.sessions, cache, ops,
                mock(KeepCleanupQueue.class), mock(KeepCleaner.class), texts -> List.of(lexical), pg, tx, clock);
        asset = image(false);
    }

    long image(boolean device) {
        long id = IdWorker.getId();
        db.update("""
                INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,sourceId,capturedAt,status)
                VALUES(?,'IMAGE',?,?,?,?,?,CURRENT_TIMESTAMP,'READY')
                """, id, device ? "DEVICE" : "CLOUD", user, device ? null : user,
                device ? null : id, device ? id : null);
        db.update("INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES(?,?,1,'m','v')", id, id);
        var picture = new Picture();
        picture.setId(id);
        picture.setSpaceId(user);
        picture.setThumbnailUrl("fixture");
        images.put(id, picture);
        return id;
    }

    Keep add(long id) {
        var k = new Keep(IdWorker.getId(), user, id, "original", "purpose", 500, now.get());
        rows.insert(k);
        assertThat(pg.add(k.id(), k.rev(), user, Set.of("original","purpose"), lexical)).isOne();
        return k;
    }
    void staleVersions(int count) {
        var k = add(asset);
        for (int n = 1; n <= count; n++)
            assertThat(pg.add(k.id(), n, user, Set.of("purpose"), lexical)).isOne();
    }
    String create(String q) { return search.createForDesktop(who, q).searchId(); }
    List<KeptItem> get(String id) { return search.getForDesktop(who, id, "one", 0).kept(); }
    KeepHits.Snapshot snapshot(String id) { return cache.begin(id, user).orElseThrow(); }
    KeepHits.Hits saved(String id) { return snapshot(id).hits(); }
    void advance(int seconds) { now.updateAndGet(t -> t.plusSeconds(seconds)); }
    void source(String status) {
        when(devices.describe(user, Set.of(asset))).thenReturn(status == null ? Map.of()
                : Map.of(asset, new DeviceSourceView(asset, 88, "test device", status)));
    }

    @Test void findsByOriginalQuery() {
        add(asset);
        assertThat(get(create("original"))).extracting(KeptItem::assetId).containsExactly(asset);
    }
    @Test void findsByNote() {
        add(asset);
        var item = get(create("purpose")).getFirst();
        assertThat(item.queryText()).isEqualTo("original");
        assertThat(item.note()).isEqualTo("purpose");
        assertThat(item.rev()).isEqualTo(500);
        assertThat(item.keptAt()).isEqualTo(now.get());
        assertThat(get(create("unrelated"))).isEmpty();
    }
    @Test void othersNeverReturned() {
        var k = new Keep(IdWorker.getId(), user + 1, asset, "foreign", "purpose", 5, now.get());
        rows.insert(k);
        // Even a misattributed index entry does not grant access to a different user's row.
        pg.add(k.id(), k.rev(), user, Set.of("purpose"), query);
        assertThat(get(create("purpose"))).isEmpty();
    }
    @Test void editedNoteDropsOldMatch() {
        var k = add(asset);
        String id = create("purpose");
        writes.editNote(who, asset, "changed", k.rev());
        assertThat(get(id)).isEmpty();
        assertThat(saved(id).complete()).isFalse();
        assertThat(get(create("changed"))).extracting(KeptItem::note).containsExactly("changed");
    }
    @Test void cancelledDropped() {
        var k = add(asset);
        String id = create("purpose");
        writes.unkeep(who, asset, k.rev());
        assertThat(get(id)).isEmpty();
        assertThat(rows.find(user, asset)).isEmpty();
    }
    @Test void revokedSourceDropped() {
        asset = image(true);
        source("ACTIVE");
        add(asset);
        String id = create("purpose");
        assertThat(saved(id).matches()).hasSize(1);
        source(null);
        assertThat(get(id)).isEmpty();
    }
    @Test void leftSpaceDropped() {
        add(asset);
        String id = create("purpose");
        member.set(false);
        assertThat(get(id)).isEmpty();
        assertThat(rows.find(user, asset)).isPresent();
    }
    @ParameterizedTest @ValueSource(strings = {"PAUSED","UNAVAILABLE"})
    void pausedSourceKeptWithStatus(String status) {
        asset = image(true);
        source("ACTIVE");
        add(asset);
        String id = create("purpose");
        source(status);
        var item = get(id).getFirst();
        assertThat(item.sourceStatus()).isEqualTo(status);
        assertThat(item.deviceId()).isEqualTo(88);
        assertThat(item.pictureId()).isNull();
        assertThat(item.thumbnailUrl()).isNull();
    }
    @Test void deviceRevokedReturnsEmptyKept() {
        add(asset);
        String id = create("purpose");
        doReturn(false).when(caller).stillActive(who);
        cache.markStale(id);
        clearInvocations(pg);
        assertThat(get(id)).isEmpty();
        verifyNoInteractions(pg);
    }
    @Test void browsingWritesNothing() {
        String id = create("purpose");
        for (var view : List.of("one","many")) {
            search.getForDesktop(who, id, view, 0);
            search.getForDesktop(who, id, view, 1);
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM asset_keep WHERE userId=?", Integer.class, user)).isZero();
        verifyNoInteractions(ops);
        verify(fixture.quota).tryAcquire(RecallQuota.Kind.SEARCH, user);
    }
    @Test void onlyKeepAppearsInSameSessionAfterPut() {
        when(fixture.ordinary.search(any(),any(),any(),anyInt()))
                .thenReturn(List.of(new RecallHit(asset, asset, 1, 1, 1, 0)));
        String id = create("purpose");
        assertThat(get(id)).isEmpty();
        writes.keep(who, asset, id, NoteChange.of("private"), OptionalLong.empty());
        assertThat(snapshot(id).stale()).isTrue();
        assertThat(get(id)).extracting(KeptItem::note).containsExactly("private");
        assertThat(snapshot(id).stale()).isFalse();
        verify(ops).reserve(any());
        verify(ops).settle(any());
        verifyNoMoreInteractions(ops);
    }
    @Test void fourthIsNotForcedIntoTopThree() {
        var first = List.of(image(false), image(false), image(false));
        first.forEach(this::add);
        when(fixture.ordinary.search(any(),any(),any(),anyInt()))
                .thenReturn(List.of(new RecallHit(asset, asset, 1, 1, 1, 0)));
        String id = create("purpose");
        writes.keep(who, asset, id, NoteChange.absent(), OptionalLong.empty());
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactlyElementsOf(first);
    }
    @Test void invalidTopThreeDoNotTakeSlots() {
        for (int n = 0; n < 3; n++) images.remove(add(image(false)).assetId());
        add(asset);
        assertThat(get(create("purpose"))).extracting(KeptItem::assetId).containsExactly(asset);
    }
    @Test void twentyStaleRowsDoNotHideTwentyFirst() {
        staleVersions(20);
        String id = create("purpose");
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        verify(pg).search(eq(user), any(), any(), eq(.55), eq(20), isNull());
        verify(pg).search(eq(user), any(), any(), eq(.55), eq(100), argThat(h -> h != null && h.rev() == 20));
        assertThat(saved(id).complete()).isFalse();
    }
    @Test void equalScoresAcrossBatches() {
        staleVersions(120);
        String id = create("purpose");
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        verify(pg).search(eq(user), any(), any(), eq(.55), eq(100), argThat(h -> h != null && h.rev() == 120));
    }

    @Test void requeriesAtMostOncePerResponse() {
        var first = add(asset);
        var second = add(image(false));
        String id = create("purpose");
        rows.delete(first.id(), first.rev());
        rows.delete(second.id(), second.rev());
        clearInvocations(pg);
        assertThat(get(id)).isEmpty();
        verify(pg, times(1)).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
    }

    @Test void pgDownBacksOffThenRecovers() {
        add(asset);
        doThrow(new IllegalStateException("sensitive")).doCallRealMethod()
                .when(pg).search(anyLong(), any(), any(), anyDouble(), anyInt(), any());
        String id = create("purpose");
        assertThat(saved(id).complete()).isFalse();
        assertThat(saved(id).vector()).containsExactly(query);
        assertThat(saved(id).terms()).containsExactly("purpose");
        assertThat(get(id)).isEmpty();
        advance(4);
        assertThat(get(id)).isEmpty();
        verify(pg).search(anyLong(), any(), any(), anyDouble(), anyInt(), any());
        advance(1);
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        assertThat(saved(id).complete()).isTrue();
        verify(fixture.embedder).embedAll(List.of("purpose"));
        verifyNoMoreInteractions(fixture.embedder);
    }

    @Test void failureNeverCachedAsEmpty() {
        doThrow(new IllegalArgumentException()).when(pg).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        String id = create("purpose");
        for (int wait : List.of(5,10,20,40,60,60)) {
            var data = saved(id);
            assertThat(data.complete()).isFalse();
            assertThat(data.backoffSeconds()).isEqualTo(wait);
            assertThat(data.retryAt()).isEqualTo(now.get().plusSeconds(wait));
            advance(wait);
            assertThat(get(id)).isEmpty();
        }
        verify(pg, times(7)).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
    }

    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    @Test void lookupFailureKeepsSearchWorking(org.springframework.boot.test.system.CapturedOutput output) {
        add(asset);
        when(fixture.ordinary.search(any(),any(),any(),anyInt()))
                .thenReturn(List.of(new RecallHit(asset, asset, 1, 1, 1, 0)));
        String id = create("purpose");
        fixture.sessions.savePick(id, new PickResult(PickResult.State.DONE, List.of(new PickModel.Pick(1, "ok")), null, now.get()));
        doThrow(new IllegalStateException("private-note")).when(caller).stillActive(who);
        var page = search.getForDesktop(who, id, "one", 0);
        assertThat(page.kept()).isEmpty();
        assertThat(page.items()).extracting(RecallResultItem::assetId).containsExactly(asset);
        doThrow(new IllegalStateException("private-query")).when(cache).begin(id,user);
        assertThat(search.getForDesktop(who, id, "one", 0)).isEqualTo(page);
        assertThat(output.getAll()).doesNotContain("private-note", "private-query");
    }

    @Test void requeryDoesNotEmbedAgain() {
        add(asset);
        String id = create("purpose");
        cache.markStale(id);
        assertThat(get(id)).hasSize(1);
        verify(pg, times(2)).search(eq(user), any(), eq(Set.of("purpose")), anyDouble(), eq(20), isNull());
        verify(fixture.embedder).embedAll(List.of("purpose"));
        verifyNoMoreInteractions(fixture.embedder);
        verify(fixture.quota).tryAcquire(RecallQuota.Kind.SEARCH, user);
    }

    @Test void lateOldReadDoesNotClearStaleMark() {
        add(asset);
        String id = create("purpose");
        cache.markStale(id);
        doAnswer(i -> {
            cache.markStale(id);
            return i.callRealMethod();
        }).when(pg).search(anyLong(), any(), any(), anyDouble(), anyInt(), any());
        assertThat(get(id)).hasSize(1);
        assertThat(snapshot(id).stale()).isTrue();
        assertThat(snapshot(id).generation()).isEqualTo(2);
        assertThat(snapshot(id).revision()).isEqualTo(1);
    }

    @Test void lateSameGenerationReadCannotRewindProgress() {
        staleVersions(120);
        doThrow(new IllegalStateException()).when(pg).search(anyLong(), any(), any(), anyDouble(), anyInt(), any());
        String id = create("purpose");
        advance(5);
        var earlier = lookup.begin(id, who);
        doCallRealMethod().when(pg).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        assertThat(get(id)).hasSize(1);
        var current = snapshot(id);
        doThrow(new IllegalStateException()).when(pg).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        var read = new org.springframework.transaction.support.TransactionTemplate(tx);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.executeWithoutResult(s -> assertThat(lookup.recall(earlier)).isEmpty());
        assertThat(snapshot(id)).isEqualTo(current);
    }

    @ParameterizedTest @ValueSource(ints = {20,120})
    void oneVerifiedBatchPerBudgetReachesNextValidHit(int count) {
        staleVersions(count);
        var slow = mock(KeepRepository.class, org.mockito.AdditionalAnswers.delegatesTo(rows));
        doAnswer(call -> {
            var page = rows.findByIds(user, call.getArgument(1));
            advance(2);
            return page;
        }).when(slow).findByIds(eq(user), anyCollection());
        var timed = new KeepLookupService(slow, visible, caller, cache, pg, tx, clock, config);
        search.setKeepLookup(timed);
        String id = create("purpose");
        assertThat(saved(id).after().rev()).isEqualTo(20);
        assertThat(saved(id).matches()).isEmpty();
        assertThat(saved(id).complete()).isFalse();
        verify(pg, times(1)).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        if (count == 120) {
            advance(5);
            assertThat(get(id)).isEmpty();
            assertThat(saved(id).after().rev()).isEqualTo(120);
            verify(pg, times(2)).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        }
        search.setKeepLookup(lookup);
        advance(saved(id).backoffSeconds());
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        verify(fixture.embedder).embedAll(any());
    }

    @Test void partialHitsSurviveTimeoutButInvalidatedOnCancelAndGenerationChange() {
        var original = add(asset);
        for (int n = 1; n < 20; n++) pg.add(original.id()+n, 1, user, Set.of("purpose"), lexical);
        doThrow(new IllegalStateException()).when(pg).search(anyLong(),any(),any(),anyDouble(),eq(100),any());
        String id = create("purpose");
        assertThat(saved(id).after()).isNotNull();
        assertThat(saved(id).complete()).isFalse();
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        rows.delete(original.id(), original.rev());
        assertThat(get(id)).isEmpty();
        cache.markStale(id);
        clearInvocations(pg);
        assertThat(get(id)).isEmpty();
        verify(pg).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
    }

    @Test void partialPageFailureDoesNotSkipUncheckedCandidates() {
        add(asset);
        var unreliable = spy(visible);
        doThrow(new IllegalStateException()).doCallRealMethod().when(unreliable)
                .readySegments(eq(user), anyCollection());
        search.setKeepLookup(new KeepLookupService(rows, unreliable, caller, cache, pg, tx, clock, config));
        String id = create("purpose");
        assertThat(saved(id).complete()).isFalse();
        assertThat(saved(id).after()).isNull();
        advance(5);
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
    }

    @Test void validCachedHitsSurviveFailedRefreshAfterAnotherHitDisappears() {
        add(asset);
        var removed = add(image(false));
        String id = create("purpose");
        assertThat(saved(id).matches()).hasSize(2);
        rows.delete(removed.id(), removed.rev());
        doThrow(new IllegalStateException()).when(pg).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        assertThat(saved(id).complete()).isFalse();
        assertThat(saved(id).matches()).extracting(KeepHits.Match::assetId).containsExactly(asset);
    }

    @Test void expiredBudgetCannotCacheAnUncheckedPageAsComplete() {
        staleVersions(20);
        doAnswer(call -> {
            advance(2);
            return call.callRealMethod();
        }).when(pg).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
        String id = create("purpose");
        assertThat(saved(id).after()).isNull();
        assertThat(saved(id).complete()).isFalse();
        doCallRealMethod().when(pg).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        advance(5);
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        verify(pg, times(2)).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
    }

    @Test void generationReadPrecedesTheFirstSqlOfTheDesktopGet() {
        add(asset);
        String id = create("purpose");
        var ordered = new ArrayList<String>();
        var traced = mock(AssetRepository.class, org.mockito.AdditionalAnswers.delegatesTo(assets));
        doAnswer(i -> { ordered.add("ordinary-sql"); return assets.countUnready(user, i.getArgument(1)); })
                .when(traced).countUnready(eq(user), anyCollection());
        doAnswer(i -> { ordered.add("begin"); return i.callRealMethod(); }).when(cache).begin(id,user);
        var proxy = new LookupSearchFixture(traced, u -> new RecallScope(u, List.of(user)),
                new RecallVisibility(traced, pictures, null, devices), lookup, clock, tx, query);
        proxy.sessions.save(fixture.sessions.find(id).orElseThrow());
        assertThat(proxy.service.getForDesktop(who, id, "one", 0).kept()).hasSize(1);
        assertThat(ordered).containsExactly("begin", "ordinary-sql");
    }

    @Test void redisSaveFailureNeverOverridesFreshlyValidatedHits() {
        add(asset);
        String id = create("purpose");
        cache.markStale(id);
        doThrow(new IllegalStateException("private-note")).when(cache).save(any(),any());
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        assertThat(snapshot(id).stale()).isTrue();
    }

    @Test void oldSegmentKeyCannotJoinAnotherImageEvenIfIndexStillHasIt() {
        add(asset);
        String id = create("purpose");
        db.update("UPDATE asset_segment SET id=? WHERE assetId=?", IdWorker.getId(), asset);
        assertThat(get(id)).isEmpty();
    }

    @Test void batchRejectsMissingFirstPageButKeepsItsNeighbour() {
        long second = image(false);
        db.update("UPDATE asset_segment SET pageNo=2 WHERE assetId=?", asset);
        assertThat(assets.firstSegmentIds(List.of(asset,second,second))).containsExactly(entry(second,second));
        assertThat(visible.readySegments(user, List.of(asset,second))).containsExactly(entry(second,second));
    }

    @Test void slowSecondPageCannotRestartTheTwoSecondBudget() {
        staleVersions(120);
        var cursors = new java.util.concurrent.CopyOnWriteArrayList<Long>();
        doAnswer(call -> {
            KeepIndex.Hit after = call.getArgument(5);
            cursors.add(after == null ? 0L : after.rev());
            var result = call.callRealMethod();
            if (cursors.size() == 1) now.updateAndGet(t -> t.plusMillis(1300));
            if (cursors.size() == 2) now.updateAndGet(t -> t.plusMillis(800));
            return result;
        }).when(pg).search(eq(user), any(), any(), anyDouble(), anyInt(), any());
        String id = create("purpose");
        assertThat(cursors).containsExactly(0L,20L);
        assertThat(saved(id).complete()).isFalse();
        assertThat(saved(id).after().rev()).isEqualTo(20);
        assertThat(saved(id).matches()).isEmpty();
        advance(5);
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        assertThat(cursors).containsExactly(0L,20L,20L,120L);
        assertThat(saved(id).complete()).isFalse();
        verify(fixture.embedder).embedAll(any());
    }

    @Test void staleIndexAfterCurrentVersionIsAlsoIncomplete() {
        var k = add(asset);
        // A concurrent writer published another revision later in the ordering, on the second page.
        for (int n = 1; n < 20; n++) pg.add(k.id() + n, 1, user, Set.of("purpose"), lexical);
        pg.add(k.id(), k.rev() + 1, user, Set.of("purpose"), new float[]{.5f,.866f});
        var id = create("purpose");
        assertThat(saved(id).complete()).isFalse();
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
    }

    @Test void invalidatedProgressStartsOverEvenBeforeBackoff() {
        staleVersions(20);
        doThrow(new IllegalStateException()).when(pg).search(anyLong(),any(),any(),anyDouble(),eq(100),any());
        String id = create("purpose");
        assertThat(saved(id).after().rev()).isEqualTo(20);
        cache.markStale(id);
        clearInvocations(pg);
        doCallRealMethod().when(pg).search(anyLong(),any(),any(),anyDouble(),eq(100),any());
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
        verify(pg).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
    }

    @Test void noNewAssetQueryWhenValidationAlreadySpentTheBudget() {
        add(asset);
        var checked = spy(visible);
        var delayed = mock(KeepRepository.class, org.mockito.AdditionalAnswers.delegatesTo(rows));
        doAnswer(i -> {
            var batch = rows.findByIds(user, i.getArgument(1));
            advance(2);
            return batch;
        }).when(delayed).findByIds(eq(user), anyCollection());
        search.setKeepLookup(new KeepLookupService(delayed, checked, caller, cache, pg, tx, clock, config));
        String id = create("purpose");
        verifyNoInteractions(checked);
        assertThat(saved(id).after()).isNull();
        assertThat(saved(id).complete()).isFalse();
        search.setKeepLookup(lookup);
        advance(5);
        assertThat(get(id)).extracting(KeptItem::assetId).containsExactly(asset);
    }

    /** The initial matches are #1, #21 (and optionally #22). Cancel #1, then fail the second PG page. */
    private final class InterruptedScan {
        final long[] keys = java.util.stream.LongStream.generate(IdWorker::getId).limit(24).toArray();
        final String id;
        final Map<Integer, Keep> selected = new HashMap<>();

        InterruptedScan(boolean addSeven, boolean three) {
            for (int n = 1; n <= (three ? 22 : 21); n++) {
                // Leave a gap for a newly visible result just after the cursor.
                assertThat(pg.add(key(n), 1, user, Set.of("purpose"), lexical)).isOne();
            }
            insert(1);
            insert(21);
            if (three) insert(22);
            id = create("purpose");
            assertThat(saved(id).matches()).hasSize(three ? 3 : 2);
            assertThat(rows.delete(key(1), 1)).isOne();
            if (addSeven) insert(7);
            clearInvocations(pg);
            doThrow(new IllegalStateException("temporary")).doCallRealMethod()
                    .when(pg).search(anyLong(),any(),any(),anyDouble(),eq(100),any());
        }

        long key(int n) { return keys[n <= 20 ? n - 1 : n]; }
        void insert(int n) {
            var row = new Keep(key(n), user, image(false), "original", "purpose", 1, now.get());
            rows.insert(row);
            selected.put(n, row);
        }
        long imageAt(int n) { return selected.get(n).assetId(); }

        void assertPage(long... ids) {
            var expected = Arrays.stream(ids).boxed().toList();
            assertThat(get(id)).extracting(KeptItem::assetId).containsExactlyElementsOf(expected);
            assertThat(saved(id).matches()).extracting(KeepHits.Match::assetId).containsExactlyElementsOf(expected);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void secondPageFailureRetainsRevalidatedFallbackAndResumes(boolean addSeven) {
        var scan = new InterruptedScan(addSeven, false);
        long[] expected = addSeven ? new long[]{scan.imageAt(7),scan.imageAt(21)} : new long[]{scan.imageAt(21)};
        scan.assertPage(expected);
        assertThat(saved(scan.id).after().keepId()).isEqualTo(scan.key(20));
        assertThat(saved(scan.id).complete()).isFalse();
        scan.assertPage(expected);
        verify(pg, times(2)).search(anyLong(),any(),any(),anyDouble(),anyInt(),any());
        advance(5);
        scan.assertPage(expected);
        assertThat(saved(scan.id).complete()).isTrue();
        verify(pg, times(2)).search(eq(user),any(),any(),anyDouble(),eq(100),
                argThat(hit -> hit != null && hit.keepId() == scan.key(20)));
    }

    @Test void provisionalMatchesDoNotFillVerifiedTopThree() {
        var scan = new InterruptedScan(true, true);
        scan.assertPage(scan.imageAt(7), scan.imageAt(21), scan.imageAt(22));
        var newHit = new Keep(scan.keys[20], user, image(false), "original", "purpose", 1, now.get());
        rows.insert(newHit);
        assertThat(pg.add(newHit.id(), 1, user, Set.of("purpose"), lexical)).isOne();
        advance(5);
        scan.assertPage(scan.imageAt(7), newHit.assetId(), scan.imageAt(21));
        assertThat(saved(scan.id).complete()).isTrue();
    }

    @Test void revokedFallbackIsNotRevivedDuringBackoffOrAtResume() {
        var scan = new InterruptedScan(true, false);
        scan.assertPage(scan.imageAt(7), scan.imageAt(21));
        images.remove(scan.imageAt(21));
        assertThat(get(scan.id)).extracting(KeptItem::assetId).containsExactly(scan.imageAt(7));
        advance(5);
        scan.assertPage(scan.imageAt(7));
        verify(pg, times(2)).search(eq(user),any(),any(),anyDouble(),eq(20),isNull());
    }

    @Test void generationChangeCannotCarryFallbackOrCursorAcrossAQueryReset() {
        var scan = new InterruptedScan(true, false);
        scan.assertPage(scan.imageAt(7), scan.imageAt(21));
        cache.markStale(scan.id);
        doThrow(new IllegalStateException()).when(pg).search(anyLong(),any(),any(),anyDouble(),eq(20),isNull());
        scan.assertPage();
        assertThat(saved(scan.id).after()).isNull();
        assertThat(saved(scan.id).complete()).isFalse();
    }
}
