package com.li.lipicturecloud.application.keep;

import java.time.Instant;
import java.util.*;

public interface KeepHits {
    record Match(long keepId,long rev,long assetId,long segmentId) {}
    /** The final fallbackCount matches were revalidated but not yet reached by this scan. */
    record Hits(String searchId,long userId,float[] vector,Set<String> terms,List<Match> matches,
                KeepIndex.Hit after,boolean complete,Instant retryAt,int backoffSeconds,boolean needsRefresh,
                int fallbackCount) {
        public Hits {
            matches = List.copyOf(matches);
            if (fallbackCount < 0 || fallbackCount > matches.size() || (complete && fallbackCount != 0))
                throw new IllegalArgumentException("Invalid provisional match count");
        }

        public Hits(String searchId,long userId,float[] vector,Set<String> terms,List<Match> matches,
                    KeepIndex.Hit after,boolean complete,Instant retryAt,int backoffSeconds) {
            this(searchId,userId,vector,terms,matches,after,complete,retryAt,backoffSeconds,false,0);
        }
        @Override public String toString() { return "Hits[count="+matches.size()+"]"; }
    }
    record Snapshot(long generation,long revision,boolean stale,Hits hits) {}
    Optional<Snapshot> begin(String searchId,long userId);
    boolean save(Hits hits,Snapshot read);
    void markStale(String searchId);
}
