package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 文档类素材的收尾：分批向量 → 写段 → 写 PG → 标 READY；失败按需求022 D-16、D-25 重试或标失败。
 *  需求038 T5 从 DocumentUnderstandingService 原样抽出，供 PDF 和文本文档共用。 */
@Slf4j
final class SegmentPublisher {
    // 每段两条向量，五段对应模型的一批十条输入。
    private static final int VECTOR_BATCH_SIZE = 10;
    private static final int VECTOR_CALL_ATTEMPTS = 5;

    private final AssetRepository assets;
    private final RecallEmbedder embedder;
    private final RecallIndex index;
    private final Clock clock;
    private final DocumentUnderstandingService.Sleeper sleeper;
    private final String logPrefix;

    SegmentPublisher(AssetRepository assets, RecallEmbedder embedder, RecallIndex index, Clock clock,
                     DocumentUnderstandingService.Sleeper sleeper, String logPrefix) {
        this.assets = assets;
        this.embedder = embedder;
        this.index = index;
        this.clock = clock;
        this.sleeper = sleeper;
        this.logPrefix = logPrefix;
    }

    /** descriptions 与 drafts 同序，是每段 desc 向量的输入。返回 true 表示已标 READY。 */
    boolean publish(Asset a, String token, List<AssetRepository.SegmentDraft> drafts, List<String> descriptions) {
        long id = a.id();
        List<Long> staged = List.of();
        try {
            List<String> texts = new ArrayList<>();
            for (int i = 0; i < drafts.size(); i++) {
                texts.add(descriptions.get(i));
                texts.add(RecallDocuments.textForVector(drafts.get(i).understanding()));
            }
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int offset = 0; offset < texts.size(); offset += VECTOR_BATCH_SIZE) {
                var batch = texts.subList(offset, Math.min(offset + VECTOR_BATCH_SIZE, texts.size()));
                if (!embedBatch(id, token, offset, batch, vectors)) return false;
            }
            var write = assets.replaceSegmentsIfClaimed(id, token, drafts);
            if (write.isEmpty()) return false;
            staged = write.get().segmentIds();
            index.removeSegments(write.get().replacedSegmentIds());
            List<IndexedSegment> rows = new ArrayList<>();
            for (int i = 0; i < drafts.size(); i++) {
                var u = drafts.get(i).understanding();
                rows.add(new IndexedSegment(staged.get(i), id, AssetOrigin.CLOUD, null, a.spaceId(), a.capturedAt(),
                        RecallTerms.of(RecallDocuments.fullText(u)), vectors.get(2 * i), vectors.get(2 * i + 1)));
            }
            index.upsert(rows);
            if (assets.markReady(id, token)) return true;
            retract(staged);
            return false;
        } catch (RuntimeException failure) {
            boolean released = retry(a, token, failure instanceof org.springframework.dao.DataAccessException ? "DB_ERROR" : "INDEX_ERROR");
            if (!staged.isEmpty()) {
                if (released) retract(staged);
                else {
                    Set<Long> ready = assets.existingReadySegments(staged);
                    retract(staged.stream().filter(idToCheck -> !ready.contains(idToCheck)).toList());
                }
            }
            return false;
        }
    }

    private boolean embedBatch(long id, String token, int offset, List<String> texts, List<float[]> vectors) {
        for (int attempt = 1; ; attempt++) {
            if (!assets.extendLease(id, token, clock.instant().plus(DocumentUnderstandingService.LEASE))) return false;
            long started = System.nanoTime();
            try {
                var batch = embedder.embedAll(texts);
                if (batch.size() != texts.size()) throw new IllegalStateException("incomplete embedding batch");
                vectors.addAll(batch);
                log.info("{}_vector_batch assetId={} offset={} size={} attempt={} ms={} result=OK",
                        logPrefix, id, offset, texts.size(), attempt, (System.nanoTime() - started) / 1_000_000);
                return true;
            } catch (RestClientException failure) {
                int status = failure instanceof RestClientResponseException response ? response.getStatusCode().value() : 0;
                boolean transientFailure = status == 0
                        ? failure instanceof ResourceAccessException || failure.contains(IOException.class)
                        : status == 408 || status == 429 || status >= 500;
                log.warn("{}_vector_batch assetId={} offset={} size={} attempt={} ms={} result={} httpStatus={}",
                        logPrefix, id, offset, texts.size(), attempt, (System.nanoTime() - started) / 1_000_000,
                        failure.getClass().getSimpleName(), status);
                if (!transientFailure || attempt == VECTOR_CALL_ATTEMPTS) {
                    assets.markFailed(id, token, "INDEX_ERROR");
                    return false;
                }
                if (!waitBeforeRetry(attempt, status == 429)) return false;
            } catch (RuntimeException invalidBatch) {
                log.warn("{}_vector_batch assetId={} offset={} size={} attempt={} result={}",
                        logPrefix, id, offset, texts.size(), attempt, invalidBatch.getClass().getSimpleName());
                assets.markFailed(id, token, "INDEX_ERROR");
                return false;
            }
        }
    }

    boolean waitBeforeRetry(int attempt, boolean rateLimited) {
        long seconds = rateLimited || attempt > 2 ? 10 : (attempt == 1 ? 2 : 6);
        try {
            sleeper.sleep(Duration.ofSeconds(seconds));
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void retract(List<Long> segments) {
        if (segments.isEmpty()) return;
        try { index.removeSegments(segments); }
        catch (RuntimeException e) { log.warn("recall_{}_cleanup_failed count={} error={}", logPrefix, segments.size(), e.getClass().getSimpleName()); }
    }

    boolean retry(Asset a, String token, String code) {
        if (a.attempts() >= 3) return assets.markFailed(a.id(), token, code);
        Duration delay = Duration.ofMinutes(a.attempts() == 1 ? 1 : 5);
        return assets.markRetry(a.id(), token, code, clock.instant().plus(delay));
    }
}
