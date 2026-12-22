package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.application.recall.RecallEmbedder;
import com.li.lipicturecloud.application.recall.RecallTerms;
import com.li.lipicturecloud.domain.keep.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static com.li.lipicturecloud.application.keep.KeepRepairStore.END;
import static com.li.lipicturecloud.application.keep.KeepRepairStore.Scan.*;

@Slf4j
public final class KeepRepairJob implements AutoCloseable {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int PAGE = 500, PAGES = 20;
    private final KeepRepository rows;
    private final KeepCleanupQueue queue;
    private final KeepRepairStore store;
    private final KeepIndex pg;
    private final RecallEmbedder embedder;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int limit;
    private final Duration age;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("keep-repair").factory());

    public KeepRepairJob(KeepRepository rows, KeepCleanupQueue queue, KeepRepairStore store, KeepIndex pg,
                         RecallEmbedder embedder, PlatformTransactionManager manager, Clock clock, int limit, Duration age) {
        this.rows = rows;
        this.queue = queue;
        this.store = store;
        this.pg = pg;
        this.embedder = embedder;
        this.clock = clock;
        this.limit = Math.min(50,limit);
        this.age = age;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void start() { worker.schedule(this::tick,3,TimeUnit.MINUTES); }

    private void tick() {
        boolean done = runOnce();
        Instant now = clock.instant();
        if (!worker.isShutdown()) {
            worker.schedule(this::tick,Duration.between(now,nextRun(now,done)).toMillis(),TimeUnit.MILLISECONDS);
        }
    }

    static Instant nextRun(Instant now, boolean done) {
        if (!done) return now.plusSeconds(600);
        var daily = now.atZone(SHANGHAI).with(LocalTime.of(4,40));
        return daily.toInstant().isAfter(now) ? daily.toInstant() : daily.plusDays(1).toInstant();
    }

    @Override public void close() { worker.shutdownNow(); }

    public boolean runOnce() {
        var pass = new Pass();
        boolean wrapped = false;
        try {
            wrapped = pass.run();
        } catch (RuntimeException failure) {
            // Do not checkpoint a partially processed page. PG operations on a version are idempotent.
            pass.deferred++;
        }
        log.info("keep_repair removed={} rebuilt={} orphan={} deferred={} wrapped={}",
                pass.removed,pass.rebuilt,pass.orphan,pass.deferred,wrapped ? 1 : 0);
        return wrapped;
    }

    private static KeepRow key(Keep k) { return new KeepRow(k.id(),k.rev()); }
    private static class RowBusy extends RuntimeException {}

    private final class Pass {
        int removed, rebuilt, orphan, deferred, attempts;

        boolean run() {
            var cursors = store.cursors();
            if (END.equals(cursors.get(STALE)) && END.equals(cursors.get(MISSING))) {
                store.startNextRound();
                cursors = Map.of();
            }
            boolean swept = sweep(cursors.get(STALE));
            boolean filled = fill(cursors.get(MISSING));
            for (var k : rows.withoutAsset(PAGE)) {
                locked(k.id(), rev -> {
                    if (rev.filter(v -> v == k.rev()).isPresent() && store.orphan(k) && rows.delete(k.id(),k.rev()) == 1) {
                        queue.add(List.of(key(k)));
                        orphan++;
                    }
                });
            }
            Instant now = clock.instant();
            store.expire(now.minus(Duration.ofDays(3)),LocalDate.ofInstant(now,SHANGHAI).minusDays(7));
            return swept && filled;
        }

        // Only a MySQL row-lock timeout can be skipped. A PG lock failure must stop this page.
        void locked(long id, Consumer<Optional<Long>> work) {
            try {
                tx.executeWithoutResult(s -> {
                    Optional<Long> rev;
                    try { rev = rows.lockRev(id); }
                    catch (CannotAcquireLockException timeout) { throw new RowBusy(); }
                    work.accept(rev);
                });
            } catch (RowBusy busy) {
                deferred++;
            }
        }

        boolean sweep(KeepRow after) {
            if (END.equals(after)) return true;
            for (int i=0; i<PAGES; i++) {
                var page = pg.pageOlderThan(after,PAGE,age);
                var live = rows.revs(page.stream().map(KeepRow::keepId).toList());
                for (var k : page) {
                    if (Objects.equals(live.get(k.keepId()),k.rev())) continue;
                    locked(k.keepId(), rev -> {
                        if (rev.filter(v -> v == k.rev()).isEmpty()) removed += pg.remove(k.keepId(),k.rev());
                    });
                }
                after = page.size() < PAGE ? END : page.getLast();
                store.advance(STALE,after);
                if (END.equals(after)) return true;
            }
            return false;
        }

        boolean fill(KeepRow after) {
            if (END.equals(after)) return true;
            if (limit == 0) {
                store.advance(MISSING,END);
                return true;
            }
            for (int i=0; i<PAGES; i++) {
                var page = rows.page(after == null ? 0 : after.keepId(),PAGE);
                var existing = pg.existing(page.stream().map(KeepRepairJob::key).toList());
                for (var k : page) {
                    if (!existing.contains(key(k))) rebuild(k);
                    if (attempts == limit && k.id() != page.getLast().id()) {
                        store.advance(MISSING,key(k));
                        return false;
                    }
                }
                after = page.size() < PAGE ? END : key(page.getLast());
                store.advance(MISSING,after);
                if (END.equals(after)) return true;
                if (attempts == limit) return false;
            }
            return false;
        }

        void rebuild(Keep candidate) {
            var latest = store.current(candidate);
            if (latest.isEmpty()) return;
            var k = latest.get();
            String text = KeepService.textOf(k.queryText(),k.note());
            float[] vector;
            attempts++;
            try {
                vector = embedder.embedAll(List.of(text)).getFirst();
            } catch (RuntimeException failed) {
                deferred++;
                return;
            }
            locked(k.id(), rev -> {
                if (rev.filter(v -> v == k.rev()).isEmpty() || store.current(k).isEmpty()) return;
                rebuilt += pg.add(k.id(),k.rev(),k.userId(),RecallTerms.of(text),vector);
            });
        }
    }
}
