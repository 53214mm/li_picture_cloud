package com.li.lipicturecloud.application.recall;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface RecallIndex {
    /** Rank all pages of shortlisted documents using the same scope and scoring as search. */
    List<RecallHit> documentPageScores(RecallScope scope, float[] vector, Set<String> terms, Set<Long> documentAssets);
    void upsert(List<IndexedSegment> segments);
    void removeSegments(Collection<Long> segmentIds);
    void removeByAsset(long assetId);
    /** 每个素材最多返回的段数（需求022 D-13）。图片只有 1 段，不受影响。 */
    int SEGMENTS_PER_ASSET = 5;
    /** 一次最多返回的段数。 */
    int MAX_SEGMENTS = 1000;
    /** 按分数从高到低；每个素材最多 SEGMENTS_PER_ASSET 段，总数最多 min(limit, MAX_SEGMENTS)。 */
    List<RecallHit> search(RecallScope scope, float[] queryVector, Set<String> queryTerms, int limit);
}
