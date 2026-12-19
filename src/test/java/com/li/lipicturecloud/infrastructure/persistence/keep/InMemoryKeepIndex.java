package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.KeepIndex;
import com.li.lipicturecloud.domain.keep.KeepRow;

import java.time.*;
import java.util.*;

public final class InMemoryKeepIndex implements KeepIndex {
    private record Entry(long owner, Set<String> terms, float[] vector, Instant created) { }
    private final Map<KeepRow,Entry> data = new HashMap<>();
    private static final Comparator<Hit> ORDER = Comparator.comparingDouble(Hit::score).reversed()
            .thenComparingLong(Hit::keepId).thenComparingLong(Hit::rev);
    private static final Comparator<KeepRow> KEYS = Comparator.comparingLong(KeepRow::keepId).thenComparingLong(KeepRow::rev);

    public synchronized int add(long id, long rev, long user, Set<String> terms, float[] vec) {
        var entry = new Entry(user, Set.copyOf(terms), vec.clone(), Instant.now());
        return data.putIfAbsent(new KeepRow(id, rev), entry) == null ? 1 : 0;
    }

    public synchronized int remove(long id, long rev) {
        return data.remove(new KeepRow(id, rev)) == null ? 0 : 1;
    }

    public synchronized List<Hit> search(long user, float[] vec, Set<String> terms, double min, int limit, Hit after) {
        List<Hit> hits = new ArrayList<>();
        data.forEach((key,entry) -> {
            if (entry.owner != user) return;
            double xy=0, xx=0, yy=0;
            for (int i=0; i<vec.length; i++) {
                xy += vec[i] * entry.vector[i];
                xx += vec[i] * vec[i];
                yy += entry.vector[i] * entry.vector[i];
            }
            double score = .75 * xy / Math.sqrt(xx*yy)
                    + .25 * terms.stream().filter(entry.terms::contains).count() / Math.max(1, terms.size());
            var hit = new Hit(key.keepId(), key.rev(), score);
            if (score >= min && (after == null || ORDER.compare(hit, after) > 0)) hits.add(hit);
        });
        return hits.stream().sorted(ORDER).limit(Math.max(0,limit)).toList();
    }

    public synchronized List<KeepRow> pageOlderThan(KeepRow after, int limit, Duration age) {
        var cutoff = Instant.now().minus(age);
        return data.keySet().stream().filter(k -> (after == null || KEYS.compare(k,after)>0)
                && !data.get(k).created.isAfter(cutoff)).sorted(KEYS).limit(Math.max(0,limit)).toList();
    }

    public synchronized Set<KeepRow> existing(Collection<KeepRow> rows) {
        Set<KeepRow> intersection = new HashSet<>(rows);
        intersection.retainAll(data.keySet());
        return intersection;
    }
}
