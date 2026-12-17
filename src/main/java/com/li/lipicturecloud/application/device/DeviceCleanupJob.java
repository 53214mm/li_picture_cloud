package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.recall.RecallIndex;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.IntSupplier;

@Slf4j
@RequiredArgsConstructor
public final class DeviceCleanupJob implements AutoCloseable {
    public interface Segments {
        List<Long> page(long afterId, int limit);
        Set<Long> existing(List<Long> ids);
    }

    record Counts(int purgedSources, int staleRemoved, int pgOrphans, int missingInPg) {}
    private static final int PAGE_SIZE = 500;
    private static final int PAGE_LIMIT = 20;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final DeviceRepository devices;
    private final AssetRepository assets;
    private final DeviceAssetDeletionService deletion;
    private final RecallIndex index;
    private final Segments pg;
    private final Clock clock;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("device-cleanup").factory());
    private long pgCursor;
    private long readyCursor;

    public void start() {
        executor.schedule(this::runOnce, 2, TimeUnit.MINUTES);
        scheduleDaily();
    }

    static Instant nextRun(Instant now) {
        var next = now.atZone(SHANGHAI).with(LocalTime.of(4,30));
        return (now.isBefore(next.toInstant()) ? next : next.plusDays(1)).toInstant();
    }

    private void scheduleDaily() {
        Instant now = clock.instant();
        executor.schedule(() -> {
            try { runOnce(); }
            finally { if (!executor.isShutdown()) scheduleDaily(); }
        }, Duration.between(now,nextRun(now)).toNanos(), TimeUnit.NANOSECONDS);
    }

    Counts runOnce() {
        long start = System.nanoTime();
        var result = new Counts(attempt("purge", this::purgeRevoked), attempt("stale", this::removeStale),
                attempt("pg", this::removeOrphans), attempt("ready", this::countMissing));
        log.info("device_cleanup purgedSources={} staleRemoved={} pgOrphans={} missingInPg={} ms={}",
                result.purgedSources(), result.staleRemoved(), result.pgOrphans(), result.missingInPg(),
                (System.nanoTime()-start)/1_000_000);
        return result;
    }

    private int attempt(String stage, IntSupplier action) {
        try {
            return action.getAsInt();
        } catch (RuntimeException failure) {
            log.warn("device_cleanup_failed stage={} exception={}", stage, failure.getClass().getSimpleName());
            return 0;
        }
    }

    private int purgeRevoked() {
        int count = 0;
        for (long source : devices.revokedSourcesWithAssets(20)) {
            count += attempt("source", () -> {
                deletion.purgeSource(source);
                return 1;
            });
        }
        return count;
    }

    private int removeStale() {
        Instant cutoff = clock.instant().minus(Duration.ofHours(1));
        int count = 0;
        for (var ref : assets.staleDeviceProcessing(cutoff,500)) {
            count += attempt("processing", () -> assets.deleteStaleDeviceProcessing(
                    ref.assetId(), cutoff, index::removeSegments) ? 1 : 0);
        }
        return count;
    }

    // Advance only after a successful page. A partial page ends the sweep for this run.
    private int removeOrphans() {
        int removed = 0;
        for (int page = 0; page < PAGE_LIMIT; page++) {
            var ids = pg.page(pgCursor, PAGE_SIZE);
            if (!ids.isEmpty()) {
                var present = assets.existingSegmentIds(ids);
                var extra = ids.stream().filter(id -> !present.contains(id)).toList();
                if (!extra.isEmpty()) index.removeSegments(extra);
                removed += extra.size();
            }
            if (ids.size() < PAGE_SIZE) { pgCursor = 0; break; }
            pgCursor = ids.getLast();
        }
        return removed;
    }

    private int countMissing() {
        int missing = 0;
        for (int page = 0; page < PAGE_LIMIT; page++) {
            var ids = assets.readyDeviceSegmentIdsAfter(readyCursor, PAGE_SIZE);
            if (!ids.isEmpty()) missing += ids.size() - pg.existing(ids).size();
            if (ids.size() < PAGE_SIZE) { readyCursor = 0; break; }
            readyCursor = ids.getLast();
        }
        log.info("device_cleanup missing_in_pg={}", missing);
        return missing;
    }

    @Override public void close() { executor.shutdownNow(); }
}
