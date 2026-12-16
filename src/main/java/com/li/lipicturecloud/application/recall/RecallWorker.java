package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetKind;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
public class RecallWorker implements SmartLifecycle {
    private final AssetRepository assets;
    private final AssetUnderstandingService service;
    private final DocumentUnderstandingService documents;
    private final AtomicBoolean pdfRunning = new AtomicBoolean();
    private final RecallIndex index;
    private final Clock clock;
    private final int workers;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService pool;
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicBoolean nudged = new AtomicBoolean();
    private volatile boolean active;

    public RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents, RecallIndex index, Clock clock,int workers) {
        this(assets,service,documents,index,clock,workers,Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("recall-scheduler").factory()),Executors.newFixedThreadPool(workers,
                Thread.ofPlatform().name("recall-worker-",1).factory()));
    }

    RecallWorker(AssetRepository assets, AssetUnderstandingService service, DocumentUnderstandingService documents, RecallIndex index, Clock clock,int workers,
                 ScheduledExecutorService scheduler,ExecutorService pool) {
        this.documents=documents; this.assets=assets; this.service=service; this.index=index; this.clock=clock;
        this.workers=workers; this.scheduler=scheduler; this.pool=pool;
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
            if (!pdfRunning.get()) {
                for (long id : assets.findDue(now,1,AssetKind.PDF)) {
                    if (dispatch(id, now, true)) { free--; break; }
                }
            }
            if (free > 0) for (long id : assets.findDue(now,free,AssetKind.IMAGE)) dispatch(id,now,false);
        } catch (RuntimeException e) {
            log.warn("recall_tick_failed error={}",e.getClass().getSimpleName());
        }
    }

    private boolean dispatch(long id, java.time.Instant now, boolean pdf) {
        String token = UUID.randomUUID().toString();
        if (!assets.claim(id,token,now,now.plusSeconds(300))) return false;
        running.incrementAndGet();
        if (pdf) pdfRunning.set(true);
        try {
            pool.execute(() -> {
                try {
                    if (pdf) documents.process(id,token);
                    else service.process(id,token);
                } catch (RuntimeException e) {
                    log.warn("recall_process_failed assetId={} error={}",id,e.getClass().getSimpleName());
                } finally { releaseSlot(pdf); }
            });
            return true;
        } catch (RejectedExecutionException stopped) {
            releaseSlot(pdf);
            assets.markRetry(id,token,"STOPPED",now);
            return false;
        }
    }

    private void releaseSlot(boolean pdf) {
        running.decrementAndGet();
        if (pdf) pdfRunning.set(false);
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
