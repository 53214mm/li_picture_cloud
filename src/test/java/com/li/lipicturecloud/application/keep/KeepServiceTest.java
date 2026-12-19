package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.infrastructure.persistence.keep.*;
import com.li.lipicturecloud.mapper.KeepOpMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepServiceTest extends KeepDatabaseFixture {
    @Autowired KeepRepository rows;
    @Autowired KeepCleanupQueue queue;
    @Autowired KeepOpMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate db;
    final DesktopContext who=new DesktopContext(IdWorker.getId(),10);
    final long user=who.userId(), asset=IdWorker.getId();
    final AssetRepository images=mock(AssetRepository.class);
    final KeepAssets visible=mock(KeepAssets.class);
    final DesktopCaller caller=mock(DesktopCaller.class);
    final RecallSearchStore searches=mock(RecallSearchStore.class);
    final KeepHits hits=mock(KeepHits.class);
    final KeepCleaner cleaner=mock(KeepCleaner.class);
    final RecallEmbedder embedder=mock(RecallEmbedder.class);
    final KeepIndex pg=spy(new InMemoryKeepIndex());
    final Clock clock=mock(Clock.class);
    final Instant now=Instant.parse("2026-12-19T01:00:00Z");
    KeepOps ops;
    KeepService service;
    final OptionalLong none=OptionalLong.empty();
    final NoteChange omitted=NoteChange.absent();

    @BeforeEach void setup() {
        when(clock.instant()).thenReturn(now);
        when(caller.stillActive(who)).thenReturn(true);
        when(caller.lockActive(who)).thenReturn(true);
        when(images.lockReadyImage(asset)).thenReturn(true);
        when(visible.readySegments(user,List.of(asset))).thenReturn(Map.of(asset,8L));
        session(user,true);
        when(embedder.embedAll(any())).thenAnswer(i -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new float[]{1});
        });
        configure(manager,300);
    }
    void configure(PlatformTransactionManager tx,int limit) {
        ops=spy(new MybatisKeepOps(mapper,manager,clock,limit));
        service=new KeepService(rows,images,visible,caller,searches,hits,ops,queue,cleaner,embedder,pg,tx,clock);
    }
    void session(long owner,boolean plain) {
        when(searches.find("s")).thenReturn(Optional.of(new RecallSearch("s",owner,"query",now,RecallSearch.View.ONE,
                plain?List.of(asset):List.of(),Map.of(),Map.of(asset,8L),0)));
    }
    Keep put() { service.keep(who,asset,"s",omitted,none); return current(); }
    Keep current() { return rows.find(user,asset).orElseThrow(); }
    Keep old() {
        var old=new Keep(IdWorker.getId(),user,asset,"old","prior",IdWorker.getId(),now.minusSeconds(90));
        rows.insert(old);
        return old;
    }
    void noteHit(Keep k) {
        var data=new KeepHits.Hits("s",user,null,Set.of(),List.of(new KeepHits.Match(k.id(),k.rev(),asset,8)),null,true,null,0);
        when(hits.begin("s",user)).thenReturn(Optional.of(new KeepHits.Snapshot(0,0,false,data)));
    }
    KeepApiException fails(int status,Runnable action) {
        var ex=Assertions.assertThrows(KeepApiException.class,action::run);
        assertThat(ex.getStatus()).isEqualTo(status);
        return ex;
    }
    @Test void othersSearchIs404() { session(user+1,true);fails(404,this::put); }
    @Test void expiredSearch() { when(searches.find("s")).thenReturn(Optional.empty());assertThat(fails(404,this::put)).hasMessage("SEARCH_EXPIRED"); }
    @Test void assetNotInResultsNorHits() { session(user,false);fails(404,this::put); fails(409,()->again(9)); }
    @Test void noLongerVisibleOrNotImage() {
        when(visible.readySegments(user,List.of(asset))).thenReturn(Map.of());
        old(); fails(404,this::put); verifyNoInteractions(ops,embedder);
    }
    @Test void segmentChangedRejected() {
        when(visible.readySegments(user,List.of(asset))).thenReturn(Map.of(asset,9L));
        fails(404,this::put);
    }
    @Test void queryComesFromSession() {
        assertThat(put().queryText()).isEqualTo("query");
        verify(embedder).embedAll(List.of("query"));
        verify(hits).markStale("s");
    }
    KeepView again(long rev) { return service.keep(who,asset,"s",omitted,OptionalLong.of(rev)); }
    @Test void keepAgainKeepsNoteWhenOmitted() {
        var k=old(); again(k.rev());
        assertThat(current().note()).isEqualTo("prior");
        assertThat(current().keptAt()).isEqualTo(now);
        assertThat(current().queryText()).isEqualTo("query");
    }
    @Test void keepAgainReplacesNote() {
        var k=old();service.keep(who,asset,"s",NoteChange.of("new"),OptionalLong.of(k.rev()));
        assertThat(current().note()).isEqualTo("new");
    }
    @Test void editNoteKeepsQueryAndTime() {
        var k=old();service.editNote(who,asset," hello ",k.rev());
        assertThat(current().note()).isEqualTo("hello");
        assertThat(current().queryText()).isEqualTo(k.queryText());
        assertThat(current().keptAt()).isEqualTo(k.keptAt());
        verifyNoInteractions(searches,hits);
    }
    @ParameterizedTest @NullAndEmptySource @ValueSource(strings={"  "})
    void clearNote(String note) { service.editNote(who,asset,note,old().rev());assertThat(current().note()).isNull(); }
    @Test void note256Ok257Rejected() {
        var note="🎨".repeat(256);
        service.editNote(who,asset,note,old().rev());
        assertThat(current().note()).isEqualTo(note);
        fails(400,()->service.editNote(who,asset,note+"a",current().rev()));
    }
    @Test void controlCharsRejected() {
        fails(400,()->NoteChange.of("bad\t"));
        assertThat(NoteChange.of("a\nb").value()).isEqualTo("a\nb");
    }
    @Test void noteOnlyHitCanBeKeptAgain() {
        var k=old(); session(user,false);noteHit(k);
        fails(400,this::put);
        again(k.rev());assertThat(current().queryText()).isEqualTo("query");
    }
    @Test void noteOnlyConflictNeverCarriesCurrent() {
        var k=old();session(user,false);noteHit(k);rows.delete(k.id(),k.rev());
        assertThat(fails(409,()->again(k.rev())).getCurrent()).isNull();
        old();
        assertThat(fails(409,()->again(k.rev())).getCurrent()).isNull();
        verifyNoInteractions(ops,embedder);
    }
    @Test void plainCardWithoutRevOnExistingIs409() {
        var k=old();noteHit(k);
        var view=fails(409,this::put).getCurrent();
        assertThat(view).isEqualTo(KeepView.of(k));
        verifyNoInteractions(hits,ops,embedder);
        again(Long.parseLong(view.rev()));
    }
    @Test void conflictCarriesCurrentWhenOutsideTopThree() {
        var k=old();assertThat(fails(409,()->again(1)).getCurrent()).isEqualTo(KeepView.of(k));
        rows.delete(k.id(),k.rev());
        assertThat(fails(409,()->again(k.rev())).getCurrent()).isNull();
    }
    @ParameterizedTest @ValueSource(strings={"replace","revoke","leave","expire"})
    void conflictWithoutCurrentAfterChange(String mode) {
        old();
        if (mode.equals("revoke")) when(caller.stillActive(who)).thenReturn(false);
        else if(mode.equals("expire")) { var first=searches.find("s"); when(searches.find("s")).thenReturn(first,Optional.empty()); }
        else when(visible.readySegments(user,List.of(asset))).thenReturn(Map.of(asset,8L),mode.equals("leave")?Map.of():Map.of(asset,9L));
        assertThat(fails(409,this::put).getCurrent()).isNull();
    }
    @Test void patchAndDeleteConflictCarryNothing() {
        old();assertThat(fails(409,()->service.editNote(who,asset,"n",7)).getCurrent()).isNull();
        assertThat(fails(409,()->service.unkeep(who,asset,7)).getCurrent()).isNull();
    }
    @Test void changedWhileEmbeddingIs409WithoutRetry() {
        doAnswer(i->{old();return List.of(new float[]{1});}).when(embedder).embedAll(any());
        fails(409,this::put);verify(ops).release(any());verifyNoInteractions(pg);
    }
    @Test void deviceRevokedWhileEmbeddingIsRejected() {
        when(caller.lockActive(who)).thenReturn(false);fails(404,this::put);verify(ops).release(any());
    }
    @Test void unkeepOnlyOwnEvenWithoutViewPermissionAndPg() {
        var k=old();
        var other=new Keep(IdWorker.getId(),user+1,asset,"q",null,2,now);
        rows.insert(other);
        service.unkeep(who,asset,k.rev());service.unkeep(who,asset,k.rev());
        assertThat(rows.find(user,asset)).isEmpty();
        assertThat(rows.find(user+1,asset)).contains(other);
        verifyNoInteractions(visible,images,ops,pg,embedder);
    }
    @Test void pgFailureLeavesOldKeepSearchable() {
        var k=old();
        doThrow(new IllegalStateException("private")).when(pg).add(anyLong(),anyLong(),anyLong(),any(),any());
        fails(503,()->again(k.rev()));
        assertThat(current()).isEqualTo(k); verify(ops).release(any());
    }
    @Test void cacheOrCleanerFailureKeepsSuccess() {
        doThrow(new IllegalStateException()).when(hits).markStale(any());
        doThrow(new IllegalStateException()).when(cleaner).wake();
        assertThat(put().userId()).isEqualTo(user);
    }
    @Test void limitBlocksBeforeEmbeddingAndCancelDoesNotGiveBack() {
        configure(manager,1);var k=put();service.unkeep(who,asset,k.rev());
        fails(429,this::put);verify(embedder).embedAll(any());
    }
    @Test void embeddingFailedGivesBack() {
        doThrow(new IllegalStateException()).when(embedder).embedAll(any());
        fails(503,this::put);verify(ops).release(any());
    }
    @Test void deadlockRetriedOnceWithSameOpAndVector() {
        when(images.lockReadyImage(asset)).thenThrow(new CannotAcquireLockException("busy")).thenReturn(true);
        put();verify(ops).reserve(any());verify(ops).settle(any());verify(embedder).embedAll(any());
    }
    @ParameterizedTest @ValueSource(strings={"commit","rollback","missing","changed","deleted","unreachable","wrongUser","wrongDay"})
    void lostCommitReply(String mode) {
        var tm=spy(manager);
        configure(tm,1);
        var k=old();
        doAnswer(i->{
            TransactionStatus status=i.getArgument(0);
            if(status.isReadOnly()) {manager.commit(status);return null;}
            if(mode.equals("rollback")) manager.rollback(status);
            else {
                manager.commit(status);
                if(mode.equals("missing")) db.update("DELETE FROM keep_op WHERE userId=?",user);
                if(mode.equals("wrongUser")) db.update("UPDATE keep_op SET userId=? WHERE userId=?",user+1,user);
                if(mode.equals("wrongDay")) db.update("UPDATE keep_op SET quotaDay=? WHERE userId=?",LocalDate.of(2026,12,1),user);
                if(mode.equals("changed")) rows.update(k.id(),current().rev(),"later",null,now,77);
                if(mode.equals("deleted")) rows.delete(k.id(),current().rev());
            }
            throw new TransactionSystemException("connection");
        }).when(tm).commit(any());
        if(mode.equals("unreachable")) doReturn(KeepOps.Outcome.UNKNOWN).when(ops).outcome(any());
        if(Set.of("commit","changed","deleted").contains(mode)) assertThat(again(k.rev()).queryText()).isEqualTo("query");
        else fails(503,()->again(k.rev()));
        if(mode.equals("rollback")) {
            assertThat(current()).isEqualTo(k); verify(ops).release(any());
        } else verify(ops,never()).release(any());
        if(Set.of("missing","wrongUser","wrongDay","unreachable").contains(mode)) {
            var key=new KeepRow(k.id(),current().rev());
            assertThat(queue.due(Instant.now().plusSeconds(60),500)).doesNotContain(key);
            assertThat(pg.existing(List.of(key))).containsExactly(key);
            assertThat(db.queryForObject("SELECT used FROM keep_quota_day WHERE userId=?",Integer.class,user)).isOne();
        }
        verify(pg).add(anyLong(),anyLong(),anyLong(),any(),any());
    }
}
