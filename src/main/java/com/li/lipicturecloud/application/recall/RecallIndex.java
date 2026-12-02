package com.li.lipicturecloud.application.recall;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface RecallIndex {
    void upsert(List<IndexedSegment> segments);
    void removeSegments(Collection<Long> segmentIds);
    void removeByAsset(long assetId);
    List<RecallHit> search(RecallScope scope, float[] queryVector, Set<String> queryTerms, int limit);
}
