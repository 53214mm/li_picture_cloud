package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.domain.recall.*;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecallJudgeRunnerTest {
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
            Map<Long,AssetSegment> result = new HashMap<>();
            List<Long> ids = call.getArgument(2);
            for (long id : ids) if (!replaced.contains(id))
                result.put(id,new AssetSegment(id+1000,id,1,new Understanding(""+id,"","","",List.of()),"flash","v"));
            return result;
        });
        when(model.judge(anyString(),anyList())).thenAnswer(call -> {
            List<JudgeModel.Candidate> candidates = call.getArgument(1);
            int batch = (Integer.parseInt(candidates.getFirst().understanding().text())-1)/20+1;
            if (reverse && batch==1) assertThat(thirdReturned.await(2,TimeUnit.SECONDS)).isTrue();
            completed.add(batch);
            if (batch==3) thirdReturned.countDown();
            if (batch==failedBatch) throw new IllegalStateException();
            return new JudgeModel.Result(emptyBatches.contains(batch) ? List.of() :
                    List.of(new JudgeModel.Match(1,"命中")), "flash",1,2);
        });
    }
    JudgeProgress run(int count,Executor executor) {
        var ids = LongStream.rangeClosed(1,count).boxed().toList();
        var versions = ids.stream().collect(Collectors.toMap(id->id,id->id+1000));
        var search = new RecallSearch("x",1,"查",now,RecallSearch.View.MANY,ids,Map.of(),versions,0);
        new RecallJudgeRunner(visibility, user -> new RecallScope(user,List.of()), model,store,usage,
                Clock.fixed(now,ZoneOffset.UTC),executor,config).run(search);
        return updates.getLast();
    }
    @Test void stopsAfterTwoEmptyBatchesButIncludesEntirePaidWave() {
        emptyBatches.addAll(List.of(3,4));
        var result=run(200,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.DONE);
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
    @Test void retainsSuccessfulSiblingsAndStopsOnFailure() {
        failedBatch=2;
        var result=run(121,Runnable::run);
        assertThat(result.state()).isEqualTo(JudgeProgress.State.FAILED);
        assertThat(result.matches()).extracting(JudgeProgress.Match::assetId).containsExactly(1L,41L);
        verify(usage).recordFailure(anyLong(),any(),any(),any(),anyString(),any(),anyString());
    }
    @Test void queuedBatchTimesOutAndCannotPublishLate() {
        when(config.judgeTimeout()).thenReturn(Duration.ofMillis(30));
        List<Runnable> tasks=new ArrayList<>();
        assertThat(run(1,tasks::add).state()).isEqualTo(JudgeProgress.State.FAILED);
        tasks.forEach(Runnable::run);
        verifyNoInteractions(model);
    }
}
