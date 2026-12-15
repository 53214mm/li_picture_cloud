package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;

@Slf4j
@RequiredArgsConstructor
public class DocumentUnderstandingService {
    public static final String TEXT_MODEL = "pdfbox";
    public static final String TEXT_PROMPT_VERSION = "pdf-text-v1";
    // 每页生成两条向量，五页对应模型的一批十条输入。
    private static final int VECTOR_BATCH_SIZE = 10;
    private static final int PAGE_CALL_ATTEMPTS = 3;
    private static final int VECTOR_CALL_ATTEMPTS = 5;
    static final Duration LEASE = Duration.ofSeconds(300);

    private final AssetRepository assets;
    private final DocumentPages pages;
    private final UnderstandingModel model;
    private final RecallEmbedder embedder;
    private final RecallIndex index;
    private final RecallQuota quota;
    private final ModelUsageService usage;
    private final Clock clock;
    private final String modelName;
    private final Sleeper sleeper;

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    private static final class QuotaExhausted extends RuntimeException { QuotaExhausted() { super(null, null, false, false); } }

    public void process(long id, String token) {
        Asset a = assets.findById(id).orElse(null);
        if (a == null || a.kind() != AssetKind.PDF || a.status() != AssetStatus.PROCESSING || !token.equals(a.claimToken())) return;
        long started = System.nanoTime();
        List<AssetRepository.SegmentDraft> drafts = new ArrayList<>();
        int[] rendered = {0}, rejected = {0}, unreadable = {0};
        long[] heapMax = {heapUsed()};
        boolean completed;
        try {
            completed = pages.read(a, page -> {
                if (!assets.extendLease(id, token, clock.instant().plus(LEASE))) return false;   // 被删除或令牌失效：停
                heapMax[0] = Math.max(heapMax[0], heapUsed());
                if (page.unreadable()) {
                    unreadable[0]++;
                    log.warn("pdf_page_unreadable assetId={} page={} error={}",
                            id, page.pageNo(), page.imageError().getSimpleName());
                    return true;
                }
                if (page.jpeg() == null) {
                    drafts.add(new AssetRepository.SegmentDraft(page.pageNo(),
                            new Understanding(page.text(), "", "", "", List.of()), TEXT_MODEL, TEXT_PROMPT_VERSION));
                    return true;
                }
                rendered[0]++;
                if (!quota.tryAcquire(RecallQuota.Kind.UNDERSTAND, a.ownerUserId())) throw new QuotaExhausted();
                UnderstandingModel.Result r;
                try {
                    r = understandPage(a, token, page);
                    if (r == null) return false;
                } catch (IllegalStateException modelRejected) {          // D-16：单页被拒，跳过这一页
                    rejected[0]++;
                    return true;
                }
                usage.recordSuccess(a.ownerUserId(), ModelTask.RECALL_UNDERSTANDING, null, ModelProvider.DASHSCOPE,
                        r.model(), CostSource.PLATFORM, new ModelUsageSnapshot(r.inputTokens(), r.outputTokens(), 1, null));
                var u = r.understanding();
                if (u.text().isBlank() && u.summary().isBlank() && u.visual().isBlank() && u.app().isBlank() && u.keywords().isEmpty()) {
                    rejected[0]++;
                    return true;
                }
                drafts.add(new AssetRepository.SegmentDraft(page.pageNo(), u, r.model(), r.promptVersion()));
                return true;
            });
        } catch (QuotaExhausted q) {
            var next = clock.instant().atZone(ZoneId.of("Asia/Shanghai")).plusDays(1).with(LocalTime.of(0, 5));
            assets.deferForQuota(id, token, next.toInstant());
            return;
        } catch (PdfPageReader.InvalidPdfException invalid) {
            assets.markFailed(id, token, invalid.code());
            return;
        } catch (RecallImageSource.GoneException gone) {
            assets.markDeletingIfClaimed(id, token);
            return;
        } catch (UnderstandingModel.RetryableException failure) {
            retry(a, token, failure.code());
            return;
        } catch (RuntimeException failure) {
            retry(a, token, "SOURCE_ERROR");
            return;
        }
        if (!completed) return;
        if (drafts.isEmpty()) {
            assets.markFailed(id, token, unreadable[0] > 0 ? "UNREADABLE_IMAGE" : "NO_CONTENT");
            return;
        }
        if (!publish(a, token, drafts)) return;
        log.info("pdf_processed assetId={} pages={} rendered={} rejected={} unreadable={} ms={} heapMaxMb={}",
                id, drafts.size() + rejected[0] + unreadable[0], rendered[0], rejected[0], unreadable[0],
                (System.nanoTime() - started) / 1_000_000, heapMax[0] / 1_048_576);
    }

