package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.application.device.DesktopCaller;
import com.li.lipicturecloud.application.device.DesktopContext;
import com.li.lipicturecloud.application.keep.KeepHits.*;
import com.li.lipicturecloud.application.recall.KeepAssets;
import com.li.lipicturecloud.application.recall.KeepLookup;
import com.li.lipicturecloud.config.KeepProperties;
import com.li.lipicturecloud.domain.keep.Keep;
import com.li.lipicturecloud.domain.keep.KeepRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
public final class KeepLookupService implements KeepLookup {
    private static final Duration BUDGET = Duration.ofSeconds(2);
    private final KeepRepository rows;
    private final KeepAssets assets;
    private final DesktopCaller caller;
    private final KeepHits cache;
    private final KeepIndex index;
    private final TransactionTemplate reader;
    private final Clock clock;
    private final double minimum;
    private final int maximum;

    public KeepLookupService(KeepRepository rows, KeepAssets assets, DesktopCaller caller, KeepHits cache,
                             KeepIndex index, PlatformTransactionManager manager, Clock clock, KeepProperties config) {
        this.rows = rows;
        this.assets = assets;
        this.caller = caller;
        this.cache = cache;
        this.index = index;
        this.clock = clock;
        minimum = config.keepMinScore();
        maximum = Math.min(3, config.keepMaxResults());
        reader = new TransactionTemplate(manager);
        reader.setReadOnly(true);
        reader.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reader.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Read(DesktopContext who, Snapshot snapshot, Instant deadline, long started) implements Ticket {
        long remaining(Clock clock) {
            return Math.min(BUDGET.toNanos() - (System.nanoTime() - started),
                    Duration.between(clock.instant(), deadline).toNanos());
        }
    }

    @Override public Ticket begin(String id, DesktopContext who) {
        long started = System.nanoTime();
        Instant deadline = clock.instant().plus(BUDGET);
        return cache.begin(id, who.userId()).map(s -> new Read(who, s, deadline, started)).orElse(null);
    }

    @Override public void remember(String id, DesktopContext who, float[] vector, Set<String> terms) {
        if (!(begin(id, who) instanceof Read read)) return;
        var input = new Hits(id, who.userId(), vector.clone(), Set.copyOf(terms), List.of(), null, false, null, 0);
        reader.executeWithoutResult(status -> {
            if (caller.stillActive(who)) new Scan(read, input).search(List.of());
        });
    }

    /** Joins the caller's read-only snapshot without a transaction interceptor marking it rollback-only. */
    @Override public List<KeptRecord> recall(Ticket ticket) {
        if (!(ticket instanceof Read read)) return List.of();
        var data = read.snapshot().hits();
        if (data == null || data.userId() != read.who().userId() || !caller.stillActive(read.who())) return List.of();
        return new Scan(read, data).resume();
    }

    private final class Scan {
        final Read read;
        final Hits data;
        final Map<Long, Match> prior = new HashMap<>();
        final Map<Long, KeptRecord> selected = new LinkedHashMap<>();
        KeepIndex.Hit after;
        boolean needsRefresh;

        Scan(Read read, Hits data) {
            this.read = read;
            this.data = data;
            for (Match match : data.matches()) prior.put(match.keepId(), match);
        }

        List<KeptRecord> resume() {
            List<KeptRecord> fallback = List.of();
            if (!read.snapshot().stale()) {
                var cached = data.matches().stream().map(m -> new KeepIndex.Hit(m.keepId(), m.rev(), 0)).toList();
                if (!check(cached)) return List.of();
                boolean intact = selected.size() == cached.size();
                if (intact && data.complete()) return List.copyOf(selected.values());
                if (data.retryAt() != null && clock.instant().isBefore(data.retryAt()))
                    return List.copyOf(selected.values());
                if (intact && data.after() != null) {
                    after = data.after();
                    needsRefresh = data.needsRefresh();
                    // Only the scanned prefix can take a top-three slot on resume.
                    var valid = List.copyOf(selected.values());
                    fallback = valid.subList(valid.size() - data.fallbackCount(), valid.size());
                    for (var k : fallback) selected.remove(k.keepId());
                } else {
                    // The old position is invalid. A fresh scan must establish the ranking again.
                    fallback = List.copyOf(selected.values());
                    selected.clear();
                    needsRefresh = false;
                }
            }
            return search(fallback);
        }

        List<KeptRecord> search(List<KeptRecord> fallback) {
            boolean finished = false;
            try {
                while (read.remaining(clock) > 0) {
                    int limit = after == null ? 20 : 100;
                    var batch = page(limit);
                    if (read.remaining(clock) <= 0 || !check(batch)) break;
                    if (selected.size() >= maximum || batch.size() < limit) {
                        // A different revision may have appeared in PG after the MySQL snapshot started.
                        // Finish this sweep first, then retry from the top instead of caching a false miss.
                        finished = true;
                        after = null;
                        break;
                    }
                    after = batch.getLast();
                }
            } catch (RuntimeException e) {
                log.warn("keep_scan_failed error={}", e.getClass().getSimpleName());
            }
            boolean complete = finished && !needsRefresh && read.remaining(clock) > 0;
            int verifiedCount = selected.size();
            if (!complete) {
                for (var k : fallback) {
                    if (selected.size() == maximum) break;
                    selected.putIfAbsent(k.keepId(), k);
                }
            }
            int previousDelay = read.snapshot().stale() ? 0 : data.backoffSeconds();
            int delay = complete ? 0 : Math.clamp(previousDelay * 2, 5, 60);
            var matches = selected.values().stream()
                    .map(k -> new Match(k.keepId(), k.rev(), k.assetId(), k.segmentId())).toList();
            var next = new Hits(data.searchId(), data.userId(), data.vector(), data.terms(), matches,
                    after, complete, complete ? null : clock.instant().plusSeconds(delay), delay, needsRefresh,
                    selected.size() - verifiedCount);
            try {
                cache.save(next, read.snapshot());
            } catch (RuntimeException e) {
                log.warn("keep_cache_save_failed error={}", e.getClass().getSimpleName());
            }
            return List.copyOf(selected.values());
        }

        /** A partial batch must never advance the cursor, even if the index read was successful. */
        private boolean check(List<KeepIndex.Hit> candidates) {
            if (candidates.isEmpty()) return true;
            if (read.remaining(clock) <= 0) return false;
            var ids = candidates.stream().map(KeepIndex.Hit::keepId).distinct().toList();
            var current = rows.findByIds(data.userId(), ids).stream().filter(k -> k.userId() == data.userId())
                    .collect(Collectors.toMap(Keep::id, Function.identity()));
            var eligible = new ArrayList<Keep>();
            for (var hit : candidates) {
                var k = current.get(hit.keepId());
                if (k == null) continue;
                if (k.rev() != hit.rev()) {
                    needsRefresh = true;
                    continue;
                }
                if (!selected.containsKey(k.id())) eligible.add(k);
            }
            if (eligible.isEmpty()) return true;
            if (read.remaining(clock) <= 0) return false;
            var segments = assets.readySegments(data.userId(), eligible.stream().map(Keep::assetId).toList());
            for (var k : eligible) {
                Long segment = segments.get(k.assetId());
                if (segment == null) continue;
                var old = prior.get(k.id());
                if (old != null && old.rev() == k.rev()
                        && (old.assetId() != k.assetId() || old.segmentId() != segment)) continue;
                selected.put(k.id(), new KeptRecord(k.id(), k.rev(), k.assetId(), segment,
                        k.queryText(), k.keptAt(), k.note()));
                if (selected.size() == maximum) break;
            }
            return true;
        }

        // Only the independent PG read can leave this thread. MySQL validation stays on the snapshot connection.
        private List<KeepIndex.Hit> page(int limit) {
            var cursor = after;
            var query = new FutureTask<>(() -> index.search(data.userId(), data.vector(), data.terms(), minimum, limit, cursor));
            Thread.startVirtualThread(query);
            try {
                return query.get(read.remaining(clock), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (TimeoutException e) {
                throw new IllegalStateException(e);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException cause) throw cause;
                if (e.getCause() instanceof Error error) throw error;
                throw new IllegalStateException(e.getCause());
            } finally {
                query.cancel(true);
            }
        }
    }
}
