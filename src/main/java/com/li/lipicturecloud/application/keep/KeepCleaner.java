package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class KeepCleaner implements AutoCloseable {
    private final KeepRepository rows;
    private final KeepCleanupQueue queue;
    private final KeepIndex index;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("keep-cleanup").factory());
    private final AtomicBoolean queued=new AtomicBoolean();

    public KeepCleaner(KeepRepository rows,KeepCleanupQueue queue,KeepIndex index,PlatformTransactionManager manager,Clock clock) {
        this.rows=rows;
        this.queue=queue;
        this.index=index;
        this.clock=clock;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void start() { worker.scheduleWithFixedDelay(this::runOnce,1,1,TimeUnit.MINUTES); }
    public void wake() {
        if (!queued.compareAndSet(false,true)) return;
        try { worker.execute(() -> { queued.set(false); runOnce(); }); }
        catch (RejectedExecutionException stopped) { queued.set(false); }
    }
    void runOnce() {
        try {
            for (var row:queue.due(clock.instant(),500)) {
                try {
                    tx.executeWithoutResult(s -> {
                        if (rows.lockRev(row.keepId()).filter(rev -> rev==row.rev()).isPresent())
                            log.warn("keep_cleanup_current keepId={}",row.keepId());
                        else index.remove(row.keepId(),row.rev());
                        queue.done(row);
                    });
                } catch (RuntimeException failure) {
                    log.warn("keep_cleanup_retry exception={}",failure.getClass().getSimpleName());
                    long minutes=Math.min(60,1L << Math.min(6,queue.attempts(row)));
                    queue.retryLater(row,clock.instant().plusSeconds(60*minutes));
                    return;
                }
            }
        } catch (RuntimeException failure) {
            log.warn("keep_cleanup_failed exception={}",failure.getClass().getSimpleName());
        }
    }
    @Override public void close() { worker.shutdownNow(); }
}