    /** 返回 null 表示等待期间丢失租约，调用方须停止读页。 */
    private UnderstandingModel.Result understandPage(Asset asset, String token, PdfPageReader.Page page) {
        for (int attempt = 1; ; attempt++) {
            try {
                return callModel(asset.id(), page);
            } catch (UnderstandingModel.RetryableException failure) {
                recordFailure(asset, failure.code());
                if (attempt == PAGE_CALL_ATTEMPTS || !waitBeforeRetry(attempt, "RATE_LIMITED".equals(failure.code()))) {
                    throw failure;
                }
                if (!assets.extendLease(asset.id(), token, clock.instant().plus(LEASE))) return null;
            } catch (IllegalStateException rejected) {
                recordFailure(asset, "MODEL_REJECTED");
                throw rejected;
            } catch (RuntimeException unexpected) {
                recordFailure(asset, "SOURCE_ERROR");
                throw unexpected;
            }
        }
    }

    private UnderstandingModel.Result callModel(long assetId, PdfPageReader.Page page) {
        long started = System.nanoTime();
        long outputTokens = -1;
        String code = "SOURCE_ERROR";
        try {
            var result = model.understandPdfPage(page.jpeg());
            outputTokens = result.outputTokens();
            code = "OK";
            return result;
        } catch (UnderstandingModel.RetryableException failure) {
            code = failure.code();
            outputTokens = failure.outputTokens();
            throw failure;
        } catch (IllegalStateException rejected) {
            code = "MODEL_REJECTED";
            throw rejected;
        } finally {
            log.info("pdf_page_model assetId={} page={} ms={} outTokens={} result={}",
                    assetId, page.pageNo(), (System.nanoTime() - started) / 1_000_000, outputTokens, code);
        }
    }

    private boolean waitBeforeRetry(int attempt, boolean rateLimited) {
        long seconds = rateLimited || attempt > 2 ? 10 : (attempt == 1 ? 2 : 6);
        try {
            sleeper.sleep(Duration.ofSeconds(seconds));
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static long heapUsed() { Runtime r = Runtime.getRuntime(); return r.totalMemory() - r.freeMemory(); }

    private boolean publish(Asset a, String token, List<AssetRepository.SegmentDraft> drafts) {
        long id = a.id();
        List<Long> staged = List.of();
        try {
            List<String> texts = new ArrayList<>();
            for (var d : drafts) {
                texts.add(PdfPageDocuments.describe(a.fileName(), d.pageNo(), d.understanding()));
                texts.add(RecallDocuments.textForVector(d.understanding()));
            }
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int offset = 0; offset < texts.size(); offset += VECTOR_BATCH_SIZE) {
                var batch = texts.subList(offset, Math.min(offset + VECTOR_BATCH_SIZE, texts.size()));
                if (!embedBatch(id, token, offset, batch, vectors)) return false;
            }
            var write = assets.replaceSegmentsIfClaimed(id, token, drafts);          // empty → return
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
            if (!assets.extendLease(id, token, clock.instant().plus(LEASE))) return false;
            long started = System.nanoTime();
            try {
                var batch = embedder.embedAll(texts);
                if (batch.size() != texts.size()) throw new IllegalStateException("incomplete embedding batch");
                vectors.addAll(batch);
                log.info("pdf_vector_batch assetId={} offset={} size={} attempt={} ms={} result=OK",
                        id, offset, texts.size(), attempt, (System.nanoTime() - started) / 1_000_000);
                return true;
            } catch (RestClientException failure) {
                int status = failure instanceof RestClientResponseException response ? response.getStatusCode().value() : 0;
                boolean transientFailure = status == 0
                        ? failure instanceof ResourceAccessException || failure.contains(IOException.class)
                        : status == 408 || status == 429 || status >= 500;
                log.warn("pdf_vector_batch assetId={} offset={} size={} attempt={} ms={} result={} httpStatus={}",
                        id, offset, texts.size(), attempt, (System.nanoTime() - started) / 1_000_000,
                        failure.getClass().getSimpleName(), status);
                if (!transientFailure || attempt == VECTOR_CALL_ATTEMPTS) {
                    assets.markFailed(id, token, "INDEX_ERROR");
                    return false;
                }
                if (!waitBeforeRetry(attempt, status == 429)) return false;
            } catch (RuntimeException invalidBatch) {
                log.warn("pdf_vector_batch assetId={} offset={} size={} attempt={} result={}",
                        id, offset, texts.size(), attempt, invalidBatch.getClass().getSimpleName());
                assets.markFailed(id, token, "INDEX_ERROR");
                return false;
            }
        }
    }

    private void retract(List<Long> segments) {
        if (segments.isEmpty()) return;
        try { index.removeSegments(segments); }
        catch (RuntimeException e) { log.warn("recall_pdf_cleanup_failed count={} error={}",segments.size(),e.getClass().getSimpleName()); }
    }

    private boolean retry(Asset a,String token,String code) {
        if (a.attempts() >= 3) return assets.markFailed(a.id(),token,code);
        Duration delay = Duration.ofMinutes(a.attempts() == 1 ? 1 : 5);
        return assets.markRetry(a.id(),token,code,clock.instant().plus(delay));
    }

    private void recordFailure(Asset a,String code) {
        usage.recordFailure(a.ownerUserId(),ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                modelName,CostSource.PLATFORM,code);
    }
}
