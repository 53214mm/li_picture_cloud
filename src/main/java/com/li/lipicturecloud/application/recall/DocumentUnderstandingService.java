package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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

    private static final class QuotaExhausted extends RuntimeException { QuotaExhausted() { super(null, null, false, false); } }

    public void process(long id, String token) {
        Asset a = assets.findById(id).orElse(null);
        if (a == null || a.kind() != AssetKind.PDF || a.status() != AssetStatus.PROCESSING || !token.equals(a.claimToken())) return;
        long started = System.nanoTime();
        List<AssetRepository.SegmentDraft> drafts = new ArrayList<>();
        int[] rendered = {0}, rejected = {0};
        long[] heapMax = {heapUsed()};
        boolean completed;
        try {
            completed = pages.read(a, page -> {
                if (!assets.extendLease(id, token, clock.instant().plus(LEASE))) return false;   // 被删除或令牌失效：停
                if (page.jpeg() == null) {
                    drafts.add(new AssetRepository.SegmentDraft(page.pageNo(),
                            new Understanding(page.text(), "", "", "", List.of()), TEXT_MODEL, TEXT_PROMPT_VERSION));
                    return true;
                }
                rendered[0]++;
                heapMax[0] = Math.max(heapMax[0], heapUsed());
                if (!quota.tryAcquire(RecallQuota.Kind.UNDERSTAND, a.ownerUserId())) throw new QuotaExhausted();
                UnderstandingModel.Result r;
                try {
                    r = model.understand(page.jpeg());
                } catch (IllegalStateException modelRejected) {          // D-16：单页被拒，跳过这一页
                    rejected[0]++;
                    recordFailure(a, "MODEL_REJECTED");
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
            recordFailure(a, failure.code());
            return;
        } catch (RuntimeException failure) {
            retry(a, token, "SOURCE_ERROR");
            return;
        }
        if (!completed) return;
        if (drafts.isEmpty()) { assets.markFailed(id, token, "NO_CONTENT"); return; }
        if (!publish(a, token, drafts)) return;
        log.info("pdf_processed assetId={} pages={} rendered={} rejected={} ms={} heapMaxMb={}",
                id, drafts.size() + rejected[0], rendered[0], rejected[0],
                (System.nanoTime() - started) / 1_000_000, heapMax[0] / 1_048_576);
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
            List<float[]> vectors = embedder.embedAll(texts);                       // 每页两条，embedder 内部按 10 条分批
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
