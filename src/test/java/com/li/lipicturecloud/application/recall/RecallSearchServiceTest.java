package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RecallSearchServiceTest {
    @Autowired AssetRepository assets;
    final float[] v={1,0};
    final Understanding u=new Understanding("晶石报错","IDE","蓝色","错误",List.of());
    final Instant now=Instant.parse("2030-12-01T00:00:00Z");
    final InMemoryRecallIndex index=new InMemoryRecallIndex();
    final PictureMapper pictures=mock(PictureMapper.class);
    final Map<Long,Picture> files=new HashMap<>();
    final PickModel picker=mock(PickModel.class);
    final RecallQuota quota=mock(RecallQuota.class);
    final Map<String,RecallSearch> sessions=new ConcurrentHashMap<>();
    final AtomicReference<List<Long>> spaces=new AtomicReference<>(List.of(5L));
    final RecallSearchStore store=new RecallSearchStore() {
        public void save(RecallSearch s){ sessions.put(s.id(),s); }
        public Optional<RecallSearch> find(String id){return Optional.ofNullable(sessions.get(id));}
    };
    RecallSearchService service;
    long own;
    RecallSearchService service(Executor executor,Duration timeout) {
        return new RecallSearchService(user -> new RecallScope(user,user==99?spaces.get():List.of(6L)),assets,index,pictures,quota,
                texts -> List.of(v),picker,store,mock(ModelUsageService.class),Clock.fixed(now,ZoneOffset.UTC),executor,timeout,"flash");
    }

    @BeforeEach void setup() {
        when(quota.forCurrentDay()).thenReturn(quota);
        when(quota.tryAcquire(any(),anyLong())).thenReturn(true);
        when(pictures.selectByIds(anyCollection())).thenAnswer(call -> {
            Collection<?> ids=call.getArgument(0);return ids.stream().map(files::get).filter(Objects::nonNull).toList();
        });
        when(picker.pick(anyString(),anyList())).thenReturn(new PickModel.Result(List.of(new PickModel.Pick(1,"画面是蓝色")),
                "看这里", "flash",1,1));
        service=service(Runnable::run,Duration.ofSeconds(1));
        own=ready(21,5);
        ready(22,6);
    }

    long ready(long pic,long space) {
        long id=assets.upsertCloudPending(pic,space,99,now,16,9).assetId();
        assets.claim(id,"t1",now,now.plusSeconds(100));
        long segment=assets.replaceSegmentIfClaimed(id,"t1",u,"flash","v").orElseThrow().segmentId();
        index.upsert(List.of(new IndexedSegment(segment,id,AssetOrigin.CLOUD,null,space,now,Set.of("晶石"),v,v)));
        assets.markReady(id,"t1");
        var p=new Picture();p.setId(pic);p.setSpaceId(space);p.setThumbnailUrl("thumb"+pic);files.put(pic,p);
        return id;
    }

    @Test void validatesBeforeChargingAndRejectsExhaustedQuota() {
        assertThatThrownBy(() -> service.create(99," ")).hasMessageContaining("1～200");
        assertThatThrownBy(() -> service.create(99,"字".repeat(201))).hasMessageContaining("1～200");
        verifyNoInteractions(quota);
        when(quota.tryAcquire(any(),anyLong())).thenReturn(false);
        assertThatThrownBy(() -> service.create(99,"蓝色")).hasMessageContaining("今天找图次数已用完");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void refundsQuotaAndDiscardsSessionWhenSearchIsUnavailable(boolean embeddingFailure) {
        RecallEmbedder embedding = mock(RecallEmbedder.class);
        RecallIndex unavailableIndex = mock(RecallIndex.class);
        if (embeddingFailure) {
            when(embedding.embedAll(anyList())).thenThrow(new IllegalStateException());
        } else {
            when(embedding.embedAll(anyList())).thenReturn(List.of(v));
            when(unavailableIndex.search(any(), any(), any(), anyInt())).thenThrow(new IllegalStateException());
        }
        service = new RecallSearchService(user -> new RecallScope(user, spaces.get()), assets, unavailableIndex,
                pictures, quota, embedding, picker, store, mock(ModelUsageService.class),
                Clock.fixed(now, ZoneOffset.UTC), Runnable::run, Duration.ofSeconds(1), "flash");

        assertThatThrownBy(() -> service.create(99, "蓝色"))
                .isInstanceOf(com.li.lipicturecloud.exception.BusinessException.class)
                .hasMessage("绫页暂时连不上，请稍后再试");
        verify(quota).tryAcquire(RecallQuota.Kind.SEARCH, 99);
        verify(quota).release(RecallQuota.Kind.SEARCH, 99);
        assertThat(sessions).isEmpty();
    }

    @Test void eachUserOnlySeesOwnScopeAndCannotReadOtherSession() {
        var a=service.create(99,"蓝色"); var b=service.create(100,"蓝色");
        assertThat(service.get(99,a.searchId(),"one").items()).extracting(RecallResultItem::pictureId).containsExactly(21L);
        assertThat(service.get(100,b.searchId(),"one").items()).extracting(RecallResultItem::pictureId).containsExactly(22L);
        assertThatThrownBy(() -> service.get(100,a.searchId(),"one")).hasMessage("不存在");
    }

    @Test void includesModelReasonCurrentThumbnailAndResultCount() {
        var r=service.get(99,service.create(99,"蓝色").searchId(),"one");
        assertThat(r.done()).isTrue();assertThat(r.totalCount()).isOne();
        assertThat(r.items().getFirst().thumbnailUrl()).isEqualTo("thumb21");
        assertThat(r.items().getFirst().reason()).isEqualTo("画面是蓝色");
    }

    @Test void acceptsEmptyPickWithoutPadding() {
        when(picker.pick(anyString(),anyList())).thenReturn(new PickModel.Result(List.of(),"没有符合的猫","flash",2,2));
        var r=service.get(99,service.create(99,"猫").searchId(),"one");
        assertThat(r.items()).isEmpty();assertThat(r.note()).isEqualTo("没有符合的猫");
    }

    @Test void removedMembershipHidesResultsAndModelNote() {
        var s=service.create(99,"蓝色"); spaces.set(List.of());
        var r=service.get(99,s.searchId(),"one");assertThat(r.items()).isEmpty();assertThat(r.note()).isEqualTo("没有找到");
    }

    @Test void replacementInvalidatesOldReasonAndOrphanIsNeverRanked() {
        var s=service.create(99,"蓝色");ready(21,5);
        assertThat(service.get(99,s.searchId(),"one").items()).isEmpty();
        index.upsert(List.of(new IndexedSegment(1,999,AssetOrigin.CLOUD,null,5L,now,Set.of(),v,v)));
        var next=service.create(99,"蓝色");assertThat(sessions.get(next.searchId()).rankedAssetIds()).containsExactly(own);
    }

    @Test void unreadyCandidatesAreExcludedAndCounted() {
        assets.upsertCloudPending(21,5,99,now,16,9);
        var s=service.create(99,"晶石");
        assertThat(s.pendingInScope()).isOne(); assertThat(sessions.get(s.searchId()).rankedAssetIds()).isEmpty();
        assertThat(service.get(99,s.searchId(),"one").note()).isEqualTo("没有找到");verifyNoInteractions(picker);
    }

    @Test void pickerFailureFallsBackToBoundedLiteralReasons() {
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException());
        var s=service.create(99,"晶石");
        assertThat(sessions.get(s.searchId()).pickState()).isEqualTo(RecallSearch.PickState.FAILED);
        assertThat(service.get(99,s.searchId(),"one").items().getFirst().reason()).contains("晶石");
    }

    @Test void queuedPickerTimesOutWithoutBlockingPolling() throws Exception {
        var queue=new ArrayList<Runnable>();
        service=service(queue::add,Duration.ofMillis(25));
        var s=service.create(99,"晶石");
        for(int i=0;i<200 && sessions.get(s.searchId()).pickState()==RecallSearch.PickState.RUNNING;i++) Thread.sleep(5);
        assertThat(sessions.get(s.searchId()).pickState()).isEqualTo(RecallSearch.PickState.TIMED_OUT);
        queue.getFirst().run();
        assertThat(service.get(99,s.searchId(),"one").items()).hasSize(1);verifyNoInteractions(picker);
    }

    @Test void rechecksPermissionBeforeSendingAnyCandidateToModel() {
        var queue=new ArrayList<Runnable>();service=service(queue::add,Duration.ofSeconds(5));
        var s=service.create(99,"晶石");spaces.set(List.of());queue.getFirst().run();
        verifyNoInteractions(picker);assertThat(service.get(99,s.searchId(),"one").items()).isEmpty();
    }
}
