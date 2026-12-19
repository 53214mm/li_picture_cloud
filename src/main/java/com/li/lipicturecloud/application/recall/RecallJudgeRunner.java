package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.AssetKind;
import lombok.RequiredArgsConstructor;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

@lombok.extern.slf4j.Slf4j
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
        int failedBatches = 0;
        int size = config.judgeBatchSize();
        int total = Math.ceilDiv(limit, size);
        save(s, JudgeProgress.State.RUNNING, judged, emptyRun, failedBatches, matches);
        while (!stop && judged < total) {
            int wave = Math.min(config.judgeParallel(), total - judged);
            var futures = new ArrayList<CompletableFuture<Batch>>();
            for (int i = judged; i < judged + wave; i++) {
                var ids = ranked.subList(i * size, Math.min(limit, (i + 1) * size));
                futures.add(submitWithRetry(s, ids, i + 1));
            }
            for (int i = 0; i < futures.size(); i++) {
                Batch batch;
                try {
                    batch = futures.get(i).join();
                } catch (CompletionException failure) {
                    failedBatches++;
                    logFailure(s, judged + i + 1, 2, failure);
                    continue;
                }
                matches.addAll(batch.matches());
                emptyRun = batch.matches().isEmpty() ? emptyRun + 1 : 0;
                if (emptyRun >= 2) stop = true;
                var u = batch.usage();
                if (u != null) usage.recordSuccess(s.userId(), ModelTask.RECALL_JUDGE, null, ModelProvider.DASHSCOPE,
                        u.model(), CostSource.PLATFORM, new ModelUsageSnapshot(u.inputTokens(), u.outputTokens(), null, null));
            }
            judged += wave;
            save(s, JudgeProgress.State.RUNNING, judged, emptyRun, failedBatches, matches);
        }
        save(s, failedBatches == 0 ? JudgeProgress.State.DONE : JudgeProgress.State.FAILED, judged, emptyRun, failedBatches, matches);
    }

    private void save(RecallSearch s, JudgeProgress.State state, int judged, int emptyRun, int failedBatches, List<JudgeProgress.Match> matches) {
        store.saveJudge(s.id(), new JudgeProgress(state, judged, emptyRun, failedBatches, List.copyOf(matches), clock.instant()));
    }

    private CompletableFuture<Batch> submitWithRetry(RecallSearch s, List<Long> ids, int batchNo) {
        // Recording a failure may do I/O. Keep it off CompletableFuture's shared timeout thread.
        return attempt(s, ids).exceptionallyComposeAsync(first -> {
            logFailure(s, batchNo, 1, first);
            return attempt(s, ids);
        });
    }

    private CompletableFuture<Batch> attempt(RecallSearch s, List<Long> ids) {
        try {
            return CompletableFuture.supplyAsync(() -> judgeBatch(s, ids), batchExecutor)
                    .orTimeout(config.judgeTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(busy);
        }
    }

    private void logFailure(RecallSearch s, int batchNo, int attemptNo, Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        String type = cause.getClass().getSimpleName();
        String code = cause instanceof TimeoutException ? "TIMEOUT" : type;
        if (cause instanceof UnderstandingModel.RetryableException retryable) {
            code = switch (retryable.code()) {
                case "RATE_LIMITED", "MODEL_5XX", "MODEL_UNAVAILABLE", "PARSE_ERROR" -> retryable.code();
                default -> "MODEL_ERROR";
            };
        }
        if (code.isEmpty() || code.length() > 64) code = "BATCH_ERROR";
        log.warn("recall_judge_batch_failed search={} batch={} attempt={} error={} code={}",
                s.id().substring(0, Math.min(8, s.id().length())), batchNo, attemptNo, type, code);
        usage.recordFailure(s.userId(), ModelTask.RECALL_JUDGE, null, ModelProvider.DASHSCOPE,
                config.judgeModel(), CostSource.PLATFORM, code);
    }

    private Batch judgeBatch(RecallSearch s, List<Long> ids) {
        var segments = visibility.currentSegments(s, scopes.resolve(s.userId()), ids);
        var candidates = new ArrayList<JudgeModel.Candidate>();
        var submitted = new ArrayList<Long>();
        for (long id : ids) {
            var segment = segments.get(id);
            if (segment == null) continue;
            submitted.add(id);
            candidates.add(new JudgeModel.Candidate(submitted.size(), segment.understanding(),
                    segment.kind() != AssetKind.IMAGE, segment.kind() == AssetKind.TEXT));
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
