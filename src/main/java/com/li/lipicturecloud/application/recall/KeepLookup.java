package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.device.DesktopContext;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** The ticket captures the cache version before the first SQL read of the result snapshot. */
public interface KeepLookup {
    interface Ticket {}

    record KeptRecord(long keepId, long rev, long assetId, long segmentId,
                      String queryText, Instant keptAt, String note) {
        @Override public String toString() { return "KeptRecord[keepId=" + keepId + "]"; }
    }

    void remember(String searchId, DesktopContext who, float[] vector, Set<String> terms);
    Ticket begin(String searchId, DesktopContext who);
    List<KeptRecord> recall(Ticket ticket);

    KeepLookup NONE = new KeepLookup() {
        @Override public void remember(String id, DesktopContext who, float[] vector, Set<String> terms) {}
        @Override public Ticket begin(String id, DesktopContext who) { return null; }
        @Override public List<KeptRecord> recall(Ticket ticket) { return List.of(); }
    };
}
