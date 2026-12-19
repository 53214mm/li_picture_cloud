package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.device.DesktopContext;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import com.li.lipicturecloud.infrastructure.document.TextBlock;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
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
    private final DeviceSourceLookup.Detailed details = mock(DeviceSourceLookup.Detailed.class);

    private void savedDevice(long owner, String status) {
        var write = assets.createDeviceProcessing(owner,37,"f".repeat(64),"test.png",now,640,480,u,"flash","brief-v1");
        assets.markDeviceReady(write.assetId());
        when(details.describe(99,Set.of(37L))).thenReturn(Map.of(37L,new DeviceSourceView(37,91,"工作站",status)));
        service = new RecallSearchService(user -> new RecallScope(user,spaces.get()),assets,index,
                new RecallVisibility(assets,pictures,documents,details),quota,texts -> List.of(v),picker,store,
                mock(ModelUsageService.class),Clock.fixed(now,ZoneOffset.UTC),Runnable::run,Duration.ofSeconds(1),
                "flash",classifier,judge,intentExecutor,Runnable::run,config);
        store.save(new RecallSearch("saved",99,"线索",now,RecallSearch.View.ONE,List.of(write.assetId()),
                Map.of(),Map.of(write.assetId(),write.segmentId()),0));
        store.savePick("saved", new PickResult(PickResult.State.DONE,List.of(new PickModel.Pick(1,"理由")),null,now));
        progress("saved",JudgeProgress.State.DONE,1,now);
    }

    @Test void deviceItemCarriesDeviceFields() {
        savedDevice(99,"ACTIVE");
        for (var view : List.of("one","many")) {
            var item = service.get(99,"saved",view).items().getFirst();
            assertThat(item.deviceId()).isEqualTo(91L);
            assertThat(item.deviceName()).isEqualTo("工作站");
            assertThat(item.sourceStatus()).isEqualTo("ACTIVE");
            assertThat(item.thumbnailUrl()).isNull();
        }
        when(details.describe(99,Set.of(37L))).thenReturn(Map.of());
        for (var view : List.of("one","many")) assertThat(service.get(99,"saved",view).items()).isEmpty();
    }

    @Test void unavailableSourceStillReturnsTextWithStatus() {
        savedDevice(99,"UNAVAILABLE");
        var item = service.get(99,"saved","one").items().getFirst();
        assertThat(item.sourceStatus()).isEqualTo("UNAVAILABLE");
        assertThat(item.reason()).isEqualTo("理由");
    }

    @Test void otherUsersDeviceAssetNeverAppears() {
        savedDevice(100,"ACTIVE");
        for (var view : List.of("one","many")) assertThat(service.get(99,"saved",view).items()).isEmpty();
        verifyNoInteractions(details);
    }

    @Test void cloudAndPdfItemsHaveNullDeviceFields() {
        pdf(4);
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException());
        var items = service.get(99,service.create(99,"紫藤折纸调度法").searchId(),"one").items();
        assertThat(items).extracting(RecallResultItem::kind).contains("IMAGE","PDF");
        assertThat(items).allSatisfy(item -> {
            assertThat(item.deviceId()).isNull();
            assertThat(item.deviceName()).isNull();
            assertThat(item.sourceStatus()).isNull();
        });
    }
    @Autowired AssetRepository assets;
    final float[] v={1,0};
    final Understanding u=new Understanding("晶石报错","IDE","蓝色","错误",List.of());
    final Instant now=Instant.parse("2030-12-01T00:00:00Z");
    final InMemoryRecallIndex index=new InMemoryRecallIndex();
    final com.li.lipicturecloud.mapper.DocumentMapper documents=mock(com.li.lipicturecloud.mapper.DocumentMapper.class);
    final PictureMapper pictures=mock(PictureMapper.class);
    final Map<Long,Picture> files=new HashMap<>();
    final PickModel picker=mock(PickModel.class);
    final RecallQuota quota=mock(RecallQuota.class);
    final AtomicReference<List<Long>> spaces=new AtomicReference<>(List.of(5L));
    final InMemoryRecallSearchStore store = new InMemoryRecallSearchStore();
    RecallSearchService service;
    long own;
    final IntentModel classifier = mock(IntentModel.class);
    final RecallJudgeRunner judge = mock(RecallJudgeRunner.class);
    final com.li.lipicturecloud.config.RecallProperties config = mock(com.li.lipicturecloud.config.RecallProperties.class);
    Executor intentExecutor = Runnable::run;

    RecallSearchService service(Executor executor,Duration timeout) {
        return new RecallSearchService(user -> new RecallScope(user,user==99?spaces.get():List.of(6L)),assets,index,new RecallVisibility(assets,pictures,documents),quota,
                texts -> List.of(v),picker,store,mock(ModelUsageService.class),Clock.fixed(now,ZoneOffset.UTC),executor,timeout,"flash",classifier,judge,intentExecutor,Runnable::run,config);
    }

    @BeforeEach void setup() {
        when(classifier.classify(anyString())).thenReturn(new IntentModel.Result(IntentModel.Intent.ONE,"flash",1,1));
        when(config.intentTimeout()).thenReturn(Duration.ofSeconds(1));
        when(config.judgeTimeout()).thenReturn(Duration.ofSeconds(25));
        when(config.judgeBatchSize()).thenReturn(20);
        when(config.manyPageSize()).thenReturn(12);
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
                new RecallVisibility(assets,pictures,documents), quota, embedding, picker, store, mock(ModelUsageService.class),
                Clock.fixed(now, ZoneOffset.UTC), Runnable::run, Duration.ofSeconds(1), "flash",classifier,judge,intentExecutor,Runnable::run,config);

        assertThatThrownBy(() -> service.create(99, "蓝色"))
                .isInstanceOf(com.li.lipicturecloud.exception.BusinessException.class)
                .hasMessage("绫页暂时连不上，请稍后再试");
        verify(quota).tryAcquire(RecallQuota.Kind.SEARCH, 99);
        verify(quota).release(RecallQuota.Kind.SEARCH, 99);
        assertThat(store.sessions).isEmpty();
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
        var next=service.create(99,"蓝色");assertThat(store.sessions.get(next.searchId()).rankedAssetIds()).containsExactly(own);
    }

    @Test void unreadyCandidatesAreExcludedAndCounted() {
        assets.upsertCloudPending(21,5,99,now,16,9);
        var s=service.create(99,"晶石");
        assertThat(s.pendingInScope()).isOne(); assertThat(store.sessions.get(s.searchId()).rankedAssetIds()).isEmpty();
        assertThat(service.get(99,s.searchId(),"one").note()).isEqualTo("没有找到");verifyNoInteractions(picker);
    }

    @Test void pickerFailureFallsBackToBoundedLiteralReasons() {
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException());
        var s=service.create(99,"晶石");
        assertThat(store.findPick(s.searchId()).orElseThrow().state()).isEqualTo(PickResult.State.FAILED);
        var result = service.get(99, s.searchId(), "one");
        assertThat(result.items().getFirst().reason()).contains("晶石");
        assertThat(result.note()).isEqualTo("绫页这次没来得及细看，先按相似度给你最接近的几张");
    }

    @Test void queuedPickerTimesOutWithoutBlockingPolling() throws Exception {
        var queue=new ArrayList<Runnable>();
        service=service(queue::add,Duration.ofMillis(25));
        var s=service.create(99,"晶石");
        for(int i=0;i<200 && store.findPick(s.searchId()).orElseThrow().state()==PickResult.State.RUNNING;i++) Thread.sleep(5);
        assertThat(store.findPick(s.searchId()).orElseThrow().state()).isEqualTo(PickResult.State.TIMED_OUT);
        queue.getFirst().run();
        assertThat(service.get(99,s.searchId(),"one").items()).hasSize(1);verifyNoInteractions(picker);
    }

    @Test void rechecksPermissionBeforeSendingAnyCandidateToModel() {
        var queue=new ArrayList<Runnable>();service=service(queue::add,Duration.ofSeconds(5));
        var s=service.create(99,"晶石");spaces.set(List.of());queue.getFirst().run();
        verifyNoInteractions(picker);assertThat(service.get(99,s.searchId(),"one").items()).isEmpty();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(IntentModel.Intent.class)
    void startsOnlySelectedViewThenStartsOtherOnce(IntentModel.Intent intent) {
        when(classifier.classify(anyString())).thenReturn(new IntentModel.Result(intent,"flash",1,1));
        var created = service.create(99,"晶石");
        boolean one = intent == IntentModel.Intent.ONE;
        assertThat(created.view()).isEqualTo(one ? "one" : "many");
        assertThat(store.findPick(created.searchId()).isPresent()).isEqualTo(one);
        verify(judge, times(one ? 0 : 1)).run(any());
        for(int i=0;i<2;i++) service.get(99,created.searchId(),one ? "MANY" : "ONE",0);
        verify(judge,times(1)).run(any());
        verify(picker,times(1)).pick(anyString(),anyList());
        verify(quota).tryAcquire(RecallQuota.Kind.SEARCH,99);
    }

    @Test void classificationFailureAndTimeoutDefaultToMany() {
        when(classifier.classify(anyString())).thenThrow(new IllegalStateException());
        assertThat(service.create(99,"图").view()).isEqualTo("many");
        intentExecutor = task -> {};
        when(config.intentTimeout()).thenReturn(Duration.ofMillis(20));
        assertThat(service(Runnable::run, Duration.ofSeconds(1)).create(99,"图").view()).isEqualTo("many");
    }

    String createMatches(int count) {
        for(int i=1;i<count;i++) ready(200+i,5);
        return service.create(99,"晶石").searchId();
    }
    void progress(String id, JudgeProgress.State state, int count, Instant updatedAt) {
        List<JudgeProgress.Match> matches = store.sessions.get(id).rankedAssetIds().stream().limit(count)
                .map(a->new JudgeProgress.Match(a,"理由")).toList();
        store.saveJudge(id,new JudgeProgress(state,1,0,0,matches,updatedAt));
    }
    @Test void pagesAcross26VisibleMatches() {
        String id=createMatches(26);
        progress(id,JudgeProgress.State.DONE,26,now);
        var first=service.get(99,id,"many",-1);
        assertThat(first.items()).hasSize(12);
        assertThat(first.shownCount()).isEqualTo(12);
        assertThat(first.totalCount()).isEqualTo(26);
        assertThat(first.hasMore()).isTrue();
        assertThat(first.done()).isTrue();
        var second=service.get(99,id,"many",12);
        assertThat(second.items()).hasSize(12);
        assertThat(second.shownCount()).isEqualTo(24);
        var last=service.get(99,id,"many",24);
        assertThat(last.items()).hasSize(2);
        assertThat(last.shownCount()).isEqualTo(26);
        assertThat(last.hasMore()).isFalse();
    }
    @Test void progressGrowsWithoutRepeatsAndCountsOnlyVisibleVersions() {
        String id=createMatches(15);
        progress(id,JudgeProgress.State.RUNNING,5,now);
        var first=service.get(99,id,"many",0);
        assertThat(first.items()).hasSize(5);
        assertThat(first.totalCount()).isNull();
        assertThat(first.done()).isFalse();
        assertThat(first.hasMore()).isTrue();
        progress(id,JudgeProgress.State.DONE,15,now);
        var rest=service.get(99,id,"many",5);
        assertThat(rest.items()).hasSize(10).doesNotContainAnyElementsOf(first.items());
        ready(21,5);
        assertThat(service.get(99,id,"many",0).totalCount()).isEqualTo(14);
        spaces.set(List.of());
        var empty=service.get(99,id,"many",0);
        assertThat(empty.totalCount()).isZero();
        assertThat(empty.items()).isEmpty();
        assertThat(empty.note()).isEqualTo("没有找到");
    }
    @Test void failedOrStaleJudgeReturnsPartialWithoutClaimingTotal() {
        String id=createMatches(7);
        for(var state:List.of(JudgeProgress.State.RUNNING,JudgeProgress.State.FAILED)) {
            progress(id,state,7,now.minusSeconds(61));
            var result=service.get(99,id,"many",0);
            assertThat(result.items()).hasSize(7);
            assertThat(result.totalCount()).isNull();
            assertThat(result.done()).isTrue();
            assertThat(result.note()).isEqualTo("绫页有一部分没看完，先给你看已经找到的");
        }
        assertThatThrownBy(()->service.get(99,id,"xyz",0)).isInstanceOf(com.li.lipicturecloud.exception.BusinessException.class);
    }
    @Test void hidesBatchReasonWhenAnUnmatchedInputHasBeenReplaced() {
        String id=createMatches(2);
        var ranked=store.sessions.get(id).rankedAssetIds();
        store.saveJudge(id,new JudgeProgress(JudgeProgress.State.DONE,1,0,0,
                List.of(new JudgeProgress.Match(ranked.getFirst(),"可能引用另一张图的文本")),now));
        var other=assets.findByIds(List.of(ranked.getLast())).getFirst();
        ready(other.pictureId(),5);
        var results=service.get(99,id,"many",0);
        assertThat(results.items()).hasSize(1);
        assertThat(results.items().getFirst().reason()).isEmpty();
    }

    @Test void staleStartMarkerAloneDoesNotKeepJudgementRunningForever() {
        String id=createMatches(1);
        var s=store.sessions.get(id);
        store.save(new RecallSearch(id,s.userId(),s.query(),now.minusSeconds(120),s.initialView(),
                s.rankedAssetIds(),s.hitTerms(),s.segmentOf(),0));
        store.tryStart(id,"judge");
        var result=service.get(99,id,"many",0);
        assertThat(result.done()).isTrue();
        assertThat(result.note()).contains("一部分没看完");
    }
    @Test void resumesAfterOriginalTwelfthMatchEvenWhenFirstIsReplaced() {
        String id=createMatches(26);
        progress(id,JudgeProgress.State.DONE,26,now);
        var first=service.get(99,id,"many",0);
        var ranked=store.sessions.get(id).rankedAssetIds();
        var firstAsset=assets.findByIds(List.of(ranked.getFirst())).getFirst();
        ready(firstAsset.pictureId(),5);
        var second=service.get(99,id,"many",first.nextCursor());
        assertThat(second.items().getFirst().assetId()).isEqualTo(ranked.get(12));
        assertThat(second.shownCount()).isEqualTo(23);
        assertThat(second.nextCursor()).isEqualTo(24);
        var last=service.get(99,id,"many",second.nextCursor());
        assertThat(last.items()).extracting(RecallResultItem::assetId).containsExactlyElementsOf(ranked.subList(24,26));
        assertThat(second.totalCount()).isEqualTo(25);
    }

    private List<Long> pdf(int... cluePages) {
        var doc=new com.li.lipicturecloud.model.entity.Document();
        doc.setId(7L); doc.setSpaceId(5L); doc.setName("开题报告.pdf");
        when(documents.selectByIds(anyCollection())).thenReturn(List.of(doc));
        var id=assets.createDocumentPending(7,5,99,doc.getName(),now);
        assets.claim(id,"pdf",now,now.plusSeconds(300));
        var drafts=new ArrayList<AssetRepository.SegmentDraft>();
        drafts.add(new AssetRepository.SegmentDraft(1,u,"pdfbox","text"));
        for(int n:cluePages) drafts.add(new AssetRepository.SegmentDraft(n,new Understanding("无关段落。".repeat(100)+"这里写有紫藤折纸调度法","","","",List.of()),"pdfbox","text"));
        var ids=assets.replaceSegmentsIfClaimed(id,"pdf",drafts).orElseThrow().segmentIds();
        for(int i=0;i<ids.size();i++) index.upsert(List.of(new IndexedSegment(ids.get(i),id,AssetOrigin.CLOUD,null,5L,now,
                RecallTerms.of(drafts.get(i).understanding().text()),v,v)));
        assets.markReady(id,"pdf");
        return ids;
    }

    @Test void onlyPdfCandidatesAreMarkedAsDocumentsForPicker() {
        pdf(4);
        service.create(99, "紫藤折纸调度法");
        ArgumentCaptor<List<PickModel.Candidate>> supplied = ArgumentCaptor.captor();
        verify(picker).pick(eq("紫藤折纸调度法"), supplied.capture());
        assertThat(supplied.getValue()).extracting(c -> c.understanding().summary(), PickModel.Candidate::document)
                .containsExactlyInAnyOrder(tuple("PDF 文档《开题报告.pdf》第 4 页", true), tuple("错误", false));
    }

    @Test void pdfCandidatesNoMatchUsesFixedNote() {
        pdf(4);
        when(picker.pick(anyString(), anyList())).thenReturn(new PickModel.Result(List.of(),
                "没有找到相符的内容，候选图片均为《海岸考察记录》相关的虚构文档页面", "flash", 2, 2));

        var result = service.get(99, service.create(99, "月球背面蓝莓育苗舱编号YK842").searchId(), "one");
        assertThat(result.items()).isEmpty();
        assertThat(result.note()).isEqualTo("没有找到");
    }

    @Test void pdfCandidatesWithPickDropModelNote() {
        pdf(4);
        when(picker.pick(anyString(), anyList())).thenReturn(new PickModel.Result(
                List.of(new PickModel.Pick(1, "原文提到紫藤折纸调度法")), "找到了这张图片", "flash", 2, 2));

        var result = service.get(99, service.create(99, "紫藤折纸调度法").searchId(), "one");
        assertThat(result.note()).isNull();
        assertThat(result.items()).singleElement().satisfies(item -> {
            assertThat(item.kind()).isEqualTo("PDF");
            assertThat(item.pages()).extracting(RecallResultItem.PageHit::pageNo).containsExactly(4);
            assertThat(item.pages().getFirst().evidence()).contains("紫藤折纸调度法");
            assertThat(item.reason()).isEqualTo("原文提到紫藤折纸调度法");
        });
    }

    @Test void bestPageIsReturnedWithOriginalEvidenceAndPickerLabel() {
        pdf(4);
        var item=service.get(99,service.create(99,"紫藤折纸调度法").searchId(),"one").items().getFirst();
        assertThat(item.kind()).isEqualTo("PDF");
        assertThat(item.thumbnailUrl()).isNull();
        assertThat(item.documentId()).isEqualTo(7L);
        assertThat(item.pages()).extracting(RecallResultItem.PageHit::pageNo).containsExactly(4);
        assertThat(item.pages().getFirst().evidence()).contains("紫藤折纸调度法");
        verify(picker).pick(anyString(),argThat(c -> {
            var candidate=c.getFirst().understanding();
            return candidate.summary().startsWith("PDF 文档《开题报告.pdf》第 4 页")
                    && candidate.text().substring(0,Math.min(300,candidate.text().length())).contains("紫藤折纸调度法");
        }));
    }
    @Test void bothPagesAreListedAndDocumentVisibilityIsRechecked() {
        pdf(2,5);
        var search=service.create(99,"紫藤折纸调度法");
        assertThat(service.get(99,search.searchId(),"one").items().getFirst().pages())
                .extracting(RecallResultItem.PageHit::pageNo).containsExactly(2,5);
        when(documents.selectByIds(anyCollection())).thenReturn(List.of());
        assertThat(service.get(99,search.searchId(),"one").items()).isEmpty();
        assertThat(service.get(98,service.create(98,"紫藤折纸调度法").searchId(),"one").items())
                .noneMatch(item->"PDF".equals(item.kind()));
    }
    @Test void imageResultsCarryNoPageNumbers() {
        var item=service.get(99,service.create(99,"晶石").searchId(),"one").items().getFirst();
        assertThat(item.kind()).isEqualTo("IMAGE");
        assertThat(item.pages()).isEmpty();
        assertThat(item.morePages()).isZero();
    }

    @Test void countsOtherMatchingPagesBeyondIndexLimit() {
        pdf(2,3,4,5,6,7,8);
        var result=service.get(99,service.create(99,"紫藤折纸调度法").searchId(),"one");
        var item=result.items().stream().filter(i -> "PDF".equals(i.kind())).findFirst().orElseThrow();
        assertThat(item.pages()).hasSize(5);
        assertThat(item.morePages()).isEqualTo(2);
    }

    @Test void sixthStrongLiteralPageIsShownEvenWhenFiveSemanticPagesRankHigher() {
        var segmentIds=pdf(2,3,4,5,6,7);
        var asset=assets.findByDocumentId(7L).orElseThrow();
        for(long id:segmentIds) index.upsert(List.of(new IndexedSegment(id,asset.id(),AssetOrigin.CLOUD,null,5L,now,Set.of(),v,v)));
        var last=segmentIds.getLast();
        var opposite=new float[]{-1,0};
        index.upsert(List.of(new IndexedSegment(last,asset.id(),AssetOrigin.CLOUD,null,5L,now,RecallTerms.of("紫藤折纸调度法"),opposite,opposite)));
        when(picker.pick(anyString(),anyList())).thenReturn(new PickModel.Result(
                List.of(new PickModel.Pick(1,"匹配"),new PickModel.Pick(2,"匹配")), "提示","flash",1,1));
        var again=service.get(99,service.create(99,"紫藤折纸调度法").searchId(),"one");
        var item=again.items().stream().filter(i -> "PDF".equals(i.kind())).findFirst().orElseThrow();
        assertThat(item.pages()).extracting(RecallResultItem.PageHit::pageNo).contains(7);
        assertThat(item.morePages()).isZero();
    }

    @Test void failedPickerStillShowsLiterallyMatchedPdfPages() {
        pdf(4);
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException("MODEL_UNAVAILABLE"));
        var result = service.get(99, service.create(99, "紫藤折纸调度法").searchId(), "one");
        var pdf = result.items().stream().filter(item -> "PDF".equals(item.kind())).toList();
        assertThat(pdf).hasSize(1);
        assertThat(pdf.getFirst().documentId()).isEqualTo(7L);
        assertThat(pdf.getFirst().pages()).extracting(RecallResultItem.PageHit::pageNo).containsExactly(4);
        assertThat(pdf.getFirst().pages().getFirst().evidence()).contains("紫藤折纸调度法");
        assertThat(pdf.getFirst().reason()).contains("命中");
        assertThat(result.note()).isEqualTo(RecallSearchService.FALLBACK_NOTE_WITH_DOCUMENTS).endsWith("几条结果");
    }

    @Test void failedPickerWithNothingLiteralDoesNotClaimNotFound() {
        pdf(4);
        files.remove(21L);
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException("MODEL_UNAVAILABLE"));
        var result = service.get(99, service.create(99, "土豆火星驾驶舱").searchId(), "one");
        verify(picker).pick(anyString(),anyList());
        assertThat(result.items()).isEmpty();
        assertThat(result.pickUnavailable()).isTrue();
        assertThat(result.note()).isEqualTo("绫页这次没来得及细看，也没找到字面上对得上的内容，可以稍后再试");
    }

    @Test void failedPickerDoesNotInventDocumentPagesForUnrelatedQuery() {
        pdf(4);
        when(picker.pick(anyString(),anyList())).thenThrow(new IllegalStateException("MODEL_UNAVAILABLE"));
        var result=service.get(99,service.create(99,"土豆火星驾驶舱").searchId(),"one");
        assertThat(result.items()).noneMatch(item -> "PDF".equals(item.kind()));
        assertThat(result.note()).isEqualTo(RecallSearchService.FALLBACK_NOTE);
    }

    private long textDoc(long documentId, String name, List<TextBlock> blocks) {
        var doc = new com.li.lipicturecloud.model.entity.Document();
        doc.setId(documentId); doc.setSpaceId(5L); doc.setName(name); doc.setFormat("DOCX");
        when(documents.selectByIds(anyCollection())).thenReturn(List.of(doc));
        long id = assets.createTextDocumentPending(documentId, 5, 99, name, now);
        assets.claim(id, "doc", now, now.plusSeconds(300));
        var drafts = TextChunks.drafts(blocks);
        var ids = assets.replaceSegmentsIfClaimed(id, "doc", drafts).orElseThrow().segmentIds();
        for (int i = 0; i < ids.size(); i++) index.upsert(List.of(new IndexedSegment(ids.get(i), id, AssetOrigin.CLOUD, null, 5L, now,
                RecallTerms.of(RecallDocuments.fullText(drafts.get(i).understanding())), v, v)));
        assets.markReady(id, "doc");
        return id;
    }
    static TextBlock th(int no, String text) { return new TextBlock(no, "h", 1, text); }
    static TextBlock tp(int no, String text) { return new TextBlock(no, "p", 0, text); }
    static final String FILLER = "无关的段落内容。".repeat(20);

    @Test void textHitShowsHeadingExactBlockAndOffset() {
        textDoc(70, "W1.docx", List.of(th(1, "现场记录"), tp(2, FILLER), tp(3, "上午检查。完成青松七号校准后读数稳定。"), tp(4, FILLER)));
        var item = service.get(99, service.create(99, "青松七号校准").searchId(), "one").items().getFirst();
        assertThat(item.kind()).isEqualTo("TEXT");
        assertThat(item.format()).isEqualTo("DOCX");
        assertThat(item.documentId()).isEqualTo(70L);
        assertThat(item.pages()).isEmpty();
        assertThat(item.sections()).singleElement().satisfies(s -> {
            assertThat(s.blockNo()).isEqualTo(3);
            assertThat(s.heading()).isEqualTo("现场记录");
            assertThat(s.exact()).isTrue();
            assertThat(s.offset()).isEqualTo("上午检查。完成".length());
            assertThat(s.length()).isEqualTo(6);
            assertThat(s.evidence()).contains("青松七号校准").doesNotContain("无关");
        });
    }

    @Test void twoBlocksInOneSegmentAreBothListed() {
        textDoc(73, "W.docx", List.of(th(1, "观测"), tp(2, "甲组 海盐标尺"), tp(3, "乙组 海盐标尺")));
        var item = service.get(99, service.create(99, "海盐标尺").searchId(), "one").items().getFirst();
        assertThat(item.sections()).extracting(RecallResultItem.SectionHit::blockNo, RecallResultItem.SectionHit::offset)
                .containsExactly(tuple(2, 3), tuple(3, 3));
    }

    @Test void wholePhraseBeatsScatteredWordsInTheSameSegment() {
        textDoc(74, "W.docx", List.of(tp(1, "青松 松七 七号 号校 校准"), tp(2, "现场完成青松七号校准")));
        var item = service.get(99, service.create(99, "青松七号校准").searchId(), "one").items().getFirst();
        assertThat(item.sections()).singleElement().satisfies(s -> {
            assertThat(s.blockNo()).isEqualTo(2);
            assertThat(s.evidence()).contains("青松七号校准");
        });
    }

    @Test void withoutLiteralTextTheSectionIsOnlyRelated() {
        textDoc(75, "W.docx", List.of(tp(1, "海边 标尺 读数")));
        var section = service.get(99, service.create(99, "海盐标尺").searchId(), "one").items().getFirst().sections().getFirst();
        assertThat(section.exact()).isFalse();
        assertThat(section.offset()).isZero();
        assertThat(section.length()).isZero();
    }

    @Test void morePositionsAreCountedBeyondTheFirstFiveSegments() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < 7; i++) { blocks.add(th(2 * i + 1, "第" + i + "节")); blocks.add(tp(2 * i + 2, "这里写到海盐标尺。")); }
        textDoc(76, "W.docx", blocks);
        var item = service.get(99, service.create(99, "海盐标尺").searchId(), "one").items().getFirst();
        assertThat(item.sections()).hasSize(5);
        assertThat(item.morePages()).isEqualTo(2);
    }

    @Test void twoHeadingsWithTheSamePhraseAreListedSeparately() {
        textDoc(71, "W2.docx", List.of(th(1, "第一轮观测"), tp(2, "甲组在东侧读取海盐标尺。"), th(3, "第二轮观测"), tp(4, "乙组在西侧架设海盐标尺。")));
        var item = service.get(99, service.create(99, "海盐标尺").searchId(), "one").items().getFirst();
        assertThat(item.sections()).extracting(RecallResultItem.SectionHit::blockNo, RecallResultItem.SectionHit::heading)
                .containsExactly(tuple(2, "第一轮观测"), tuple(4, "第二轮观测"));
        assertThat(item.sections().get(0).evidence()).contains("甲组");
        assertThat(item.sections().get(1).evidence()).contains("乙组");
    }

    @Test void documentWithoutHeadingsGetsNoInventedHeading() {
        textDoc(72, "W3.docx", List.of(tp(1, FILLER), tp(2, FILLER), tp(3, "最后一项是雾港灯标换岗。")));
        var section = service.get(99, service.create(99, "雾港灯标换岗").searchId(), "one").items().getFirst().sections().getFirst();
        assertThat(section.heading()).isEmpty();
        assertThat(section.blockNo()).isEqualTo(3);
    }

    @Test void textCandidatesAreLabelledAndFlaggedForPicker() {
        textDoc(70, "W1.docx", List.of(th(1, "现场记录"), tp(2, FILLER + "完成青松七号校准。")));
        service.create(99, "青松七号校准");
        ArgumentCaptor<List<PickModel.Candidate>> supplied = ArgumentCaptor.captor();
        verify(picker).pick(eq("青松七号校准"), supplied.capture());
        assertThat(supplied.getValue()).filteredOn(PickModel.Candidate::textDocument).singleElement().satisfies(c -> {
            assertThat(c.document()).isTrue();
            assertThat(c.understanding().summary()).isEqualTo("Word 文档《W1.docx》「现场记录」");
            assertThat(c.understanding().text().substring(0, 200)).contains("青松七号校准");   // 命中摘录放在最前
        });
    }

    @Test void textDocumentDisappearsWhenItsRowIsGone() {
        textDoc(70, "W1.docx", List.of(th(1, "现场记录"), tp(2, "完成青松七号校准。")));
        var search = service.create(99, "青松七号校准");
        when(documents.selectByIds(anyCollection())).thenReturn(List.of());
        assertThat(service.get(99, search.searchId(), "one").items()).noneMatch(i -> "TEXT".equals(i.kind()));
    }

    @Test void failedPickerStillShowsLiterallyMatchedTextWithDocumentNote() {
        textDoc(70, "W1.docx", List.of(th(1, "现场记录"), tp(2, "完成青松七号校准。")));
        when(picker.pick(anyString(), anyList())).thenThrow(new IllegalStateException("down"));
        var result = service.get(99, service.create(99, "青松七号校准").searchId(), "one");
        assertThat(result.items()).anyMatch(i -> "TEXT".equals(i.kind()) && i.sections().getFirst().blockNo() == 2);
        assertThat(result.note()).isEqualTo(RecallSearchService.FALLBACK_NOTE_WITH_DOCUMENTS);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1, 3})
    void onlyFirstTwentyEligibleSegmentsCanContributePositions(int lastHits) {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < 21; i++) {
            // 同一标题使 21 个候选字面得分相同。精确位置只按各段正文核实。
            blocks.add(th(blocks.size() + 1, "海盐标尺"));
            int hits = i < 6 ? 1 : i == 20 ? lastHits : 0;
            if (hits == 0) blocks.add(tp(blocks.size() + 1, "无关"));
            for (int j = 0; j < hits; j++) blocks.add(tp(blocks.size() + 1, "海盐标尺"));
        }
        long id = textDoc(77, "a.docx", blocks);
        var all = index.documentPageScores(new RecallScope(99, List.of(5L)), v, RecallTerms.of("海盐标尺"), Set.of(id));
        assertThat(PdfPageHits.eligible(all)).hasSize(21);
        var item = service.get(99, service.create(99, "海盐标尺").searchId(), "one").items().getFirst();
        assertThat(item.sections()).extracting(RecallResultItem.SectionHit::blockNo).containsExactly(2, 4, 6, 8, 10);
        assertThat(item.morePages()).isOne();
    }

    @Test void revokedAccessHidesExistingTextSearchAndFreshSearch() {
        textDoc(78, "a.docx", List.of(tp(1, "海盐标尺")));
        String existing = service.create(99, "海盐标尺").searchId();
        assertThat(service.get(99, existing, "one").items()).anyMatch(i -> "TEXT".equals(i.kind()));
        spaces.set(List.of());
        assertThat(service.get(99, existing, "one").items()).isEmpty();
        assertThat(service.get(99, service.create(99, "海盐标尺").searchId(), "one").items()).isEmpty();
    }

    private final DesktopContext desktop = new DesktopContext(99, 17);

    private KeepLookup privateMatch(long segment) {
        KeepLookup lookup = mock(KeepLookup.class);
        KeepLookup.Ticket ticket = mock(KeepLookup.Ticket.class);
        when(lookup.begin(anyString(), eq(desktop))).thenReturn(ticket);
        when(lookup.recall(ticket)).thenReturn(List.of(new KeepLookup.KeptRecord(
                77, 33, own, segment, "private-query", now, "private-note")));
        service.setKeepLookup(lookup);
        return lookup;
    }

    private KeepLookup privateMatch() {
        return privateMatch(assets.findSegment(own, 1).orElseThrow().id());
    }

    @Test void keptInBothViewsFirstPageOnly() {
        var lookup = privateMatch();
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        progress(id, JudgeProgress.State.DONE, 1, now);
        for (var view : List.of("one", "many")) {
            var plain = service.get(99, id, view, 0);
            var result = service.getForDesktop(desktop, id, view, 0);
            assertThat(result.withKept(null)).isEqualTo(plain);
            assertThat(result.kept()).singleElement().satisfies(k -> {
                assertThat(k.assetId()).isEqualTo(own);
                assertThat(k.queryText()).isEqualTo("private-query");
                assertThat(k.keptAt()).isEqualTo(now);
                assertThat(k.note()).isEqualTo("private-note");
                assertThat(k.thumbnailUrl()).isEqualTo("thumb21");
                assertThat(k.toString()).doesNotContain("private-");
            });
            assertThat(service.getForDesktop(desktop, id, view, 1).kept()).isNull();
        }
        verify(lookup, times(2)).begin(id, desktop);
        verify(lookup, times(2)).recall(any());
    }

    @Test void keptWhilePicking() {
        service = service(task -> {}, Duration.ofSeconds(5));
        privateMatch();
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        var result = service.getForDesktop(desktop, id, "one", 0);
        assertThat(result.done()).isFalse();
        assertThat(result.items()).isEmpty();
        assertThat(result.kept()).hasSize(1);
    }

    @Test void keptWhenItemsEmpty() {
        privateMatch();
        store.save(new RecallSearch("empty",99,"query",now,RecallSearch.View.ONE,List.of(),Map.of(),Map.of(),0));
        var plain = service.get(99, "empty", "one");
        var result = service.getForDesktop(desktop, "empty", "one", 0);
        assertThat(result.withKept(null)).isEqualTo(plain);
        assertThat(result.items()).isEmpty();
        assertThat(result.kept()).extracting(KeptItem::assetId).containsExactly(own);
    }

    @Test void webNeverTouchesKeepLookup() {
        var lookup = privateMatch();
        String web = service.create(99, "蓝色").searchId();
        assertThat(service.get(99, web, "one").kept()).isNull();
        verifyNoInteractions(lookup);
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        clearInvocations(lookup);
        assertThat(service.get(99, id, "many").kept()).isNull();
        assertThat(service.get(99, id, "one").kept()).isNull();
        verifyNoInteractions(lookup);
    }

    @Test void sameImageStaysInItems() {
        privateMatch();
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        var result = service.getForDesktop(desktop, id, "one", 0);
        assertThat(result.items()).extracting(RecallResultItem::assetId).containsExactly(own);
        assertThat(result.kept()).extracting(KeptItem::assetId).containsExactly(own);
    }

    @Test void staleSegmentIsNotUsedForDisplay() {
        privateMatch(-1);
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        var result = service.getForDesktop(desktop, id, "one", 0);
        assertThat(result.items()).hasSize(1);
        assertThat(result.kept()).isEmpty();
    }

    @Test void embedderCalledOnce() {
        RecallEmbedder embedding = mock(RecallEmbedder.class);
        when(embedding.embedAll(any())).thenReturn(List.of(v));
        service = new RecallSearchService(user -> new RecallScope(user, spaces.get()), assets, index,
                new RecallVisibility(assets, pictures, documents), quota, embedding, picker, store,
                mock(ModelUsageService.class), Clock.fixed(now, ZoneOffset.UTC), Runnable::run, Duration.ofSeconds(1),
                "flash", classifier, judge, intentExecutor, Runnable::run, config);
        var lookup = privateMatch();
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        service.getForDesktop(desktop, id, "one", 0);
        service.getForDesktop(desktop, id, "many", 0);
        verify(lookup).remember(id, desktop, v, RecallTerms.of("蓝色"));
        verify(embedding).embedAll(List.of("蓝色"));
        verifyNoMoreInteractions(embedding);
        verify(quota).tryAcquire(RecallQuota.Kind.SEARCH, 99);
    }

    @Test void noModelSeesKeepText() {
        privateMatch();
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        service.getForDesktop(desktop, id, "one", 0);
        service.getForDesktop(desktop, id, "many", 0);
        verify(classifier).classify("蓝色");
        verify(picker).pick(eq("蓝色"), argThat(c -> !c.toString().contains("private-")));
        verify(judge).run(argThat(s -> s.query().equals("蓝色") && !s.toString().contains("private-")));
        verifyNoMoreInteractions(classifier, picker, judge);
    }

    @Test void lookupExceptionsDoNotMaskOrdinaryResultsOrOwnership() {
        var lookup = privateMatch();
        doThrow(new IllegalStateException("private-note")).when(lookup).remember(any(), any(), any(), any());
        String id = service.createForDesktop(desktop, "蓝色").searchId();
        var plain = service.get(99, id, "one");
        when(lookup.begin(id, desktop)).thenThrow(new IllegalStateException("private-query"));
        assertThat(service.getForDesktop(desktop, id, "one", 0)).isEqualTo(plain.withKept(List.of()));
        assertThatThrownBy(() -> service.getForDesktop(new DesktopContext(101, 8), id, "one", 0))
                .hasMessage("不存在");
        verify(lookup, never()).recall(any());
    }
}
