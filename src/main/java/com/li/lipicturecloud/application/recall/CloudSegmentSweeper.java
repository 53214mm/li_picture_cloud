package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 云端段先在 MySQL 提交，再写入 PG。只回收 MySQL 已不存在的段，不能按 READY 状态判断。 */
@Slf4j
@RequiredArgsConstructor
public final class CloudSegmentSweeper implements AutoCloseable {
    public interface Segments {
        List<Long> page(long afterId, int limit);
    }

    static final int PAGE = 500;
    private static final int SMALL_REMAINDER = 20;
    private final Segments pg;
    private final AssetRepository assets;
    private final RecallIndex index;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("cloud-segment-sweep").factory());
    private long cursor;
    private boolean matched;
    private boolean started;

    public synchronized void start() {
        if (!started) {
            started = true;
            schedule(1);
        }
    }

    private synchronized void schedule(int minutes) {
        if (!worker.isShutdown()) {
            worker.schedule(() -> schedule(delayMinutes(runOnce())), minutes, TimeUnit.MINUTES);
        }
    }

    static int delayMinutes(boolean done) { return done ? 60 : 10; }

    @Override public synchronized void close() { worker.shutdownNow(); }

    private boolean stopped() { return worker.isShutdown() || Thread.currentThread().isInterrupted(); }

    boolean runOnce() {
        long start = System.nanoTime(), scanned = 0, removed = 0;
        boolean done = false;
        String warning = null;
        try {
            // 调用方的旧快照可能看不到刚发布的段。
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException();
            while (!stopped()) {
                var ids = pg.page(cursor, PAGE);
                if (stopped()) break;
                scanned += ids.size();
                Set<Long> alive = ids.isEmpty() ? Set.of() : assets.existingSegmentIds(ids);
                if (stopped()) break;

                // 每轮都先验证两库有交集。前几页全失效时只探查，不缓存或提前删除这些页。
                if (!matched && !alive.isEmpty()) {
                    matched = true;
                    if (cursor != 0) {
                        cursor = 0;
                        scanned = 0;
                        continue;
                    }
                }
                if (matched || (cursor == 0 && ids.size() <= SMALL_REMAINDER)) {
                    var dead = ids.stream().filter(id -> !alive.contains(id)).toList();
                    if (!dead.isEmpty()) {
                        if (stopped()) break;
                        index.removeSegments(dead);
                        removed += dead.size();
                    }
                } else if (ids.size() < PAGE) {
                    warning = "NO_MATCH";
                }

                if (ids.size() < PAGE) {
                    cursor = 0;
                    matched = false;
                    done = true;
                    break;
                }
                cursor = ids.getLast();
            }
        } catch (RuntimeException failure) {
            warning = failure.getClass().getSimpleName();
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        if (warning == null) log.info("cloud_segment_sweep scanned={} removed={} done={} ms={}", scanned, removed, done, ms);
        else log.warn("cloud_segment_sweep scanned={} removed={} done={} ms={} reason={}", scanned, removed, done, ms, warning);
        return done;
    }
}
