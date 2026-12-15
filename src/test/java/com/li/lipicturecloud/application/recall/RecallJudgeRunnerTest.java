package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.domain.recall.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class RecallJudgeRunnerTest {
    private static final String QUERY = "private-test-query-812";
    final java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
    int failuresBeforeSuccess = 2;
    boolean assemblyFailure;

    final RecallProperties config = mock(RecallProperties.class);
    final RecallVisibility visibility = mock(RecallVisibility.class);
    final ModelUsageService usage = mock(ModelUsageService.class);
    final JudgeModel model = mock(JudgeModel.class);
    final List<JudgeProgress> updates = new CopyOnWriteArrayList<>();
    final InMemoryRecallSearchStore store = new InMemoryRecallSearchStore() {
        public void saveJudge(String id, JudgeProgress progress) {
            super.saveJudge(id, progress);
            updates.add(progress);
        }
    };
    final Instant now = Instant.parse("2026-12-01T00:00:00Z");
    final Set<Long> replaced = new HashSet<>();
    final Set<Integer> emptyBatches = new HashSet<>();
    int failedBatch = -1;
    final List<Integer> completed = new CopyOnWriteArrayList<>();
    final CountDownLatch thirdReturned = new CountDownLatch(1);
    boolean reverse;
    @BeforeEach void setup() {
        when(config.judgeBatchSize()).thenReturn(20);
        when(config.judgeMaxRank()).thenReturn(200);
        when(config.judgeParallel()).thenReturn(3);
        when(config.judgeTimeout()).thenReturn(Duration.ofSeconds(3));
        when(config.judgeModel()).thenReturn("flash");
        when(visibility.currentSegments(any(),any(),anyList())).thenAnswer(call -> {
            Map<Long, RecallVisibility.CurrentSegment> result = new HashMap<>();
            List<Long> ids = call.getArgument(2);
            if (assemblyFailure && ids.getFirst()==21L) throw new IllegalStateException(QUERY);
            for (long id : ids) if (!replaced.contains(id))
                result.put(id, new RecallVisibility.CurrentSegment(
                        new Understanding("" + id, "", "", "", List.of()), AssetKind.IMAGE));
            return result;
        });
        when(model.judge(anyString(),anyList())).thenAnswer(call -> {
            List<JudgeModel.Candidate> candidates = call.getArgument(1);
            int batch = (Integer.parseInt(candidates.getFirst().understanding().text())-1)/20+1;
            if (reverse && batch==1) assertThat(thirdReturned.await(2,TimeUnit.SECONDS)).isTrue();
            completed.add(batch);
            if (batch==3) thirdReturned.countDown();
            if (batch==failedBatch) {
                if (attempts.incrementAndGet() <= failuresBeforeSuccess)
                    throw new UnderstandingModel.RetryableException("RATE_LIMITED");
                return new JudgeModel.Result(List.of(new JudgeModel.Match(1,"一"),new JudgeModel.Match(2,"二"),
                        new JudgeModel.Match(3,"三")), "flash",1,2);
            }
            return new JudgeModel.Result(emptyBatches.contains(batch) ? List.of() :
                    List.of(new JudgeModel.Match(1,"命中")), "flash",1,2);
        });
    }
    JudgeProgress run(int count,Executor executor) {
        var ids = LongStream.rangeClosed(1,count).boxed().toList();
        var versions = ids.stream().collect(Collectors.toMap(id->id,id->id+1000));
        var search = new RecallSearch("x",1,QUERY,now,RecallSearch.View.MANY,ids,Map.of(),versions,0);
        new RecallJudgeRunner(visibility, user -> new RecallScope(user,List.of()), model,store,usage,
                Clock.fixed(now,ZoneOffset.UTC),executor,config).run(search);
        return updates.getLast();
    }
    @Test void stopsAfterTwoEmptyBatchesButIncludesEntirePaidWave() {
        emptyBatches.addAll(List.of(3,4));
        var result=run(200,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.DONE);
        assertThat(result.failedBatches()).isZero();
        assertThat(result.judgedBatches()).isEqualTo(6);
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,21L,81L,101L);
        assertThat(updates).extracting(JudgeProgress::judgedBatches).contains(3,6);
        assertThat(updates.stream().filter(p->p.judgedBatches()==3).findFirst().orElseThrow().matches()).hasSize(2);
        verify(usage,times(6)).recordSuccess(anyLong(),any(),any(),any(),anyString(),any(),any());
    }
    @Test void capsAtTwoHundredAndNeverSubmitsReplacedVersion() {
        replaced.add(1L);
        var result=run(211,Runnable::run);
        assertThat(result.judgedBatches()).isEqualTo(10);
        assertThat(result.matches()).hasSize(10);
        assertThat(result.matches().getFirst().assetId()).isEqualTo(2);
    }
    @Test void mergesInRankOrderEvenWhenThirdBatchFinishesFirst() {
        reverse=true;
        try(var pool=Executors.newFixedThreadPool(3)) {
            var result=run(41,pool);
            assertThat(completed.indexOf(3)).isLessThan(completed.indexOf(1));
            assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,21L,41L);
        }
    }
    @Test void successfulRetryPreservesBatchOrder() {
        failedBatch=2;
        failuresBeforeSuccess=1;
        var result=run(60,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.DONE);
        assertThat(result.failedBatches()).isZero();
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,21L,22L,23L,41L);
        verify(usage).recordFailure(anyLong(),any(),any(),any(),anyString(),any(),eq("RATE_LIMITED"));
    }

    @Test void exhaustedBatchContinuesUntilTwoSuccessfulEmptyBatches(org.springframework.boot.test.system.CapturedOutput output) {
        failedBatch=2;
        emptyBatches.addAll(List.of(3,4));
        var result=run(180,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.FAILED);
        assertThat(result.failedBatches()).isOne();
        assertThat(result.judgedBatches()).isEqualTo(6);
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,81L,101L);
        verify(usage,times(2)).recordFailure(anyLong(),any(),any(),any(),anyString(),any(),eq("RATE_LIMITED"));
        assertThat(output.getAll()).contains("recall_judge_batch_failed", "batch=2 attempt=1",
                "batch=2 attempt=2", "error=RetryableException code=RATE_LIMITED").doesNotContain(QUERY);
    }

    @Test void assemblyExceptionIsRetriedAndLaterBatchesContinue() {
        assemblyFailure=true;
        var result=run(80,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.FAILED);
        assertThat(result.failedBatches()).isOne();
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,41L,61L);
        verify(usage,times(2)).recordFailure(anyLong(),any(),any(),any(),anyString(),any(),eq("IllegalStateException"));
    }

    @Test void timeoutOnSecondBatchRecoversOnRetry() {
        when(config.judgeTimeout()).thenReturn(Duration.ofMillis(100));
        var submissions=new java.util.concurrent.atomic.AtomicInteger();
        List<Runnable> delayed=new CopyOnWriteArrayList<>();
        var result=run(60, task -> {
            if (submissions.incrementAndGet()==2) delayed.add(task);
            else task.run();
        });
        delayed.forEach(Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.DONE);
        assertThat(result.failedBatches()).isZero();
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,21L,41L);
        verify(usage).recordFailure(anyLong(),any(),any(),any(),anyString(),any(),eq("TIMEOUT"));
    }

    @Test void queuedBatchTimesOutAndCannotPublishLate() {
        when(config.judgeTimeout()).thenReturn(Duration.ofMillis(30));
        List<Runnable> tasks=new ArrayList<>();
        assertThat(run(1,tasks::add).state()).isEqualTo(JudgeProgress.State.FAILED);
        tasks.forEach(Runnable::run);
        verifyNoInteractions(model);
    }
    @Test void oldRedisProgressDefaultsToZeroFailedBatches() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var old = json.readValue("""
                {"state":"RUNNING","judgedBatches":3,"emptyRun":1,"matches":[],"updatedAt":"2026-12-01T00:00:00Z"}
                """, JudgeProgress.class);
        assertThat(old.failedBatches()).isZero();
    }

    @Test void judgeReceivesDocumentNameAndActualPageNumber() {
        Asset asset=mock(Asset.class);
        when(asset.kind()).thenReturn(AssetKind.PDF);
        var segment=new AssetSegment(1001,1,4,new Understanding("1","","","",List.of()),"pdfbox","text");
        var labeled=RecallCandidates.of(asset,"开题.pdf",segment,"");
        var image = new Understanding("2", "", "", "图片", List.of());
        doReturn(Map.of(1L, new RecallVisibility.CurrentSegment(labeled, AssetKind.PDF),
                2L, new RecallVisibility.CurrentSegment(image, AssetKind.IMAGE)))
                .when(visibility).currentSegments(any(), any(), anyList());

        run(2, Runnable::run);
        ArgumentCaptor<List<JudgeModel.Candidate>> supplied = ArgumentCaptor.captor();
        verify(model).judge(eq(QUERY), supplied.capture());
        assertThat(supplied.getValue()).extracting(c -> c.understanding().summary(), JudgeModel.Candidate::document)
                .containsExactly(tuple("PDF 文档《开题.pdf》第 4 页", true), tuple("图片", false));
    }
}
