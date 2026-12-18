package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;

@Slf4j
public class DocumentUnderstandingService {
    public static final String TEXT_MODEL = "pdfbox";
    public static final String TEXT_PROMPT_VERSION = "pdf-text-v1";
    private static final int PAGE_CALL_ATTEMPTS = 3;
    static final Duration LEASE = Duration.ofSeconds(300);

    private final AssetRepository assets;
    private final DocumentPages pages;
    private final UnderstandingModel model;
    private final RecallQuota quota;
    private final ModelUsageService usage;
    private final Clock clock;
    private final String modelName;
    private final SegmentPublisher publisher;

    public DocumentUnderstandingService(AssetRepository assets, DocumentPages pages, UnderstandingModel model,
                                        RecallEmbedder embedder, RecallIndex index, RecallQuota quota,
                                        ModelUsageService usage, Clock clock, String modelName, Sleeper sleeper) {
        this.assets = assets;
        this.pages = pages;
        this.model = model;
        this.quota = quota;
        this.usage = usage;
        this.clock = clock;
        this.modelName = modelName;
        this.publisher = new SegmentPublisher(assets, embedder, index, clock, sleeper, "pdf");
    }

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
            publisher.retry(a, token, failure.code());
            return;
        } catch (RuntimeException failure) {
            publisher.retry(a, token, "SOURCE_ERROR");
            return;
        }
        if (!completed) return;
        if (drafts.isEmpty()) {
            assets.markFailed(id, token, unreadable[0] > 0 ? "UNREADABLE_IMAGE" : "NO_CONTENT");
            return;
        }
        var descriptions = drafts.stream().map(d -> PdfPageDocuments.describe(a.fileName(), d.pageNo(), d.understanding())).toList();
        if (!publisher.publish(a, token, drafts, descriptions)) return;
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
                if (attempt == PAGE_CALL_ATTEMPTS || !publisher.waitBeforeRetry(attempt, "RATE_LIMITED".equals(failure.code()))) {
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

    private static long heapUsed() { Runtime r = Runtime.getRuntime(); return r.totalMemory() - r.freeMemory(); }

    private void recordFailure(Asset a,String code) {
        usage.recordFailure(a.ownerUserId(),ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                modelName,CostSource.PLATFORM,code);
    }
}
