package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetKind;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
public class RecallWorker implements SmartLifecycle {
    private final AssetRepository assets;
    private final AssetUnderstandingService service;
    private final DocumentUnderstandingService documents;
    private final AtomicBoolean documentRunning = new AtomicBoolean();
    private final RecallIndex index;
    private final Clock clock;
    private final int workers;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService pool;
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicBoolean nudged = new AtomicBoolean();
    private volatile boolean active;

    private volatile Lane lastDocument = Lane.TEXT;    // 上次领的文档种类；初始为 TEXT，所以先看 PDF（需求038 D-20）
    private final TextDocumentIndexService texts;     // 为 null 时不领取文本文档（旧构造，测试用）
    enum Lane { IMAGE, PDF, TEXT }

    public RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents,
                        RecallIndex index, Clock clock, int workers) {
        this(assets, service, documents, null, index, clock, workers);
    }
    public RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents,
                        TextDocumentIndexService texts, RecallIndex index, Clock clock, int workers) {
        this(assets, service, documents, texts, index, clock, workers, Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("recall-scheduler").factory()), Executors.newFixedThreadPool(workers,
                Thread.ofPlatform().name("recall-worker-", 1).factory()));
    }
    RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents,
                 RecallIndex index, Clock clock, int workers, ScheduledExecutorService scheduler, ExecutorService pool) {
        this(assets, service, documents, null, index, clock, workers, scheduler, pool);
    }
    RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents,
                 TextDocumentIndexService texts, RecallIndex index, Clock clock, int workers,
                 ScheduledExecutorService scheduler, ExecutorService pool) {
        this.documents = documents; this.texts = texts; this.assets = assets; this.service = service; this.index = index;
        this.clock = clock; this.workers = workers; this.scheduler = scheduler; this.pool = pool;
    }

    @Override public boolean isRunning() { return active; }

    @Override public synchronized void start() {
        if (active) return;
        active=true;
        scheduler.scheduleWithFixedDelay(this::tick,0,5,TimeUnit.SECONDS);
    }

    public void nudge() {
        if (!active || !nudged.compareAndSet(false,true)) return;
        try {
            scheduler.execute(() -> { nudged.set(false); tick(); });
        } catch (RejectedExecutionException stopped) { nudged.set(false); }
    }

    void tick() {
        try {
            var now=clock.instant();
            assets.releaseExpiredLeases(now);
            for (long id : assets.findDeleting(20)) {
                try {
                    assets.deleteIfDeleting(id, () -> index.removeByAsset(id));
                } catch (RuntimeException e) {
                    log.warn("recall_cleanup_failed assetId={} error={}",id,e.getClass().getSimpleName());
                }
            }
            int free=workers-running.get();
            if (free <= 0) return;
            // 文档通道：同一时间只处理 1 份 PDF 或文本文档（需求022 D-04、需求038 D-12、D-20）。
            // 两种轮流：先看上次没领的那种；它没有待办或领取被抢，再看另一种。
            if (!documentRunning.get()) {
                List<Lane> order = texts == null ? List.of(Lane.PDF)
                        : lastDocument == Lane.TEXT ? List.of(Lane.PDF, Lane.TEXT) : List.of(Lane.TEXT, Lane.PDF);
                lanes:
                for (Lane lane : order) {
                    for (long id : assets.findDue(now, 1, lane == Lane.PDF ? AssetKind.PDF : AssetKind.TEXT)) {
                        if (dispatch(id, now, lane)) { free--; lastDocument = lane; break lanes; }
                    }
                }
            }
            if (free > 0) for (long id : assets.findDue(now, free, AssetKind.IMAGE)) dispatch(id, now, Lane.IMAGE);
        } catch (RuntimeException e) {
            log.warn("recall_tick_failed error={}",e.getClass().getSimpleName());
        }
    }

    private boolean dispatch(long id, java.time.Instant now, Lane lane) {
        boolean document = lane != Lane.IMAGE;
        String token = UUID.randomUUID().toString();
        if (!assets.claim(id, token, now, now.plusSeconds(300))) return false;
        running.incrementAndGet();
        if (document) documentRunning.set(true);
        try {
            pool.execute(() -> {
                try {
                    switch (lane) {
                        case PDF -> documents.process(id, token);
                        case TEXT -> texts.process(id, token);
                        case IMAGE -> service.process(id, token);
                    }
                } catch (RuntimeException e) {
                    log.warn("recall_process_failed assetId={} error={}", id, e.getClass().getSimpleName());
                } finally { releaseSlot(document); }
            });
            return true;
        } catch (RejectedExecutionException stopped) {
            releaseSlot(document);
            assets.markRetry(id, token, "STOPPED", now);
            return false;
        }
    }

    private void releaseSlot(boolean document) {
        running.decrementAndGet();
        if (document) documentRunning.set(false);
    }

    @Override public synchronized void stop() {
        active=false;
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(3,TimeUnit.SECONDS)) scheduler.shutdownNow();
            pool.shutdown();
            if (!pool.awaitTermination(7,TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow(); Thread.currentThread().interrupt();
        }
    }
}
