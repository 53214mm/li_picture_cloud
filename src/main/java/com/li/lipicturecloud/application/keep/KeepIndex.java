package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.KeepRow;

import java.time.Duration;
import java.util.*;

public interface KeepIndex {
    record Hit(long keepId, long rev, double score) { }

    int add(long keepId, long rev, long userId, Set<String> terms, float[] vec);
    int remove(long keepId, long rev);
    /** after 为上一批末项，首批传 null。不能在分页前舍入分数。 */
    List<Hit> search(long userId, float[] vec, Set<String> terms, double minScore, int limit, Hit after);
    List<KeepRow> pageOlderThan(KeepRow after, int limit, Duration age);
    Set<KeepRow> existing(Collection<KeepRow> rows);
}
