package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.KeepRow;
import java.time.Instant;
import java.util.*;

public interface KeepCleanupQueue {
    void add(Collection<KeepRow> rows);
    List<KeepRow> due(Instant now, int limit);
    int attempts(KeepRow row);
    void done(KeepRow row);
    void retryLater(KeepRow row, Instant at);
}
