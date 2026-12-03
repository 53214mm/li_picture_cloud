package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.domain.airuntime.*;
import lombok.RequiredArgsConstructor;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

@RequiredArgsConstructor
public class RecallJudgeRunner {
    private final RecallVisibility visibility;
    private final RecallScopeResolver scopes;
    private final JudgeModel model;
    private final RecallSearchStore store;
    private final ModelUsageService usage;
    private final Clock clock;
    private final Executor batchExecutor;
    private final RecallProperties config;

    private record Batch(List<JudgeProgress.Match> matches, JudgeModel.Result usage) {}

    public void run(RecallSearch s) {
        var ranked = s.rankedAssetIds();
        int limit = Math.min(ranked.size(), config.judgeMaxRank());
        var matches = new ArrayList<JudgeProgress.Match>();
        int judged = 0;
        int emptyRun = 0;
        boolean stop = false;
        boolean failed = false;
        int size = config.judgeBatchSize();
        int total = Math.ceilDiv(limit, size);
        save(s, JudgeProgress.State.RUNNING, judged, emptyRun, matches);
        while (!stop && !failed && judged < total) {
            int wave = Math.min(config.judgeParallel(), total - judged);
            var futures = new ArrayList<CompletableFuture<Batch>>();
            for (int i = judged; i < judged + wave; i++) {
                var ids = ranked.subList(i * size, Math.min(limit, (i + 1) * size));
                try {
                    futures.add(CompletableFuture.supplyAsync(() -> judgeBatch(s, ids), batchExecutor)
                            .orTimeout(config.judgeTimeout().toMillis(), TimeUnit.MILLISECONDS));
                } catch (RejectedExecutionException busy) {
                    futures.add(CompletableFuture.failedFuture(busy));
                }
            }
            for (var future : futures) {
                try {
                    Batch batch = future.join();
                    matches.addAll(batch.matches());
                    emptyRun = batch.matches().isEmpty() ? emptyRun + 1 : 0;
                    if (emptyRun >= 2) stop = true;
                    var u = batch.usage();
                    if (u != null) usage.recordSuccess(s.userId(), ModelTask.RECALL_JUDGE, null, ModelProvider.DASHSCOPE,
                            u.model(), CostSource.PLATFORM, new ModelUsageSnapshot(u.inputTokens(), u.outputTokens(), null, null));
                } catch (CompletionException e) {
                    failed = true;
                    usage.recordFailure(s.userId(), ModelTask.RECALL_JUDGE, null, ModelProvider.DASHSCOPE,
                            config.judgeModel(), CostSource.PLATFORM, "JUDGE_FAILED");
                }
            }
            judged += wave;
            save(s, JudgeProgress.State.RUNNING, judged, emptyRun, matches);
        }
        save(s, failed ? JudgeProgress.State.FAILED : JudgeProgress.State.DONE, judged, emptyRun, matches);
    }

    private void save(RecallSearch s, JudgeProgress.State state, int judged, int emptyRun, List<JudgeProgress.Match> matches) {
        store.saveJudge(s.id(), new JudgeProgress(state, judged, emptyRun, List.copyOf(matches), clock.instant()));
    }

    private Batch judgeBatch(RecallSearch s, List<Long> ids) {
        var segments = visibility.currentSegments(s, scopes.resolve(s.userId()), ids);
        var candidates = new ArrayList<JudgeModel.Candidate>();
        var submitted = new ArrayList<Long>();
        for (long id : ids) {
            var segment = segments.get(id);
            if (segment == null) continue;
            submitted.add(id);
            candidates.add(new JudgeModel.Candidate(submitted.size(), segment.understanding()));
        }
        if (submitted.isEmpty()) return new Batch(List.of(), null);
        var result = model.judge(s.query(), candidates);
        var matches = new LinkedHashMap<Long, JudgeProgress.Match>();
        for (var match : result.matches()) {
            if (match.number() < 1 || match.number() > submitted.size()) continue;
            long id = submitted.get(match.number() - 1);
            matches.putIfAbsent(id, new JudgeProgress.Match(id, match.reason()));
        }
        return new Batch(List.copyOf(matches.values()), result);
    }
}
