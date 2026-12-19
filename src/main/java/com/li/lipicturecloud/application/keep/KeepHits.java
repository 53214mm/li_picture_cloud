package com.li.lipicturecloud.application.keep;

import java.time.Instant;
import java.util.*;

public interface KeepHits {
    record Match(long keepId,long rev,long assetId,long segmentId) {}
    record Hits(String searchId,long userId,float[] vector,Set<String> terms,List<Match> matches,
                KeepIndex.Hit after,boolean complete,Instant retryAt,int backoffSeconds) {
        @Override public String toString() { return "Hits[count="+matches.size()+"]"; }
    }
    record Snapshot(long generation,long revision,boolean stale,Hits hits) {}
    Optional<Snapshot> begin(String searchId,long userId);
    boolean save(Hits hits,Snapshot read);
    void markStale(String searchId);
}
